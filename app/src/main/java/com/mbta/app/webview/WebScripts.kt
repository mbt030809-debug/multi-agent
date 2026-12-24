package com.mbta.app.webview

import org.json.JSONObject

internal fun buildInsertJs(insertId: String, kindName: String, prompt: String): String {
    val quotedInsertId = JSONObject.quote(insertId)
    val quotedInsertKind = JSONObject.quote(kindName)
    val quotedInsertText = JSONObject.quote(prompt)

    return """
        (function() {
            var insertId = $quotedInsertId;
            var kind = $quotedInsertKind;
            var text = $quotedInsertText;
            var state = window.__mbtaInsert = { id: insertId, result: '' };

            $DEEP_QUERY_JS

            function isVisible(el) {
                try {
                    var st = window.getComputedStyle(el);
                    if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                    var r = el.getBoundingClientRect();
                    return r.width > 0 && r.height > 0;
                } catch(e) { return true; }
            }
            function firstVisible(selectors) {
                for (var i = 0; i < selectors.length; i++) {
                    var els = [];
                    try { els = queryAllDeep(selectors[i]); } catch(e) {}
                    for (var j = 0; j < els.length; j++) if (els[j] && isVisible(els[j])) return els[j];
                }
                return null;
            }
            var inputSelectors = ['[contenteditable]:not([contenteditable="false"])', 'textarea', '[role="textbox"]'];
            if (kind === 'CHATGPT_WEB') inputSelectors.unshift('#prompt-textarea');
            if (kind === 'CLAUDE_WEB' || kind === 'REMOTE_WEB') inputSelectors.unshift('div.ProseMirror');
            if (kind === 'GEMINI_WEB') inputSelectors.unshift('rich-textarea [contenteditable]', 'div.ql-editor');

            var startedAt = Date.now();
            // 글을 넣을 때 진행 중이던 요청. 그 요청이 끝나거나 바뀌면 더 기다리지 않고 감시도 붙잡지 않음
            var ownerReq = null;
            // 글이 대화에 올라가지 않은 채 웹이 일을 멈추면 이 시간까지만 감시를 붙잡음 (답 완료를 끝없이 막지 않게)
            var QUEUED_HOLD_MS = 120000;
            window.__mbtaHoldUntil = startedAt + 40000;
            var box = null;
            function typed() { return ((box.value !== undefined ? box.value : box.innerText) || '').trim(); }
            function write(value) {
                box.focus();
                if (box.tagName === 'TEXTAREA' || box.tagName === 'INPUT') {
                    var proto = box.tagName === 'TEXTAREA' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
                    Object.getOwnPropertyDescriptor(proto, 'value').set.call(box, value);
                } else {
                    try {
                        document.execCommand('selectAll', false, null);
                        document.execCommand(value ? 'insertText' : 'delete', false, value);
                    } catch(e) { box.textContent = value; }
                }
                try { box.dispatchEvent(new InputEvent('input', { bubbles: true, inputType: 'insertText', data: value })); }
                catch(e) { box.dispatchEvent(new Event('input', { bubbles: true })); }
            }
            // 전송 버튼만 고름. 응답 중에는 같은 자리가 중지 버튼으로 바뀌는 웹이 있어 중지 표시가 있으면 누르지 않음
            function sendButton() {
                // 이름이 정확히 맞는 버튼을 먼저 찾음 (claude.ai/code 의 '추가 전송 옵션'은 보내는 버튼이 아님)
                var selectors = ['button[aria-label="보내기"]', 'button[aria-label="Send"]',
                    'button[aria-label="메시지 보내기"]', 'button[aria-label="Send message"]', 'button[data-testid="send-button"]',
                    'button.send-button', 'button[aria-label*="send" i]', 'button[aria-label*="전송"]', 'button[aria-label*="보내기"]'];
                for (var i = 0; i < selectors.length; i++) {
                    var els = [];
                    try { els = queryAllDeep(selectors[i]); } catch(e) {}
                    for (var j = 0; j < els.length; j++) {
                        var b = els[j];
                        if (!b || !isVisible(b) || b.disabled || b.getAttribute('aria-disabled') === 'true') continue;
                        var label = [b.getAttribute('aria-label'), b.getAttribute('data-testid'), b.getAttribute('class'), b.innerText].join(' ');
                        if (/stop|중지|중단|정지|cancel|취소|내보내기|공유|export|share|mic|voice|마이크|음성|옵션|option/i.test(b.getAttribute('aria-label') || '') ||
                            /stop|중지|중단|정지|cancel|취소|내보내기|공유|export|share|mic|voice|마이크|음성/i.test(label)) continue;
                        return b;
                    }
                }
                return null;
            }
            function userMessages() { return queryAllDeep('[data-testid="user-message"]'); }
            var isCodeWeb = typeof location !== 'undefined' && /^\/code(\/|$)/.test(location.pathname || '');
            var anchor = null;
            // 낱자 한글(ㅎㅇ)·다른 나라 글자를 지우면 안 됨. 기호·이모지뿐인 글은 공백만 빼고 비교
            function key(s) { var t = String(s || '').toLowerCase(); return t.replace(/[^\p{L}\p{N}]+/gu, '') || t.replace(/\s+/g, ''); }
            // Claude Code 웹은 받은 글을 대기시키고 하던 답을 계속 씀. 대화에 올라간 때에 말풍선을 나눠야 앞의 답이 안 잘림
            function waitUntilShown() {
                if (window.__mbtaInsert !== state) return;
                var users = userMessages();
                var last = users[users.length - 1];
                var shown = !!last && last !== anchor && key(last.innerText).indexOf(key(text).slice(0, 40)) >= 0;
                // 요청이 이미 끝났거나 새 요청으로 바뀜: 웹은 글을 받았으므로 전달로 알리고, 다음 요청의 감시는 건드리지 않음
                if (window.__mbtaReqId !== ownerReq) { state.result = 'OK'; return; }
                if (!shown) {
                    state.result = 'QUEUED';
                    var since = Math.max(startedAt, window.__mbtaWorkingAt || 0);
                    window.__mbtaHoldUntil = Math.min(Date.now() + 40000, since + QUEUED_HOLD_MS);
                    return void setTimeout(waitUntilShown, 500);
                }
                // 앞의 답의 끝부분을 먼저 보낸 뒤 알림. 새 답은 앱이 말풍선을 나눌 시간을 둔 뒤부터 읽음
                if (window.__mbtaCheck) window.__mbtaCheck();
                finish('OK');
                setTimeout(function() {
                    window.__mbtaAnchor = null;
                    if (window.__mbtaCheck) window.__mbtaCheck();
                }, 2000);
            }
            function finish(result) {
                // 그 사이 요청이 끝났거나 바뀌었으면 다음 요청의 감시 표시는 건드리지 않음
                if (!ownerReq || window.__mbtaReqId === ownerReq) {
                    if (result !== 'OK') window.__mbtaAnchor = null;
                    // 받아들인 글은 웹이 이어받을 시간을 줌
                    window.__mbtaHoldUntil = result === 'OK' ? Date.now() + 15000 : 0;
                }
                state.result = result;
            }
            var pressedAt = 0, entered = false;
            function step() {
                if (window.__mbtaInsert !== state) return;
                var now = Date.now();
                if (!pressedAt) {
                    // 처음 보낸 글이 아직 입력창에 있으면 나갈 때까지 기다림
                    if (!window.__mbtaReqId || window.__mbtaSentReqId !== window.__mbtaReqId) {
                        if (now - startedAt > 20000) return finish('NOT_READY');
                        return void setTimeout(step, 300);
                    }
                    box = firstVisible(inputSelectors);
                    if (!box) return finish('NO_INPUT');
                    ownerReq = window.__mbtaReqId;
                    if (isCodeWeb) {
                        var before = userMessages();
                        anchor = before[before.length - 1] || null;
                        window.__mbtaAnchor = anchor;
                    }
                    write(text);
                    pressedAt = now;
                    return void setTimeout(step, text.length > 1000 ? 1200 : 400);
                }
                if (!typed()) return anchor ? waitUntilShown() : finish('OK');
                if (now - pressedAt > 6000) {
                    write('');
                    return finish('REFUSED');
                }
                var button = sendButton();
                if (button) {
                    try { button.click(); } catch(e) {}
                } else if (!entered) {
                    entered = true;
                    var opts = { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true, cancelable: true };
                    box.dispatchEvent(new KeyboardEvent('keydown', opts));
                    box.dispatchEvent(new KeyboardEvent('keypress', opts));
                    box.dispatchEvent(new KeyboardEvent('keyup', opts));
                }
                setTimeout(step, 1500);
            }
            step();
        })();
    """.trimIndent()
}

/** 응답을 멈추지 않고 글을 하나 더 보냄. 웹이 받지 않으면 false (입력창은 비워 둠) */

internal fun buildAutomationJs(siteJs: String, reqId: String, kindName: String, prompt: String, checkMs: Long): String {
    val quotedPrompt = JSONObject.quote(prompt)
    val quotedReqId = JSONObject.quote(reqId)
    val quotedKind = JSONObject.quote(kindName)

    return """
        (function() {
            var reqId = $quotedReqId;
            var kind = $quotedKind;
            var promptText = $quotedPrompt;
            var checkMs = $checkMs;
            // 이전 요청의 타이머를 모두 정리하고, 이 요청의 타이머만 유효하도록 등록
            var prevTimers = Array.isArray(window.__mbtaTimers) ? window.__mbtaTimers : [];
            prevTimers.forEach(function(t) { clearTimeout(t); clearInterval(t); });
            window.__mbtaTimers = [];
            window.__mbtaReqId = reqId;
            // 이전 요청의 끼워넣기가 남긴 표시는 이 요청의 완료 판정을 막지 않게 지움
            window.__mbtaHoldUntil = 0;
            window.__mbtaAnchor = null;
            window.__mbtaWorkingAt = 0;
            // 이전 요청의 확인 함수는 버림 (네이티브 감시가 부름)
            window.__mbtaStep = null;
            window.__mbtaClearDraft = null;

            $DEEP_QUERY_JS

            function isVisible(el) {
                if (!el) return false;
                try {
                    var st = window.getComputedStyle(el);
                    if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                    var r = el.getBoundingClientRect();
                    return r.width > 0 && r.height > 0;
                } catch(e) { return true; }
            }

            function findFirst(selectors) {
                var fallback = null;
                for (var i = 0; i < selectors.length; i++) {
                    try {
                        var els = queryAllDeep(selectors[i]);
                        for (var j = 0; j < els.length; j++) {
                            if (els[j] && !fallback) fallback = els[j];
                            if (isVisible(els[j])) return els[j];
                        }
                    } catch(e) {}
                }
                return fallback;
            }

            var inputSelectors = [];
            var msgSelectors = [];
            if (kind === 'CHATGPT_WEB') {
                inputSelectors = ['#prompt-textarea', '[contenteditable]:not([contenteditable="false"])', 'textarea', '[role="textbox"]'];
                msgSelectors = ['[data-message-author-role="assistant"] .markdown', '[data-message-author-role="assistant"]', '[data-response-body]'];
            } else if (kind === 'CLAUDE_WEB') {
                inputSelectors = ['div.ProseMirror', 'fieldset [contenteditable]', '[contenteditable]:not([contenteditable="false"])', 'textarea', '[role="textbox"]'];
                msgSelectors = ['.font-claude-response', '.font-claude-message', '[data-testid="assistant-message"]', '[data-is-streaming]', '.prose'];
            } else if (kind === 'GEMINI_WEB') {
                inputSelectors = ['rich-textarea [contenteditable]', 'div.ql-editor', '[contenteditable]:not([contenteditable="false"])', 'textarea', '[role="textbox"]'];
                msgSelectors = ['model-response .markdown', 'model-response message-content', 'message-content', '.model-response-text'];
            } else {
                inputSelectors = [
                    '[contenteditable]:not([contenteditable="false"])',
                    '[role="textbox"]',
                    'textarea',
                    'input[type="text"]',
                    'input[type="search"]',
                    'input:not([type="hidden"]):not([type="checkbox"]):not([type="radio"]):not([type="file"])'
                ];
                msgSelectors = ['[data-message-author-role="assistant"]', '.font-claude-response', '.prose', 'article', 'pre'];
                // claude.ai/code: article/pre(코드 블록)를 응답으로 오인하지 않도록 어시스턴트 메시지 셀렉터만 쓰고 나머지는 화면 텍스트 증가분으로 보완
                if (kind === 'REMOTE_WEB' && (location.hostname || '').indexOf('claude.ai') >= 0) {
                    msgSelectors = ['[data-testid="assistant-message"]', '.font-claude-response', '.font-claude-message', '[data-message-author-role="assistant"]'];
                }
            }

            $ROW_TEXT_JS
            $siteJs
            $CODE_LOG_JS
            var site = mbtaSite(kind);
            // claude.ai/code: 실제 화면 구조(진단 로그 기준) - 마지막 사용자 메시지 이후의 대화 행을 읽음.
            // 코드 블록이 assistant-message 바깥에 있어도 포함되도록 행 단위로 읽고, 행이 없으면 assistant-message 방식으로 대체
            var isCodeWeb = (kind === 'REMOTE_WEB' && (location.hostname || '').indexOf('claude.ai') >= 0);
            function getCodeRowsReply() {
                var rows = queryAllDeep('[data-testid="transcript-row"]');
                if (!rows.length) return null;
                var users = queryAllDeep('[data-testid="user-message"]');
                var lastUser = users.length ? users[users.length - 1] : null;
                // 끼워넣는 동안에는 그 전의 내 글에 이어지는 답을 읽음 (새 글이 올라간 뒤에도 앱이 말풍선을 나눌 때까지)
                var anchor = window.__mbtaAnchor;
                if (anchor && users.indexOf(anchor) >= 0) lastUser = anchor;
                var parts = [];
                for (var ri = 0; ri < rows.length; ri++) {
                    var r = rows[ri];
                    if (lastUser && !(lastUser.compareDocumentPosition(r) & Node.DOCUMENT_POSITION_FOLLOWING)) continue;
                    if (r.querySelector('[data-testid="user-message"]')) { if (parts.length) break; continue; }
                    // 웹이 아직 읽지 않고 대기시킨 내 글('지금 보내기' 버튼이 붙음)은 답이 아님
                    var queued = Array.prototype.some.call(r.querySelectorAll('button'), function(b) {
                        return /^(지금 보내기|send now)$/i.test((b.getAttribute('aria-label') || b.innerText || '').trim());
                    });
                    if (queued) continue;
                    var t = rowText(r);
                    if (t && parts.indexOf(t) < 0) parts.push(t);
                    var ls = r.querySelectorAll('a[href]');
                    for (var li = 0; li < ls.length; li++) {
                        var l = ls[li];
                        var href = l.href || '';
                        if (!href || href.indexOf('blob:') === 0 || t.indexOf(href) >= 0) continue;
                        if (l.hasAttribute('download') || /\.(apk|zip|pdf|png|jpe?g|gif|webp|mp4|mp3|csv|xlsx?|docx?|pptx?|tar|gz|7z|txt|md|json)(\?|#|$)/i.test(href) || /\/(download|files)\//i.test(href)) {
                            var nm = ((l.getAttribute('download') || l.innerText || '') + '').trim().split('\n')[0] || href.split('?')[0].split('/').pop();
                            parts.push('[📎 ' + nm + '](' + href + ')');
                        }
                    }
                }
                return { count: rows.length, text: parts.join('\n') };
            }
            function getCodeReply() {
                var viaRows = getCodeRowsReply();
                if (viaRows) return viaRows;
                var users = queryAllDeep('[data-testid="user-message"]');
                var assts = queryAllDeep('[data-testid="assistant-message"]');
                var lastUser = users.length ? users[users.length - 1] : null;
                // 중첩된 assistant-message는 바깥쪽 하나만 사용 (같은 글이 두 번 잡히는 것 방지)
                assts = assts.filter(function(a) { return !assts.some(function(b) { return b !== a && b.contains(a); }); });
                var parts = [];
                for (var ai = 0; ai < assts.length; ai++) {
                    var a = assts[ai];
                    if (lastUser && !(lastUser.compareDocumentPosition(a) & Node.DOCUMENT_POSITION_FOLLOWING)) continue;
                    // 화면 낭독용 숨은 머리말("Claude 응답:") 제거, 똑같은 블록은 한 번만
                    var t = (hasMedia(a) ? rowText(a) : (a.innerText || '').trim()).replace(/^Claude\s*(응답|said|responded)\s*[:：]\s*/i, '');
                    if (t && parts.indexOf(t) < 0) parts.push(t);
                    // 파일 카드/다운로드 링크는 글자만으로는 안 보이므로 [📎 이름](주소) 줄로 덧붙임 (앱이 다운로드 버튼으로 표시)
                    var ls = a.querySelectorAll('a[href]');
                    for (var li = 0; li < ls.length; li++) {
                        var l = ls[li];
                        var href = l.href || '';
                        if (!href || href.indexOf('blob:') === 0 || t.indexOf(href) >= 0) continue;
                        if (l.hasAttribute('download') || /\.(apk|zip|pdf|png|jpe?g|gif|webp|mp4|mp3|csv|xlsx?|docx?|pptx?|tar|gz|7z|txt|md|json)(\?|#|$)/i.test(href) || /\/(download|files)\//i.test(href)) {
                            var nm = ((l.getAttribute('download') || l.innerText || '') + '').trim().split('\n')[0] || href.split('?')[0].split('/').pop();
                            parts.push('[📎 ' + nm + '](' + href + ')');
                        }
                    }
                }
                return { count: assts.length, text: parts.join('\n\n') };
            }

            function findAnyEditable() {
                var el = findFirst(inputSelectors);
                if (el) return el;
                var all = queryAllDeep('*');
                for (var k = 0; k < all.length; k++) {
                    try {
                        var node = all[k];
                        if (!node) continue;
                        if (node.isContentEditable && isVisible(node)) return node;
                        var ph = (node.getAttribute && (node.getAttribute('placeholder') || node.getAttribute('data-placeholder') || node.getAttribute('aria-label'))) || '';
                        if (/ask anything|@ to mention|message|물어보기|입력/i.test(ph) && isVisible(node)) return node;
                    } catch(e) {}
                }
                for (var m = 0; m < all.length; m++) {
                    try {
                        var txtNode = all[m];
                        if (!txtNode || !isVisible(txtNode)) continue;
                        var txt = (txtNode.innerText || txtNode.textContent || '').trim();
                        if (txt.length > 0 && txt.length <= 80 && /ask anything|@ to mention|물어보기/i.test(txt)) {
                            var p = txtNode;
                            for (var up = 0; up < 4 && p; up++) {
                                if (p.querySelector) {
                                    var cand = p.querySelector('[contenteditable], textarea, input:not([type="hidden"]), [role="textbox"]');
                                    if (cand && isVisible(cand)) return cand;
                                }
                                p = p.parentElement;
                            }
                            txtNode.click();
                            var ae = document.activeElement;
                            if (ae && (ae.isContentEditable || ae.tagName === 'TEXTAREA' || ae.tagName === 'INPUT' || ae.getAttribute('role') === 'textbox')) {
                                return ae;
                            }
                        }
                    } catch(e) {}
                }
                return null;
            }

            function proceedWithInput(inputEl) {
                function getLatestMsgText() {
                    if (isCodeWeb) return getCodeReply();
                    var own = site.replyNodes();
                    if (own && own.length) return { count: own.length, text: site.replyText(own[own.length - 1]) };
                    if (own) return { count: 0, text: '' };
                    for (var i = 0; i < msgSelectors.length; i++) {
                        try {
                            var nodes = queryAllDeep(msgSelectors[i]);
                            if (nodes && nodes.length > 0) {
                                var lastNode = nodes[nodes.length - 1];
                                return { count: nodes.length, text: kind === 'CLAUDE_WEB' ? replyText(lastNode) : plainReplyText(lastNode) };
                            }
                        } catch(e) {}
                    }
                    return { count: 0, text: '' };
                }

                var before = getLatestMsgText();
                // claude.ai/code: 보낸 글이 대화에 올라간 것을 확인하기 전에는 어떤 글도 답으로 받지 않음
                // (대화가 늦게 그려지면 이전 답이 새 답처럼 보임)
                function plainKey(s) { var t = String(s || '').toLowerCase(); return t.replace(/[^\p{L}\p{N}]+/gu, '') || t.replace(/\s+/g, ''); }
                function lastUserMessage() {
                    var els = [];
                    try { els = queryAllDeep('[data-testid="user-message"]'); } catch (e) {}
                    var el = els.length ? els[els.length - 1] : null;
                    return { el: el, text: el ? plainKey(el.innerText) : '' };
                }
                var beforeUser = isCodeWeb ? lastUserMessage() : null;
                var sentKey = plainKey(promptText);
                function deliveredNow() {
                    var u = lastUserMessage();
                    if (!u.el) return false;
                    var head = sentKey.slice(0, 40);
                    var matches = !!head && !!u.text && (u.text.indexOf(head) >= 0 || (u.text.length >= 20 && sentKey.indexOf(u.text) === 0));
                    if (matches && (u.el !== beforeUser.el || u.text !== beforeUser.text)) return true;
                    // 아주 긴 글은 웹이 접거나 첨부로 바꿔 글자가 다를 수 있어, 마지막 내 글이 바뀐 것으로 확인
                    return promptText.length > 1500 && !!beforeUser.text && u.text !== beforeUser.text;
                }
                var beforeBodyLen = (document.body && document.body.innerText) ? document.body.innerText.length : 0;

                // 내 글 칸 (사이트 규칙이 있는 AI). 전송 확인과 다시 누르기 판단에 씀
                function allTurns() { try { return site.turns() || []; } catch (e) { return []; } }
                function userTurns() { return allTurns().filter(function(t) { return t.user; }).map(function(t) { return t.el; }); }
                var beforeUsers = userTurns();
                function newUserTurn() {
                    var users = userTurns();
                    if (users.length > beforeUsers.length) return true;
                    var last = users[users.length - 1];
                    var head = sentKey.slice(0, 40);
                    return !!last && !!head && last !== beforeUsers[beforeUsers.length - 1] && plainKey(last.innerText).indexOf(head) >= 0;
                }
                function isWorking() { try { return !!site.working(); } catch (e) { return false; } }
                var beforeWorking = isWorking();
                // 내 글이 올라갔는지 확인하는 AI
                var needsDeliveryCheck = isCodeWeb || kind === 'GEMINI_WEB';
                function inputText() { return ((inputEl.value !== undefined ? inputEl.value : inputEl.innerText) || '').trim(); }
                // 입력창에 이번에 보낸 글이 그대로 있는지 (사용자가 웹 화면에서 쓴 글은 건드리지 않음)
                function draftIsMine() { return !!sentKey && plainKey(inputText()) === sentKey; }
                function setInput(text) {
                    inputEl.focus();
                    if (inputEl.tagName === 'TEXTAREA' || inputEl.tagName === 'INPUT') {
                        var proto = inputEl.tagName === 'TEXTAREA' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
                        var setter = Object.getOwnPropertyDescriptor(proto, 'value').set;
                        setter.call(inputEl, text);
                        inputEl.dispatchEvent(new Event('input', { bubbles: true }));
                        return;
                    }
                    try {
                        document.execCommand('selectAll', false, null);
                        document.execCommand(text ? 'insertText' : 'delete', false, text);
                    } catch(e) {
                        inputEl.textContent = text;
                    }
                    try {
                        inputEl.dispatchEvent(new InputEvent('input', { bubbles: true, inputType: text ? 'insertText' : 'deleteContentBackward', data: text }));
                    } catch(e) {
                        inputEl.dispatchEvent(new Event('input', { bubbles: true }));
                    }
                }
                // 실패·취소한 글이 입력창에 남아 나중에 나가지 않게 지움
                window.__mbtaClearDraft = function() {
                    if (!draftIsMine()) return false;
                    setInput('');
                    return true;
                };                setInput(promptText);

                var proceedDelay = promptText.length > 1000 ? 1200 : 300;
                var inputAt = Date.now();
                var sendStarted = false;
                // 전송을 시작한 뒤에 채워짐: 다시 누르기, 답 확인, 상태
                var retrySend = null, pollReply = null, sendState = function() { return { attempts: 0, clicked: false, entered: false, delivered: false, reply: false }; };
                // 네이티브가 1~5초마다 부름. 뒤에 있는 창에서 페이지 타이머가 늦어져도 전송과 답 읽기가 이어짐
                window.__mbtaStep = function(id) {
                    if (id !== reqId || window.__mbtaReqId !== reqId) return null;
                    if (!sendStarted) { if (Date.now() - inputAt >= proceedDelay) startSend(); }
                    else {
                        if (retrySend) retrySend();
                        if (pollReply) pollReply();
                    }
                    var st = sendState();
                    var users = userTurns().length;
                    var working = isWorking();
                    var input = inputText().length;
                    // 전송 확인: 내 글이 늘었거나, 보낸 뒤에 생성이 시작됐거나, 답이 읽힘. 입력창이 빈 것만으로는 확인으로 보지 않음
                    // (전달을 확인하지 않는 AI 에서 내 글 칸을 하나도 못 찾으면, 누르거나 Enter 로 보낸 뒤 입력창이 빈 것을 확인으로 봄)
                    var confirmed = st.reply || st.delivered || newUserTurn() || (working && !beforeWorking) ||
                        (!needsDeliveryCheck && !allTurns().length && (st.clicked || st.entered) && input === 0);
                    return { confirmed: confirmed, hold: working && beforeWorking, users: users, turns: allTurns().length, input: input,
                        attempts: st.attempts, clicked: st.clicked, entered: st.entered, working: working, vis: String(document.visibilityState || '') };
                };
                function startSend() {
                    if (sendStarted || window.__mbtaReqId !== reqId) return;
                    sendStarted = true;
                    function findSendBtn() {
                        var sendSelectors = [
                            'button[aria-label="메시지 보내기"]',
                            'button[aria-label="Send message"]',
                            'button[data-testid="send-button"]',
                            'button.send-button',
                            'button[aria-label*="send" i]',
                            'button[aria-label*="submit" i]',
                            'button[aria-label*="run" i]',
                            'button[aria-label*="전송"]',
                            'button[aria-label*="보내기"]',
                            'button[type="submit"]'
                        ];
                        // Claude Code 웹의 '백그라운드에서 실행: <명령 설명>' 버튼은 설명에 send·run 이 들어가도 보내기 버튼이 아님
                        var excludeRe = /내보내기|공유|export|share|stop|중지|취소|cancel|opus|sonnet|haiku|fable|flash|\bpro\b|모델|백그라운드|background/i;
                        var exactSendSelectors = ['button[aria-label="메시지 보내기"]', 'button[aria-label="Send message"]', 'button[aria-label="보내기"]', 'button[aria-label="Send"]'];
                        var sb = null;
                        // 1) 정확 일치 셀렉터: 요소가 있으면 가시성·화면 위치와 무관하게 첫 요소 선택 (disabled 여부는 trySend 에서 판단)
                        for (var ei = 0; ei < exactSendSelectors.length && !sb; ei++) {
                            var exEls = [];
                            try { exEls = queryAllDeep(exactSendSelectors[ei]); } catch(e) { exEls = []; }
                            if (exEls && exEls.length > 0 && exEls[0]) sb = exEls[0];
                        }
                        // 2) 그 외 셀렉터: 가시 + 화면 안 우선, 없으면 제외 패턴에 안 걸리는 첫 후보(가시성 무관)를 폴백
                        var fallbackCand = null;
                        for (var si = 0; si < sendSelectors.length && !sb; si++) {
                            if (exactSendSelectors.indexOf(sendSelectors[si]) >= 0) continue;
                            var sEls = [];
                            try { sEls = queryAllDeep(sendSelectors[si]); } catch(e) { sEls = []; }
                            for (var se = 0; se < sEls.length; se++) {
                                var cand = sEls[se];
                                if (!cand) continue;
                                var candLabel = (cand.getAttribute('aria-label') || '') + ' ' + (cand.innerText || '');
                                if (/mic|voice|마이크|음성/i.test(candLabel)) continue;
                                if (excludeRe.test(candLabel)) continue;
                                if (!fallbackCand) fallbackCand = cand;
                                if (!isVisible(cand)) continue;
                                var cr = cand.getBoundingClientRect();
                                if (!(cr.bottom > 0 && cr.top < innerHeight)) continue;
                                sb = cand;
                                break;
                            }
                        }
                        if (!sb && fallbackCand) sb = fallbackCand;
                        if (!sb) {
                            var scopeEl = (inputEl.closest && inputEl.closest('form')) || (inputEl.parentElement && inputEl.parentElement.parentElement && inputEl.parentElement.parentElement.parentElement);
                            if (scopeEl && scopeEl.querySelectorAll) {
                                var btns = scopeEl.querySelectorAll('button');
                                // 입력창 주변 버튼: 가시 버튼 우선, 없으면 가시성 무관 첫 비제외 버튼
                                for (var pass = 0; pass < 2 && !sb; pass++) {
                                    for (var b = btns.length - 1; b >= 0; b--) {
                                        var btn = btns[b];
                                        if (!btn || btn.disabled) continue;
                                        if (pass === 0 && !isVisible(btn)) continue;
                                        var bLabel = ((btn.getAttribute('aria-label') || '') + ' ' + (btn.innerText || '')).toLowerCase();
                                        if (/attach|upload|mic|voice|record|plus|add|menu|model|gemini|claude|마이크|음성|첨부|업로드|추가|도구|모델|내보내기|공유|export|share|stop|중지|취소|cancel|opus|sonnet|haiku|fable|flash|\bpro\b/.test(bLabel)) continue;
                                        sb = btn;
                                        break;
                                    }
                                }
                            }
                        }
                        return sb;
                    }
                    function fireEnter(el) {
                        var opts = { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true, cancelable: true };
                        el.dispatchEvent(new KeyboardEvent('keydown', opts));
                        el.dispatchEvent(new KeyboardEvent('keypress', opts));
                        el.dispatchEvent(new KeyboardEvent('keyup', opts));
                    }
                    function inputRemaining() { return inputText().length > 0; }
                    // 프레임워크가 전송 버튼을 활성화할 때까지 기다리며 여러 번 시도 (Gemini 등은 입력 반영이 늦음)
                    var sendAttempts = 0;
                    var lastSendAction = 'none';
                    var lastClickAt = 0;
                    // 내 글이 입력창에 있을 때 Enter 를 보냈는지
                    var entered = false;
                    function describeBtn(b) {
                        try {
                            return '[' + (b.getAttribute('aria-label') || '').slice(0, 20) + '|' + (b.innerText || '').trim().slice(0, 12) + '|dis=' + (b.disabled ? 1 : 0) + '|ariaDis=' + (b.getAttribute('aria-disabled') || '-') + '|vis=' + (isVisible(b) ? 1 : 0) + ']';
                        } catch(e) { return '[?]'; }
                    }
                    // 전송 실패 진단: 입력창 글자 수, 마지막 전송 동작, 입력창 주변 버튼 목록
                    function sendDiag() {
                        var info = 'input=' + (((inputEl.value !== undefined ? inputEl.value : inputEl.innerText) || '').trim().length) + '/' + promptText.length + ', last=' + lastSendAction + ', attempts=' + sendAttempts;
                        try {
                            var sc = (inputEl.closest && inputEl.closest('form')) || (inputEl.parentElement && inputEl.parentElement.parentElement && inputEl.parentElement.parentElement.parentElement && inputEl.parentElement.parentElement.parentElement.parentElement);
                            if (sc && sc.querySelectorAll) {
                                var bl = sc.querySelectorAll('button');
                                var parts = [];
                                for (var bi = 0; bi < bl.length && bi < 10; bi++) parts.push(describeBtn(bl[bi]));
                                info += ', buttons=' + parts.join('');
                            }
                        } catch(e) {}
                        // 웹이 전송을 막은 이유(연결 끊김·세션 종료 등)가 안내 문구로 떠 있을 수 있음
                        try {
                            var notes = [];
                            var al = document.querySelectorAll('[role="alert"], [role="status"], [role="alertdialog"]');
                            for (var ai = 0; ai < al.length && notes.length < 4; ai++) {
                                var nt = (al[ai].innerText || '').trim().replace(/\s+/g, ' ').slice(0, 60);
                                if (nt && notes.indexOf(nt) < 0) notes.push(nt);
                            }
                            if (notes.length) info += ', notes=' + notes.join(' / ');
                        } catch(e) {}
                        return info;
                    }
                    // 첫 글이 입력창에서 빠져나간 것을 표시 (그 전에는 끼워넣기가 입력창을 건드리지 않음)
                    function markSubmitted() {
                        if (!inputRemaining()) window.__mbtaSentReqId = reqId;
                    }
                    // 벽시계가 아니라 횟수로 셈 (타이머가 늦어져도 시도가 줄지 않음)
                    var MAX_SEND_ATTEMPTS = 60;
                    var retryTimer = null, lastTryAt = 0, gaveUp = false;
                    function trySend() {
                        markSubmitted();
                        sendAttempts++;
                        lastTryAt = Date.now();
                        var sb = findSendBtn();
                        var enabled = !!sb && !sb.disabled && sb.getAttribute('aria-disabled') !== 'true';
                        // 한 번 누른 뒤에는 내 글이 아직 입력창에 있고, 올라가지 않았고, 생성 중이 아닐 때만 다시 누름 (두 번 보내지 않게)
                        var mayClick = lastClickAt === 0 || (Date.now() - lastClickAt >= 1500 && draftIsMine() && !newUserTurn() && !isWorking());
                        if (enabled && mayClick) {
                            lastClickAt = Date.now();
                            lastSendAction = 'click#' + sendAttempts + ':' + describeBtn(sb);
                            try { sb.click(); } catch(e) {}
                        } else if (!enabled && sendAttempts >= 7 && (sendAttempts - 7) % 4 === 0) {
                            // 버튼이 없거나 비활성인 상태가 이어지면 7회차부터 Enter를 보내되, 과다 입력을 막기 위해 4회마다 한 번만
                            lastSendAction = 'enter#' + sendAttempts + (sb ? ' (btn disabled:' + describeBtn(sb) + ')' : ' (no btn)');
                            if (draftIsMine()) entered = true;
                            fireEnter(inputEl);
                        } else {
                            lastSendAction = 'wait#' + sendAttempts + (sb ? ' (btn ' + (enabled ? 'cooldown' : 'disabled') + ':' + describeBtn(sb) + ')' : ' (no btn)');
                        }
                        clearTimeout(retryTimer);
                        retryTimer = setTimeout(function() { retrySend(); }, 500);
                        window.__mbtaTimers.push(retryTimer);
                    }
                    retrySend = function() {
                        if (window.__mbtaReqId !== reqId || gaveUp || Date.now() - lastTryAt < 500) return;
                        markSubmitted();
                        if (!inputRemaining()) return;
                        // 앞 작업이 생성 중이라 아직 못 누른 동안은 횟수를 쓰지 않고 기다림
                        if (sendAttempts >= MAX_SEND_ATTEMPTS && !isWorking()) {
                            gaveUp = true;
                            // 눌렀고 올라갔는지 확인하는 AI 는 그 확인(NOT_DELIVERED)에 맡김
                            if (lastClickAt !== 0 && needsDelivery) return;
                            stopWatch();
                            window.__mbtaClearDraft();
                            window.MbtABridge.onError(reqId, 'NOT_SENT', '보낸 글이 웹 대화에 올라가지 않았습니다. 👁️ 웹 화면을 확인한 뒤 다시 보내 주세요.');
                            return;
                        }
                        trySend();
                    };

                    // 화면 안에 떠 있고 마지막 사용자 메시지 이후에 있는 '건너뛰기' 버튼만 질문 카드로 인정 (옛 대화 내용 오탐 방지)
                    function liveSkipOnScreen() {
                        var anchor = null;
                        var uSels = isCodeWeb ? ['[data-testid="user-message"]'] : ['user-query', '[data-message-author-role="user"]', '[data-testid="user-message"]'];
                        for (var ui = 0; ui < uSels.length; ui++) {
                            var uEls = [];
                            try { uEls = queryAllDeep(uSels[ui]); } catch(e) { uEls = []; }
                            for (var uj = 0; uj < uEls.length; uj++) {
                                var uc = uEls[uj];
                                if (uc && (!anchor || (anchor.compareDocumentPosition(uc) & Node.DOCUMENT_POSITION_FOLLOWING))) anchor = uc;
                            }
                        }
                        var sbs = document.querySelectorAll('button, [role="button"]');
                        for (var si2 = 0; si2 < sbs.length; si2++) {
                            var sk = sbs[si2];
                            if (!/^(건너뛰기|skip)$/i.test((sk.innerText || '').trim())) continue;
                            if (!isVisible(sk)) continue;
                            var skr = sk.getBoundingClientRect();
                            if (!(skr.bottom > 0 && skr.top < innerHeight)) continue;
                            if (!anchor || (anchor.compareDocumentPosition(sk) & Node.DOCUMENT_POSITION_FOLLOWING)) return true;
                        }
                        return false;
                    }

                    var lastText = '';
                    // 틱 수 대신 실제 경과 시간으로 판정 (백그라운드에서 타이머가 늦게 돌아도 시간 기준은 유지)
                    var startAt = Date.now();
                    var lastActiveAt = startAt;
                    var lastActivityAt = startAt;
                    var stableSince = startAt;
                    // 변화 감지는 textContent 길이로 (innerText 와 달리 화면 배치 계산이 필요 없음)
                    function bodySize() { return (document.body && document.body.textContent) ? document.body.textContent.length : 0; }
                    var lastBodyLen = bodySize();
                    var timer = null, observer = null, confirmTimer = null, finished = false;
                    function stopWatch() {
                        finished = true;
                        // 끝난 요청을 진행 중으로 보고 끼워넣기가 기다리지 않게 함 (다른 요청이 이어받았으면 그대로 둠)
                        if (window.__mbtaReqId === reqId) {
                            window.__mbtaReqId = null;
                            window.__mbtaHoldUntil = 0;
                        }
                        clearInterval(timer);
                        clearTimeout(confirmTimer);
                        if (observer) observer.disconnect();
                        if (window.__mbtaSetInterval === setCheckInterval) window.__mbtaSetInterval = null;
                    }
                    var intervalMs = 0;
                    function setCheckInterval(ms) {
                        if (finished) return;
                        // 안 보던 창을 보기 시작해 간격이 짧아지면 다음 차례를 기다리지 않고 바로 한 번 확인
                        var nowWatching = intervalMs > 0 && ms < intervalMs;
                        intervalMs = ms;
                        clearInterval(timer);
                        timer = setInterval(check, ms);
                        window.__mbtaTimers.push(timer);
                        if (nowWatching) check();
                    }
                    // 일반 채팅(ChatGPT/Claude/Gemini)은 셀렉터만 사용, 그 외(Claude Code 웹 등)는 화면 텍스트 증가분도 보조로 사용
                    var useBodyFallback = (!isCodeWeb && kind !== 'CHATGPT_WEB' && kind !== 'CLAUDE_WEB' && kind !== 'GEMINI_WEB');
                    var needsDelivery = needsDeliveryCheck;
                    var delivered = !needsDelivery;
                    // 답 완료. Claude Code 웹은 화면이 긴 답의 앞부분을 그리지 않으므로 기록 API 에서 이 글에 대한 답 전체를 읽어 씀
                    function finishReply(screenText) {
                        var sent = false;
                        function send(t) {
                            if (sent) return;
                            sent = true;
                            inlineMedia(t || screenText, function(full) { if (window.MbtABridge) window.MbtABridge.onDone(reqId, full); });
                        }
                        var sm = /\/code\/(session_[A-Za-z0-9]+)/.exec(location.pathname || '');
                        if (!isCodeWeb || !sm) { send(''); return; }
                        setTimeout(function() { send(''); }, 8000);
                        function norm(t) { return (t || '').replace(/\s+/g, ' ').trim(); }
                        try {
                            codeLog(sm[1], function(list) {
                                if (!list) { send(''); return; }
                                // 마지막 내 글이 이번에 보낸 글일 때만 그 뒤의 답을 씀 (끼워넣은 글 등은 화면에서 읽은 글을 씀)
                                for (var i = list.length - 1; i >= 0; i--) {
                                    if (list[i].role !== 'user') continue;
                                    var want = norm(promptText).slice(0, 40);
                                    var next = list[i + 1];
                                    send(want && norm(list[i].content).indexOf(want) === 0 && next && next.role === 'assistant' ? next.content : '');
                                    return;
                                }
                                send('');
                            });
                        } catch (e) { send(''); }
                    }
                    function check() {
                        if (finished) return;
                        if (window.__mbtaReqId !== reqId) { stopWatch(); return; }
                        var now = Date.now();
                        var bodyNow = bodySize();
                        var activity = bodyNow !== lastBodyLen;
                        lastBodyLen = bodyNow;
                        var streamingNow = site.working();
                        // 질문 카드(건너뛰기 버튼)가 떠 있으면 사용자 답을 기다리는 중이므로 시간 초과/완료로 보지 않음
                        if (!streamingNow && liveSkipOnScreen()) streamingNow = true;
                        if (isCodeWeb) {
                            // 화면 변화 없이 10분(500ms 틱 1200회)이 지나면 '작업 중' 상태여도 생성 중으로 보지 않음
                            if (activity || !streamingNow) lastActivityAt = now;
                            streamingNow = streamingNow && (now - lastActivityAt) < 600000;
                        }
                        // 끼워넣은 글이 대기 중일 때 웹이 아직 일하는지 보는 기준
                        if (streamingNow) window.__mbtaWorkingAt = now;
                        // 끼워넣은 글을 웹이 이어받는 동안에는 지금 답이 멈춰 보여도 끝내지 않음
                        if (now < (window.__mbtaHoldUntil || 0)) streamingNow = true;
                        if (activity || streamingNow) lastActiveAt = now;
                        if (!delivered) {
                            delivered = isCodeWeb ? deliveredNow() : (newUserTurn() || getLatestMsgText().count > before.count);
                            if (!delivered) {
                                // 웹이 이전 작업 중이면 내 글은 그 뒤에 올라가므로 계속 기다림
                                if (!streamingNow && now - startAt > 45000) {
                                    // 내 글 칸을 하나도 못 찾는 Gemini 화면은 선택자가 바뀐 것일 수 있어, 글이 입력창을 떠났으면 판정하지 않음
                                    if (!isCodeWeb && !allTurns().length && !inputRemaining()) { delivered = true; return; }
                                    stopWatch();
                                    window.__mbtaClearDraft();
                                    window.MbtABridge.onError(reqId, 'NOT_DELIVERED', '보낸 글이 웹 대화에 올라간 것을 확인하지 못했습니다. 이전 답은 새 답으로 표시하지 않았습니다. 다시 보내기 전에 👁️ 웹 화면을 확인해 주세요.' + (isCodeWeb ? ' [전송 진단 ' + sendDiag() + ']' : ''));
                                }
                                return;
                            }
                            lastActiveAt = now;
                        }
                        // 화면이 계속 변하거나 생성 중이면 오래 걸려도 계속 기다림. 3분간 변화가 없거나 90분이 넘으면 종료
                        if (now - startAt > 90 * 60 * 1000 || now - lastActiveAt > 180 * 1000) {
                            stopWatch();
                            if (lastText) {
                                var doneText = isCodeWeb ? lastText + '\n\n(⚠️ 응답 대기 시간 초과 — 일부만 수신되었을 수 있음)' : lastText;
                                inlineMedia(doneText, function(full) { window.MbtABridge.onDone(reqId, full); });
                            } else {
                                window.__mbtaClearDraft();
                                window.MbtABridge.onError(reqId, 'TIMEOUT', '응답 시간이 초과되었습니다. [전송 진단 ' + sendDiag() + ']');
                            }
                            return;
                        }

                        var cur = getLatestMsgText();
                        var candidate = '';
                        if (cur.count > before.count || (cur.text && cur.text !== before.text)) {
                            candidate = cur.text;
                        }
                        // Gemini 는 답변 칸이 생기기 전 화면에 늘어난 글이 내가 보낸 질문이라 본문 전체로 대신 읽지 않음
                        if (!candidate && (useBodyFallback || (cur.count === 0 && kind !== 'GEMINI_WEB')) && document.body) {
                            var bodyText = document.body.innerText || '';
                            if (bodyText.length > beforeBodyLen + promptText.length + 5) {
                                candidate = bodyText.slice(beforeBodyLen).trim();
                                if (candidate.indexOf(promptText) === 0) {
                                    candidate = candidate.slice(promptText.length).trim();
                                }
                            }
                        }

                        if (candidate && candidate !== lastText) {
                            lastText = candidate;
                            stableSince = now;
                            if (window.MbtABridge) window.MbtABridge.onChunk(reqId, lastText);
                        } else if (lastText) {
                            if (!streamingNow && !activity) {
                                // 마지막 텍스트 변화 후 2.5초 경과하면 완료
                                if (now - stableSince >= 2500) {
                                    stopWatch();
                                    finishReply(lastText);
                                }
                            } else {
                                stableSince = now;
                            }
                        }
                    }
                    sendState = function() { return { attempts: sendAttempts, clicked: lastClickAt !== 0, entered: entered, delivered: needsDelivery && delivered, reply: !!lastText }; };
                    pollReply = check;
                    window.__mbtaSetInterval = setCheckInterval;
                    window.__mbtaAnchor = null;
                    window.__mbtaCheck = check;
                    setCheckInterval(checkMs);
                    // 생성이 끝나는 순간(중지 버튼이 사라짐)은 확인 간격을 기다리지 않고 바로 확인
                    var wasStreaming = false, lastProbeAt = 0;
                    function confirmDone(left) {
                        clearTimeout(confirmTimer);
                        confirmTimer = setTimeout(function() {
                            check();
                            if (!finished && left > 1) confirmDone(left - 1);
                        }, 2700);
                        window.__mbtaTimers.push(confirmTimer);
                    }
                    try {
                        observer = new MutationObserver(function() {
                            if (finished) return;
                            if (window.__mbtaReqId !== reqId) { stopWatch(); return; }
                            var t = Date.now();
                            if (t - lastProbeAt < 500) return;
                            lastProbeAt = t;
                            var s = site.working();
                            if (wasStreaming && !s) { check(); confirmDone(2); }
                            wasStreaming = s;
                        });
                        observer.observe(document.body, { childList: true, subtree: true, attributes: true, attributeFilter: ['aria-label', 'data-is-streaming'] });
                    } catch(e) {}
                    trySend();
                }
                window.__mbtaTimers.push(setTimeout(startSend, proceedDelay));
            }

            var waitTries = 0;
            var readyTries = 0, lastRowCount = -1, sameRowCount = 0;
            // claude.ai/code 의 기존 대화: 대화 줄이 나타나고 수가 1.2초 동안 그대로일 때까지 기다림 (최대 20초)
            function transcriptReady() {
                if (!isCodeWeb || !/\/code\/session_/.test(location.pathname || '')) return true;
                var count = queryAllDeep('[data-testid="transcript-row"], [data-testid="user-message"]').length;
                sameRowCount = (count > 0 && count === lastRowCount) ? sameRowCount + 1 : 0;
                lastRowCount = count;
                return sameRowCount >= 3 || ++readyTries >= 50;
            }
            var waitTimer = setInterval(function() {
                if (window.__mbtaReqId !== reqId) { clearInterval(waitTimer); return; }
                var found = findAnyEditable();
                if (found && !transcriptReady()) return;
                if (found) {
                    clearInterval(waitTimer);
                    proceedWithInput(found);
                    return;
                }
                waitTries++;
                if (waitTries >= 25) {
                    clearInterval(waitTimer);
                    if (window.MbtABridge) {
                        var loc = (location.hostname || '') + (location.pathname || '');
                        var iframeEls = document.querySelectorAll('iframe');
                        var iframes = iframeEls.length;
                        var iframeInfo = '';
                        if (iframes > 0) {
                            try {
                                var f0 = iframeEls[0];
                                var r0 = f0.getBoundingClientRect();
                                iframeInfo = ', f0=' + (f0.src || '').slice(0, 60) + ' [' + Math.round(r0.width) + 'x' + Math.round(r0.height) + ']';
                            } catch(e) {}
                        }
                        var ta = queryAllDeep('textarea, input, [contenteditable]').length;
                        if (window.__mbtaReqId === reqId) window.__mbtaReqId = null;
                        window.MbtABridge.onError(reqId, 'NEED_LOGIN', '입력창을 찾을 수 없습니다 (' + loc + ', iframe=' + iframes + iframeInfo + ', editable=' + ta + '). 상단 👁️ 버튼으로 화면 상태를 확인해주세요.');
                    }
                }
            }, 400);
            window.__mbtaTimers.push(waitTimer);
        })();
    """.trimIndent()
}


/** 새로고침 전 화면이 아니고 내용이 생긴 웹 화면인지 */
internal const val NEW_PAGE_UP_JS =
    "(!window.__mbtaOldPage && /^https?:/.test(location.protocol) && !!document.body && document.body.getElementsByTagName('*').length > 0)"

/** 새로고침 전에 열린 화면의 세션 목록을 읽어 보는 시간 */
/** 답변이 끝난 뒤 목록을 읽기까지의 여유 (대기 중인 다음 전송이 먼저 시작되게) */
internal const val AFTER_REPLY_DELAY_MS = 1_500L
/** 답변 뒤에 같은 목록의 메뉴를 다시 여는 최소 간격 */
internal const val LIST_REREAD_MS = 10 * 60_000L
internal const val EARLY_SESSIONS_MS = 2_000L

internal const val MOBILE_UA =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
/** React/Radix 메뉴는 click만으로는 안 열리는 경우가 있어 포인터/마우스 이벤트 전체를 발생시킴 */
internal const val FULL_CLICK_JS = """
    // 메뉴를 열기 전에 화면에 보이던 요소를 기억해 두었다가, 열린 뒤 새로 보이는 요소만 메뉴 항목 후보로 사용
    // (대화 내용에 "opus", "높음" 같은 글자가 있어도 그걸 누르지 않도록)
    function isShown(el) {
        try { return !!(el.offsetParent || (el.getClientRects && el.getClientRects().length)); } catch (e) { return true; }
    }
    function snapshotVisible() {
        var set = new Set();
        var all = queryAllDeep('*');
        for (var i = 0; i < all.length; i++) { if (isShown(all[i])) set.add(all[i]); }
        return set;
    }
    function fullClick(el) {
        try {
            el.scrollIntoView({ block: 'center' });
            var r = el.getBoundingClientRect();
            var x = r.left + r.width / 2, y = r.top + r.height / 2;
            var o = { bubbles: true, cancelable: true, view: window, clientX: x, clientY: y, button: 0, buttons: 1, pointerId: 1, pointerType: 'mouse', isPrimary: true };
            ['pointerover', 'pointerenter', 'mouseover', 'pointerdown', 'mousedown', 'pointerup', 'mouseup', 'click'].forEach(function(t) {
                var ev;
                try { ev = (t.indexOf('pointer') === 0) ? new PointerEvent(t, o) : new MouseEvent(t, o); } catch (e) { ev = new MouseEvent(t === 'click' ? 'click' : t.replace('pointer', 'mouse'), o); }
                el.dispatchEvent(ev);
            });
        } catch (e) { try { el.click(); } catch (e2) {} }
    }
"""

/**
 * 웹의 작업 중 상태를 표시용으로. 작업 중인지는 web-sites.js 가 판정하고,
 * Claude Code 웹은 busy 상태의 작업 줄에서 개수·이름·시간을 더함
 */
internal const val ACTIVITY_JS = """
    function webActivity() {
        if (!mbtaSite('').working()) return '';
        var busy = queryAllDeep('[data-cds="TurnStatus"][data-state="busy"]').filter(function(el) {
            return !(el.closest && el.closest('[data-testid="code-working-line"]'));
        });
        // 이름과 시간은 같은 줄 하나에서만 읽음 (다른 줄의 값이 섞이지 않게)
        var name = '', elapsed = '';
        if (busy.length) {
            var row = busy[busy.length - 1];
            var text = (row.textContent || '').replace(/\s+/g, ' ').trim();
            var time = /((\d+\s*(시간|분|초|h|m|s)\s*)+)/.exec(text);
            if (time) elapsed = time[1].trim();
            var run = row.querySelector && row.querySelector('button[aria-label^="백그라운드에서 실행: "], button[aria-label^="Run in background: "]');
            if (run) {
                name = run.getAttribute('aria-label').replace(/^[^:]*: /, '');
            } else {
                // 줄의 글: 반짝임용 복사본으로 같은 글이 두 번 나오면 한 번만
                name = text.replace(time ? time[1] : '', '').replace(/\s*(실행 중|running)\s*$/i, '').trim();
                var half = name.length / 2;
                if (name.length % 2 === 1 && name.slice(0, Math.floor(half)) === name.slice(Math.ceil(half))) name = name.slice(0, Math.floor(half));
                if (name.length > 2 && name.slice(0, name.length / 2).trim() === name.slice(name.length / 2).trim()) name = name.slice(0, name.length / 2).trim();
            }
        }
        return JSON.stringify({ tasks: busy.length, name: name, elapsed: elapsed });
    }
"""

/** claude.ai/code 대화 행의 텍스트 추출: 코드 블록(pre)을 ```로 감싸 포함하고 shadow DOM까지 읽음 (innerText는 둘 다 놓칠 수 있음) */
/**
 * Claude Code 웹의 대화 기록. 웹 화면은 보이는 곳 근처의 줄만 그려 긴 답·긴 대화를 화면에서 다 읽을 수 없으므로,
 * 웹이 대화를 받아 오는 기록 API 를 같은 로그인으로 불러 읽음. 지난번에 받은 뒤의 기록만 이어서 받음
 */
internal const val CODE_LOG_JS = """
    function codeOrgId() {
        var m = /(?:^|;\s*)lastActiveOrg=([0-9a-f-]{36})/.exec(document.cookie || '');
        if (m) return m[1];
        var names = [];
        try { names = performance.getEntriesByType('resource').map(function(e) { return e.name; }); } catch (e) {}
        for (var i = names.length - 1; i >= 0; i--) {
            var o = /\/organizations\/([0-9a-f-]{36})/.exec(names[i]);
            if (o) return o[1];
        }
        return null;
    }
    // 기록 하나를 대화 글로 줄임: 사람이 보낸 글과 답의 글만 (도구 실행·결과, 하위 작업, 자동으로 넣은 글은 뺌)
    function codeLogItem(e) {
        if (!e || e.parent_tool_use_id || !e.message) return null;
        var c = e.message.content;
        var blocks = typeof c === 'string' ? [{ type: 'text', text: c }] : (Array.isArray(c) ? c : []);
        var texts = [];
        for (var i = 0; i < blocks.length; i++) {
            if (blocks[i] && blocks[i].type === 'tool_result') return null;
            if (blocks[i] && blocks[i].type === 'text' && blocks[i].text) texts.push(blocks[i].text);
            // 답에 든 이미지·문서 블록 (도구 결과는 답이 아니라 뺌)
            if (blocks[i] && e.type === 'assistant' && (blocks[i].type === 'image' || blocks[i].type === 'document')) {
                var src = blocks[i].source || {};
                var ref = src.type === 'base64' && src.data ? 'data:' + src.media_type + ';base64,' + src.data
                    : (/^https?:\/\/[^\s()]+$/.test(src.url || '') ? src.url : '');
                if (!ref) texts.push('[⚠️ 표시하지 못한 요소: ' + blocks[i].type + ' — 웹에서 보기]');
                else if (blocks[i].type === 'image') texts.push('![이미지](' + ref + ')');
                else texts.push('[📎 ' + String(blocks[i].title || '문서').replace(/[\[\]\n]+/g, ' ') + '](' + ref + ')');
            }
        }
        var text = texts.join('\n').trim();
        if (!text) return null;
        if (e.type === 'user') {
            if (e.isSynthetic || /^\[Request interrupted/.test(text)) return null;
            return { role: 'user', content: text };
        }
        if (e.type === 'assistant') return { role: 'assistant', content: text };
        return null;
    }
    // 대화 글 목록. 한 답이 도구 실행으로 나뉜 글은 하나로 합침
    function codeLogMessages(items) {
        var out = [];
        for (var i = 0; i < items.length; i++) {
            var prev = out.length ? out[out.length - 1] : null;
            if (prev && prev.role === 'assistant' && items[i].role === 'assistant') prev.content += '\n\n' + items[i].content;
            else out.push({ role: items[i].role, content: items[i].content });
        }
        return out;
    }
    function codeHeaders(org) {
        return { 'anthropic-version': '2023-06-01', 'anthropic-beta': 'ccr-byoc-2025-07-29', 'x-organization-uuid': org };
    }
    // done(true: 세션을 돌리는 컴퓨터와 끊김, false: 연결됨, null: 알 수 없음)
    function codeOffline(sid, done) {
        var org = codeOrgId();
        if (!org || !window.fetch) { done(null); return; }
        fetch('/v1/sessions/' + sid, { credentials: 'include', headers: codeHeaders(org) })
            .then(function(r) { if (!r.ok) throw new Error('http ' + r.status); return r.json(); })
            .then(function(j) {
                var state = j && j.connection_status;
                // 터미널에서 정상 종료한 세션은 보관 상태가 되고 connection_status 가 없을 수 있음
                var archived = /archived/i.test((j && j.session_status) || '');
                done(state === 'disconnected' || archived ? true : state === 'connected' ? false : null);
            })
            .catch(function() { done(null); });
    }
    // done(목록, 새 기록이 있었는지). 열린 화면이 그 세션이 아니거나 읽지 못하면 done(null)
    function codeLog(sid, done) {
        var m = /\/code\/(session_[A-Za-z0-9]+)/.exec(location.pathname || '');
        var org = codeOrgId();
        if (!m || m[1] !== sid || !org || !window.fetch) { done(null, false); return; }
        var log = window.__mbtaCodeLog;
        if (!log || log.sid !== sid) log = window.__mbtaCodeLog = { sid: sid, items: [], seen: {}, lastId: null };
        var before = log.lastId, pages = 0;
        function next() {
            var url = '/v1/sessions/' + sid + '/events?limit=500' + (log.lastId ? '&after_id=' + encodeURIComponent(log.lastId) : '');
            fetch(url, { credentials: 'include', headers: codeHeaders(org) })
                .then(function(r) { if (!r.ok) throw new Error('http ' + r.status); return r.json(); })
                .then(function(j) {
                    var data = (j && j.data) || [];
                    for (var i = 0; i < data.length; i++) {
                        var e = data[i];
                        if (!e || !e.uuid || log.seen[e.uuid]) continue;
                        log.seen[e.uuid] = 1;
                        var it = codeLogItem(e);
                        if (it) log.items.push(it);
                    }
                    if (data.length) log.lastId = j.last_id || data[data.length - 1].uuid;
                    pages++;
                    if (j && j.has_more && data.length && pages < 40) next();
                    else done(codeLogMessages(log.items), log.lastId !== before);
                })
                .catch(function() { done(null, false); });
        }
        next();
    }
"""

internal const val ROW_TEXT_JS = """
    var ROW_SKIP_TESTIDS = { 'message-actions': 1, 'epitaxy-read-aloud': 1, 'user-message-actions': 1, 'user-message-copy': 1, 'code-working-line': 1, 'response-status-announcer': 1, 'jump-to-latest': 1, 'user-message': 1 };
    // 수식: 웹은 화면용 글자 조각과 MathML 을 함께 두므로 그대로 읽으면 기호마다 줄이 바뀌고 두 번 나옴. 한 줄 글자로 바꿈
    var SUP_CHARS = scriptMap('0123456789+-−=()abcdefghijklmnoprstuvwxyzT', '⁰¹²³⁴⁵⁶⁷⁸⁹⁺⁻⁻⁼⁽⁾ᵃᵇᶜᵈᵉᶠᵍʰⁱʲᵏˡᵐⁿᵒᵖʳˢᵗᵘᵛʷˣʸᶻᵀ');
    var SUB_CHARS = scriptMap('0123456789+-−=()aehijklmnoprstuvx', '₀₁₂₃₄₅₆₇₈₉₊₋₋₌₍₎ₐₑₕᵢⱼₖₗₘₙₒₚᵣₛₜᵤᵥₓ');
    var MATH_ACCENTS = { '¯': '̄', 'ˉ': '̄', '‾': '̄', '^': '̂', 'ˆ': '̂', '→': '⃗', '⃗': '⃗', '~': '̃', '∼': '̃', '˜': '̃', '˙': '̇' };
    var MATH_SPACED_OPS = /^[=≈≠≤≥<>+\-−×÷⋅±∓→←⇒⇔∝≡∈∼≃≅]/;
    function scriptMap(from, to) {
        var map = {}, f = Array.from(from), t = Array.from(to);
        for (var i = 0; i < f.length; i++) map[f[i]] = t[i];
        return map;
    }
    function mathKids(node) {
        return Array.prototype.filter.call(node.childNodes, function(c) { return c.nodeType === 1; });
    }
    // 위·아래 첨자. 모든 글자에 작은 글자가 있으면 그것을, 아니면 ^ _ 로 적음
    function mathScript(text, map, mark) {
        var s = text.replace(/\s+/g, '');
        if (!s) return '';
        if (s === '∘') return '°';
        if (/^[′″]+/.test(s)) return s;
        var chars = Array.from(s);
        if (chars.every(function(c) { return map[c]; })) return chars.map(function(c) { return map[c]; }).join('');
        return mark + (chars.length > 1 ? '(' + s + ')' : s);
    }
    // 분수·제곱근 안의 식이 한 덩어리가 아니면 괄호로 묶음
    function mathGroup(text) {
        var t = text.trim();
        return /^[\p{L}\p{N}\p{M}.,′]*$/u.test(t) ? t : '(' + t + ')';
    }
    function mathRow(nodes) {
        var out = '', operandBefore = false;
        for (var i = 0; i < nodes.length; i++) {
            var n = nodes[i];
            var t = mathText(n);
            if ((n.tagName || '').toLowerCase() === 'mo') {
                // 맨 앞이나 다른 연산자 뒤의 부호(-x)는 띄우지 않음
                if (operandBefore && MATH_SPACED_OPS.test(t)) { out += ' ' + t + ' '; operandBefore = false; continue; }
                operandBefore = /^[)\]}|!′%]/.test(t);
            } else if (t.trim()) {
                operandBefore = true;
            }
            out += t;
        }
        return out;
    }
    function mathText(node) {
        var tag = (node.tagName || '').toLowerCase();
        var kids = mathKids(node);
        function k(i) { return kids[i] ? mathText(kids[i]).trim() : ''; }
        if (tag === 'annotation' || tag === 'annotation-xml' || tag === 'mphantom') return '';
        if (tag === 'semantics') return kids[0] ? mathText(kids[0]) : '';
        if (tag === 'mspace') return ' ';
        if (!kids.length) return (node.textContent || '').replace(/[\u2061-\u2064\u200B]/g, '').replace(/\s+/g, ' ');
        if (tag === 'msup') return k(0) + mathScript(k(1), SUP_CHARS, '^');
        if (tag === 'msub' || tag === 'munder') return k(0) + mathScript(k(1), SUB_CHARS, '_');
        if (tag === 'msubsup' || tag === 'munderover') return k(0) + mathScript(k(1), SUB_CHARS, '_') + mathScript(k(2), SUP_CHARS, '^');
        if (tag === 'mover') return MATH_ACCENTS[k(1)] ? k(0) + MATH_ACCENTS[k(1)] : k(0) + mathScript(k(1), SUP_CHARS, '^');
        if (tag === 'mfrac') return mathGroup(k(0)) + '/' + mathGroup(k(1));
        if (tag === 'msqrt') return '√' + mathGroup(mathRow(kids));
        if (tag === 'mroot') return mathScript(k(1), SUP_CHARS, '^') + '√' + mathGroup(k(0));
        if (tag === 'mtable') return kids.map(function(r) { return mathText(r).trim(); }).join('\n');
        if (tag === 'mtr' || tag === 'mlabeledtr') return kids.map(function(c) { return mathText(c).trim(); }).filter(function(c) { return c; }).join(' ');
        return mathRow(kids);
    }
    function findMath(node) {
        if ((node.tagName || '').toLowerCase() === 'math') return node;
        var kids = mathKids(node);
        for (var i = 0; i < kids.length; i++) {
            var found = findMath(kids[i]);
            if (found) return found;
        }
        return null;
    }
    // KaTeX 가 MathML 안에 적어 두는 LaTeX 원문
    function texAnnotation(node) {
        if ((node.tagName || '').toLowerCase() === 'annotation') {
            return node.getAttribute('encoding') === 'application/x-tex' ? (node.textContent || '') : null;
        }
        var kids = mathKids(node);
        for (var i = 0; i < kids.length; i++) {
            var found = texAnnotation(kids[i]);
            if (found !== null) return found;
        }
        return null;
    }
    // 이 요소가 수식 하나면 앱에 넘길 글을, 아니면 null 을 돌려줌.
    // LaTeX 원문(data-math 또는 KaTeX annotation)이 있으면 앱이 수식으로 그리도록 \( \) 나 \[ \] 로 감싸고, 없으면 MathML 을 한 줄 글자로 바꿈
    function formulaText(node, tag) {
        var tex = node.getAttribute ? node.getAttribute('data-math') : null;
        var katex = !!(node.classList && node.classList.contains('katex'));
        if (tag !== 'math' && !katex && tex === null) return null;
        var math = findMath(node);
        var source = (tex || texAnnotation(node) || '').replace(/\s*\n\s*/g, ' ').trim();
        if (source) {
            var parent = node.parentElement;
            var display = hasClass(node, 'math-block') || hasClass(node, 'katex-display') || !!(parent && hasClass(parent, 'katex-display')) ||
                !!(math && math.getAttribute && math.getAttribute('display') === 'block');
            return display ? '\u0001\\[' + source + '\\]\u0001' : '\\(' + source + '\\)';
        }
        var text = math ? mathText(math).replace(/[ \t\u00A0]+/g, ' ').trim() : '';
        if (!text) return null;
        // 따로 한 줄을 차지하는 수식은 앞뒤를 나눔
        return hasClass(node, 'math-block') || text.indexOf('\n') >= 0 ? '\u0001' + text + '\u0001' : text;
    }
    // 앱은 \[ \] 를 한 줄을 통째로 차지할 때만 수식으로 읽으므로, 표 칸·인용·제목·목록 첫 줄에서는 문장 속 수식으로 바꿈
    function asInlineFormula(text) {
        return text.replace(/\\\[([\s\S]*?)\\\]/g, function(m, tex) { return '\\(' + tex + '\\)'; });
    }
    function hasClass(node, name) {
        return !!(node.classList && node.classList.contains(name));
    }
    // ── 이미지·미디어: 글로 읽히지 않는 것도 마크다운 표시로 남김 (web-media-v1) ──
    var MEDIA_SELECTOR = 'img, video, audio, canvas, svg, iframe, object, embed';
    var MEDIA_MAX_ITEMS = 20, MEDIA_MAX_BYTES = 25000000;
    function mediaStore() { return window.__mbtaMedia || (window.__mbtaMedia = { byKey: {}, bySrc: {}, byImg: {}, data: {}, loading: {}, n: 0 }); }
    // 기기에 옮겨야 하는 것(data:, blob:, canvas, svg)은 답이 끝날 때까지 짧은 이름으로 둠. 같은 것은 늘 같은 이름
    function mediaKey(source) {
        var store = mediaStore();
        var key = typeof source === 'string' ? store.bySrc[source] : source.__mbtaKey;
        if (!key) {
            key = 'm' + (++store.n);
            if (typeof source === 'string') store.bySrc[source] = key; else source.__mbtaKey = key;
        }
        store.byKey[key] = source;
        return 'mbta-media:' + key;
    }
    function encodeRef(url) {
        return String(url).replace(/[\s()<>|\[\]]/g, function(c) {
            return c === '(' ? '%28' : (c === ')' ? '%29' : encodeURIComponent(c));
        });
    }
    function mediaLabel(text) { return String(text || '').replace(/[\[\]\n\r|\u0001\u0002\u0003]+/g, ' ').trim().slice(0, 200); }
    function mediaAttr(node, name) { return (node.getAttribute && node.getAttribute(name)) || ''; }
    function mediaRef(src) {
        if (/^(data|blob):/i.test(src)) return mediaKey(src);
        if (!/^https?:/i.test(src)) {
            try { src = new URL(src, location.href).href; } catch (e) { return null; }
        }
        return /^https?:\/\//i.test(src) ? encodeRef(src) : null;
    }
    function mediaSrc(node) {
        var src = node.currentSrc || node.src || mediaAttr(node, 'src');
        var lazy = mediaAttr(node, 'data-src');
        // 지연 로딩: 진짜 주소는 data-src 에 있고 src 는 작은 자리 그림
        if (lazy && (!src || (/^data:/i.test(src) && src.length < 200))) return lazy;
        return src ? String(src) : '';
    }
    // 화면에 보이는 긴 변. 알 수 없으면 0
    function mediaSide(node) {
        var declared = Math.max(parseInt(mediaAttr(node, 'width'), 10) || 0, parseInt(mediaAttr(node, 'height'), 10) || 0);
        // 아직 로드되지 않은 이미지의 자리 크기는 믿지 않음
        if (node.complete === false || node.naturalWidth === 0) return declared;
        var rect = null;
        try { rect = node.getBoundingClientRect(); } catch (e) {}
        var shown = rect ? Math.max(rect.width || 0, rect.height || 0) : 0;
        return shown || declared || node.naturalWidth || 0;
    }
    // 아이콘·아바타·파비콘
    function isDecoration(node) {
        if (mediaAttr(node, 'role') === 'presentation') return true;
        for (var p = node, i = 0; p && i < 4; p = p.parentElement, i++) {
            if (mediaAttr(p, 'aria-hidden') === 'true') return true;
        }
        return /avatar|favicon/i.test(mediaAttr(node, 'class') + ' ' + mediaAttr(node, 'src') + ' ' + mediaAttr(node, 'data-testid'));
    }
    function pageLink() {
        try { return /^https?:/.test(location.href) ? encodeRef(location.href) : ''; } catch (e) { return ''; }
    }
    function webNotice(mark, title) {
        var url = pageLink();
        return '\u0001[' + mark + ' ' + title + ' — 웹에서 보기]' + (url ? '(' + url + ')' : '') + '\u0001';
    }
    // 미디어 요소면 앱에 넘길 글(뺄 것이면 ''), 아니면 null
    function mediaText(node, tag) {
        var side, ref, src, label;
        if (tag === 'img') {
            if (isDecoration(node)) return '';
            var alt = mediaLabel(mediaAttr(node, 'alt'));
            side = mediaSide(node);
            if (side && side < 48) {
                if (!alt) return '';
                if (alt.length <= 8) return alt; // 그림 문자
            }
            src = mediaSrc(node);
            if (!src) return alt ? webNotice('⚠️', '표시하지 못한 이미지: ' + alt) : '';
            ref = mediaRef(src);
            if (ref && ref.indexOf('mbta-media:') === 0) {
                mediaStore().byImg[ref.slice(11)] = node;
            }
            return ref ? '\u0001![' + alt + '](' + ref + ')\u0001' : webNotice('⚠️', '표시하지 못한 이미지');
        }
        if (tag === 'video' || tag === 'audio') {
            var kind = tag === 'video' ? '동영상' : '음성';
            src = mediaSrc(node);
            if (!src && node.querySelector) { var source = node.querySelector('source'); if (source) src = mediaSrc(source); }
            label = mediaLabel(mediaAttr(node, 'aria-label') || mediaAttr(node, 'title')) || kind;
            if (/^https?:\/\//i.test(src)) return '\u0001[▶ ' + label + '](' + encodeRef(src) + ')\u0001';
            var poster = mediaAttr(node, 'poster');
            return (/^https?:\/\//i.test(poster) ? '\u0001![' + label + '](' + encodeRef(poster) + ')\u0001' : '') + webNotice('⚠️', '표시하지 못한 요소: ' + kind);
        }
        if (tag === 'canvas') {
            side = mediaSide(node);
            if (isDecoration(node) || (side && side < 96)) return '';
            return '\u0001![' + (mediaLabel(mediaAttr(node, 'aria-label')) || '차트') + '](' + mediaKey(node) + ')\u0001';
        }
        if (tag === 'svg') {
            // 크기를 모르는 svg 는 아이콘으로 봄
            if (isDecoration(node) || mediaSide(node) < 96) return '';
            return '\u0001![' + (mediaLabel(mediaAttr(node, 'aria-label')) || '도표') + '](' + mediaKey(node) + ')\u0001';
        }
        if (tag === 'iframe' || tag === 'object' || tag === 'embed') {
            side = mediaSide(node);
            if (side && side < 48) return '';
            label = mediaLabel(mediaAttr(node, 'title') || mediaAttr(node, 'aria-label'));
            return tag === 'iframe' ? webNotice('🧩', label || '위젯') : webNotice('⚠️', '표시하지 못한 요소: ' + (label || '삽입 객체'));
        }
        // Gemini Canvas / HTML 앱·문서 아티팩트 카드 (iframe 대신 커스텀 요소로 렌더링됨)
        if (/^(immersive-entry-chip|immersive-artifact|code-immersive|canvas-artifact|artifact-card)/.test(tag) ||
            /immersive-entry-chip|immersive-artifact|artifact-card/i.test(mediaAttr(node, 'class') + ' ' + mediaAttr(node, 'data-testid'))) {
            label = mediaLabel(mediaAttr(node, 'aria-label') || mediaAttr(node, 'title') || String(node.innerText || node.textContent || '').split('\n')[0]);
            return webNotice('🧩', label || 'HTML · 캔버스 문서');
        }
        return null;
    }
    // 버튼·본문 밖에서는 아이콘일 수 있어 큰 것(또는 크기를 모르는 것)만 꺼냄
    function bigMedia(node) {
        var tag = (node.tagName || '').toLowerCase();
        var side = mediaSide(node);
        if (side && side < 96) return '';
        return mediaText(node, tag) || '';
    }
    function hasMedia(node) { return !!(node.querySelector && node.querySelector('img, video, audio, canvas, iframe')); }
    function toDataUrl(source, done, imgNode) {
        var finished = false;
        function finish(value) { if (finished) return; finished = true; done(value && value.length <= MEDIA_MAX_BYTES * 4 / 3 + 100 ? value : null); }
        // blob 주소가 이미 해제됐더라도 화면에 그려진 <img> 가 남아 있으면 오프스크린 캔버스로 복구
        function captureImg(node) {
            try {
                if (!node || !node.complete || !node.naturalWidth || !node.naturalHeight || typeof document === 'undefined' || !document.createElement) return null;
                var w = node.naturalWidth, h = node.naturalHeight, maxSide = 1600;
                if (w > maxSide || h > maxSide) {
                    var s = maxSide / Math.max(w, h);
                    w = Math.max(1, Math.round(w * s));
                    h = Math.max(1, Math.round(h * s));
                }
                var canvas = document.createElement('canvas');
                canvas.width = w;
                canvas.height = h;
                var ctx = canvas.getContext && canvas.getContext('2d');
                if (!ctx) return null;
                ctx.drawImage(node, 0, 0, w, h);
                var png = canvas.toDataURL('image/png');
                if (png && png.length <= 1200000) return png;
                return canvas.toDataURL('image/jpeg', 0.9);
            } catch (e) { return null; }
        }
        // 앱은 SVG 를 그리지 못하므로 PNG 로 바꿈
        function raster(url, width, height) {
            try {
                var img = new Image();
                img.onload = function() {
                    try {
                        var canvas = document.createElement('canvas');
                        canvas.width = (width || img.width || 600) * 2;
                        canvas.height = (height || img.height || 400) * 2;
                        canvas.getContext('2d').drawImage(img, 0, 0, canvas.width, canvas.height);
                        finish(canvas.toDataURL('image/png'));
                    } catch (e) { finish(null); }
                };
                img.onerror = function() { finish(null); };
                img.src = url;
            } catch (e) { finish(null); }
        }
        try {
            if (!source) { finish(null); return; }
            if (typeof source !== 'string') {
                if ((source.tagName || '').toLowerCase() === 'canvas') { finish(source.toDataURL('image/png')); return; }
                var rect = source.getBoundingClientRect();
                raster('data:image/svg+xml;charset=utf-8,' + encodeURIComponent(new XMLSerializer().serializeToString(source)), rect.width, rect.height);
                return;
            }
            if (/^data:image\/svg/i.test(source)) { raster(source); return; }
            if (/^data:[^,]*;base64,/i.test(source)) { finish(source); return; }
            fetch(source).then(function(r) {
                if (r && r.ok === false) throw new Error('http ' + r.status);
                return r.blob();
            }).then(function(blob) {
                if (blob.size > MEDIA_MAX_BYTES) { finish(captureImg(imgNode)); return; }
                var reader = new FileReader();
                reader.onload = function() {
                    var url = String(reader.result);
                    if (/^data:image\/svg/i.test(url)) raster(url); else finish(url);
                };
                reader.onerror = function() { finish(captureImg(imgNode)); };
                reader.readAsDataURL(blob);
            }).catch(function() { finish(captureImg(imgNode)); });
        } catch (e) { finish(captureImg(imgNode)); }
    }
    function mediaKeys(text) {
        var keys = [], re = /mbta-media:(m\d+)/g, m;
        while ((m = re.exec(text))) if (keys.indexOf(m[1]) < 0) keys.push(m[1]);
        return keys.slice(0, MEDIA_MAX_ITEMS);
    }
    function loadMedia(key, done) {
        var store = mediaStore();
        if (key in store.data) { done(); return; }
        (store.loading[key] || (store.loading[key] = [])).push(done);
        if (store.loading[key].length > 1) return;
        toDataUrl(store.byKey[key], function(data) {
            store.data[key] = data || false;
            var waiting = store.loading[key];
            delete store.loading[key];
            waiting.forEach(function(f) { f(); });
        }, store.byImg && store.byImg[key]);
    }
    // 받아 둔 것을 글에 넣음. 실패한 것은 failed 로 바꿔 앱이 안내 글로 남기게 함
    function fillMedia(text) {
        var data = mediaStore().data;
        mediaKeys(text).forEach(function(key) {
            if (key in data) text = text.split('(mbta-media:' + key + ')').join('(' + (data[key] || 'mbta-media:failed') + ')');
        });
        return text;
    }
    // 답이 끝났을 때: 옮길 것을 data 주소로 바꾼 글을 done 에 넘김. 옮길 것이 없으면 바로 넘김
    function inlineMedia(text, done) {
        var keys = mediaKeys(text), left = keys.length, finished = false;
        function finish() { if (finished) return; finished = true; done(fillMedia(text)); }
        if (!left) { done(text); return; }
        setTimeout(finish, 15000);
        keys.forEach(function(key) { loadMedia(key, function() { if (--left === 0) finish(); }); });
    }
    // 화면 다시 읽기(기다릴 수 없음): 받아 둔 것은 넣고, 나머지는 받기 시작해 다음 읽기에서 넣음
    function inlineCachedMedia(text) {
        mediaKeys(text).forEach(function(key) { loadMedia(key, function() {}); });
        return fillMedia(text);
    }
    // innerText 로는 빠지거나 깨지는 것이 있는 답
    function needsRowText(node) {
        // pre: 코드 블록(특히 a2ui)을 ``` 로 감싸 읽어야 앱이 코드·A2UI 로 그림
        return !!(node.querySelector && node.querySelector('ol, ul, h1, h2, h3, h4, table, blockquote, strong, b, a[href], .katex, math, [data-math], pre, ' + MEDIA_SELECTOR));
    }
    function rowWalk(node, out, inPre) {
        if (node.nodeType === 3) {
            var v = node.nodeValue || '';
            if (!inPre) v = v.replace(/\s+/g, ' ');
            out.push(v);
            return;
        }
        if (node.nodeType !== 1) return;
        var tag = (node.tagName || '').toLowerCase();
        if (node.classList && node.classList.contains('sr-only')) return; // 화면 낭독용 숨은 글
        if (tag === 'table') {
            var trs = node.querySelectorAll('tr'), lines = [];
            for (var ti = 0; ti < trs.length; ti++) {
                var cells = trs[ti].querySelectorAll('th, td'), cols = [];
                for (var ci = 0; ci < cells.length; ci++) {
                    var cell = cells[ci];
                    // 수식·링크가 있는 칸은 본문처럼 읽음
                    var cellText = cell.querySelector && cell.querySelector('a[href], .katex, math, [data-math], ' + MEDIA_SELECTOR)
                        ? innerOf(cell, false).replace(/[\u0001\u0002\u0003\n]+/g, ' ') : (cell.textContent || '');
                    // 수식의 | 는 표 칸 구분과 겹치지 않게 같은 뜻의 명령으로 바꿈
                    cellText = asInlineFormula(cellText).replace(/\\\([\s\S]*?\\\)/g, function(m) { return m.replace(/\\\|/g, '\\Vert ').replace(/\|/g, '\\vert '); });
                    cols.push(cellText.replace(/\s+/g, ' ').trim().replace(/\|/g, '/'));
                }
                lines.push('| ' + cols.join(' | ') + ' |');
                if (ti === 0) lines.push('|' + cols.map(function() { return ' --- '; }).join('|') + '|');
            }
            out.push('\u0002' + lines.join('\n') + '\u0002');
            return;
        }
        if (tag === 'script' || tag === 'style' || tag === 'noscript') return;
        var tid = node.getAttribute ? node.getAttribute('data-testid') : null;
        if (tid && ROW_SKIP_TESTIDS[tid]) return;
        // 질문 카드는 답변 글이 아님
        if (node.getAttribute && node.getAttribute('data-question-card-slot') !== null) return;
        // Claude Code 웹: 진행 중인 단계 표시(TurnStatus, 이름·반짝이 복제본·경과 시간)는 답이 아님. 끝난 단계는 이름을 남김
        if (node.getAttribute && node.getAttribute('data-cds') === 'TurnStatus' && node.getAttribute('data-state') !== 'done') return;
        // 반짝이 효과용 복제 글과 단계 표시의 낭독용 알림은 같은 글이 두 번 읽힘
        if (node.getAttribute && node.getAttribute('data-cds-shimmer-clone') !== null) return;
        if (node.getAttribute && node.getAttribute('role') === 'status' && node.parentElement && node.parentElement.getAttribute
            && node.parentElement.getAttribute('data-cds') === 'TurnStatus') return;
        var st = null;
        try { st = window.getComputedStyle(node); } catch (e) {}
        if (st && (st.display === 'none' || st.visibility === 'hidden')) return;
        if (tag === 'br') { out.push('\n'); return; }
        // 버튼 글자는 답이 아니지만 그 안의 큰 이미지(생성 이미지 등)는 답임
        if (tag === 'button' || (node.getAttribute && node.getAttribute('role') === 'button')) {
            var inner = node.querySelectorAll ? node.querySelectorAll('img, video, canvas') : [];
            for (var bi = 0; bi < inner.length; bi++) out.push(bigMedia(inner[bi]));
            return;
        }
        var media = mediaText(node, tag);
        if (media !== null) { out.push(media); return; }
        var formula = formulaText(node, tag);
        if (formula !== null) {
            out.push(formula);
            return;
        }
        // 웹이 모양으로만 보여주는 구조는 글자로 읽히지 않으므로 마크다운 기호로 남김
        if (tag === 'hr') { out.push('\u0002---\u0002'); return; }
        // 목록의 번호·글머리는 브라우저가 그려 넣는 표시라 직접 붙임
        if (tag === 'li') {
            var num = listNumber(node);
            var body = trimBreaks(innerOf(node, inPre));
            if (body.indexOf('\\[') === 0) {
                var lineEnd = body.search(/[\u0001\u0002\n]/);
                body = lineEnd < 0 ? asInlineFormula(body) : asInlineFormula(body.slice(0, lineEnd)) + body.slice(lineEnd);
            }
            if (body) {
                var indent = '';
                for (var d = listDepth(node); d > 0; d--) indent += '\u0003\u0003';
                var marker = num !== null ? num + '.' : '-';
                out.push('\u0001' + indent + marker + (body.indexOf('```') === 0 ? '\n' : ' ') + body + '\u0001');
            }
            return;
        }
        if (!inPre) {
            var level = /^h[1-6]$/.test(tag) ? Number(tag.charAt(1)) : 0;
            if (level) {
                var title = asInlineFormula(trimBreaks(innerOf(node, false))).replace(/[\u0001\u0002\n]+/g, ' ').replace(/\*\*/g, '');
                if (title) out.push('\u0002' + '######'.slice(0, level) + ' ' + title + '\u0002');
                return;
            }
            if (tag === 'blockquote') {
                var quoted = asInlineFormula(finishText(innerOf(node, false)));
                if (quoted) out.push('\u0002' + quoted.split('\n').map(function(l) { return '> ' + l; }).join('\n') + '\u0002');
                return;
            }
            var wrap = (tag === 'strong' || tag === 'b') ? '**' : (tag === 'code' ? '`' : '');
            var href = tag === 'a' ? String(node.getAttribute('href') || '') : '';
            // 페이지 안에서만 열리는 첨부는 기기로 옮김
            if (tag === 'a' && (/^(blob|sandbox):/i.test(href) || (/^data:/i.test(href) && node.getAttribute('download') !== null))) {
                var fileName = mediaLabel(node.getAttribute('download') || trimBreaks(innerOf(node, false)).split(/[\u0001\u0002\n]/)[0]) || '파일';
                out.push(/^sandbox:/i.test(href) ? webNotice('⚠️', '표시하지 못한 첨부: ' + fileName) : '\u0001[📎 ' + fileName + '](' + mediaKey(href) + ')\u0001');
                return;
            }
            if (wrap || /^https?:\/\/[^)\s]+$/.test(href)) {
                var raw = innerOf(node, false);
                var word = raw.trim();
                // 이미지를 감싼 링크: 이미지와 링크를 함께 남김
                if (href && /!\[[^\]]*\]\(/.test(raw)) {
                    var target = encodeRef(href), only = trimBreaks(raw);
                    if (/^!\[[^\]]*\]\([^)]*\)$/.test(only)) {
                        out.push(only.indexOf('](' + target + ')') >= 0 ? raw : '\u0001[' + only + '](' + target + ')\u0001');
                    } else {
                        out.push(raw, '\u0001[원본](' + target + ')\u0001');
                    }
                    return;
                }
                // 여러 줄이거나 안에 코드 블록이 있으면 기호를 붙이지 않음
                if (word && !/[\u0001\u0002\n]/.test(word) && !(wrap === '`' && word.indexOf('`') >= 0)) {
                    if (wrap) out.push(raw.replace(word, function() { return wrap + word + wrap; }));
                    else if (word !== href && word.indexOf(']') < 0) out.push(raw.replace(word, function() { return '[' + word + '](' + href + ')'; }));
                    else out.push(raw);
                    return;
                }
                if (wrap === '`' || href) { out.push(raw); return; }
            }
        }
        var isPre = (tag === 'pre');
        var block = st ? (st.display.indexOf('inline') !== 0 && st.display !== 'contents' && st.display !== 'ruby')
                       : /^(div|p|pre|li|ul|ol|h[1-6]|table|tr|blockquote)$/.test(tag);
        var hardBlock = /^(p|ul|ol|table)$/.test(tag) && !(/^(ul|ol)$/.test(tag) && listDepth(node) > 0);
        var BRK = hardBlock ? '\u0002' : '\u0001';
        // 코드의 언어가 a2ui 이면(class="language-a2ui") 펜스에 남김
        var preLang = isPre && Array.prototype.some.call(node.querySelectorAll ? node.querySelectorAll('code') : [], function(c) {
            return c.classList && c.classList.contains('language-a2ui');
        }) ? 'a2ui' : '';
        if (isPre) out.push('\n```' + preLang + '\n'); else if (block) out.push(BRK);
        var kids = node.shadowRoot ? node.shadowRoot.childNodes : node.childNodes;
        for (var i = 0; i < kids.length; i++) rowWalk(kids[i], out, inPre || isPre);
        if (isPre) out.push('\n```\n'); else if (block) out.push(BRK);
    }
    function innerOf(node, inPre) {
        var sub = [];
        var kids = node.shadowRoot ? node.shadowRoot.childNodes : node.childNodes;
        for (var i = 0; i < kids.length; i++) rowWalk(kids[i], sub, inPre);
        return sub.join('');
    }
    function trimBreaks(s) {
        return s.replace(/^[\s\u0001\u0002]+/, '').replace(/[\s\u0001\u0002]+$/, '');
    }
    // 바깥에 있는 목록 항목 수 (하위 목록의 들여쓰기)
    function listDepth(node) {
        var depth = 0;
        for (var p = node.parentElement; p; p = p.parentElement) {
            if ((p.tagName || '').toLowerCase() === 'li') depth++;
        }
        return depth;
    }
    // 번호 목록(ol) 항목의 번호. ol 의 start 와 항목의 value 를 따르고, 번호 목록이 아니면 null
    function listNumber(li) {
        var list = li.parentElement;
        if (!list || (list.tagName || '').toLowerCase() !== 'ol') return null;
        var start = parseInt(list.getAttribute('start'), 10);
        var n = isNaN(start) ? 1 : start;
        var items = list.childNodes;
        for (var i = 0; i < items.length; i++) {
            var it = items[i];
            if (it.nodeType !== 1 || (it.tagName || '').toLowerCase() !== 'li') continue;
            var value = parseInt(it.getAttribute('value'), 10);
            if (!isNaN(value)) n = value;
            if (it === li) return n;
            n++;
        }
        return null;
    }
    // ChatGPT·Gemini 답변: 평소에는 innerText, 목록·표·굵은 글씨·링크·수식 등이 있으면 빠지거나 깨지지 않게 rowText 로 읽음
    function plainReplyText(node) {
        if (needsRowText(node)) return rowText(node);
        return (node.innerText || '').trim();
    }
    function finishText(joined) {
        // 코드 블록 머리에 보이는 언어 이름(Python 등)은 펜스의 언어로 옮김
        var labeled = joined
            .replace(/(^|[\n\u0001\u0002])(Text|text|plaintext|Bash|bash|shell|Shell|sh|JSON|json|Kotlin|kotlin|kt|Python|python|py|JavaScript|Javascript|javascript|js|TypeScript|Typescript|typescript|ts|HTML|html|CSS|css|XML|xml|YAML|yaml|yml|Java|java|SQL|sql|Diff|diff|Markdown|markdown|md)[ \t]*[\n\u0001\u0002]+\x60\x60\x60\n/g,
                function(m, head, lang) { return head + '\x60\x60\x60' + lang.toLowerCase() + '\n'; });
        // 코드 블록 안은 들여쓰기와 빈 줄을 그대로 둠
        var parts = labeled.split(/(\x60\x60\x60[^\n\u0001\u0002\x60]*\n[\s\S]*?\n\x60\x60\x60)/);
        for (var i = 0; i < parts.length; i++) {
            if (i % 2 === 1) {
                parts[i] = parts[i].replace(/[\u0001\u0002]+/g, '\n')
                    .replace(/^(\x60\x60\x60[^\n]*\n)(?:[ \t]*\n)+/, '$1')
                    .replace(/(?:\n[ \t]*)+\n\x60\x60\x60$/, '\n\x60\x60\x60');
                continue;
            }
            // 블록 경계: 중첩 div가 빈 줄을 만들지 않도록 연속 경계는 하나로 합침 (문단/제목/목록만 빈 줄 유지)
            parts[i] = parts[i]
                .replace(/([\u0001\u0002])[ \t]+/g, '$1').replace(/[ \t]+([\u0001\u0002])/g, '$1')
                .replace(/[\u0001\u0002]*\u0002[\u0001\u0002]*/g, '\n\n')
                .replace(/\u0001+/g, '\n')
                .replace(/[ \t]+\n/g, '\n')
                .replace(/\n[ \t]+/g, '\n')
                .replace(/\n{3,}/g, '\n\n');
        }
        return parts.join('')
            // 사이트가 코드 블록 머리에 보이는 언어 이름 a2ui (블록 바로 앞이나 첫 줄)를 펜스 언어로
            .replace(/(^|\n)a2ui[ \t]*\n+\x60\x60\x60(?:a2ui)?[ \t]*\n/gi, '$1\x60\x60\x60a2ui\n')
            .replace(/\x60\x60\x60(?:a2ui)?[ \t]*\n\s*a2ui[ \t]*\n/gi, '\x60\x60\x60a2ui\n')
            .trim()
            .replace(/\u0003/g, ' ');
    }
    function rowText(row) {
        var out = [];
        rowWalk(row, out, false);
        var t = finishText(out.join(''));
        return t.replace(/^Claude\s*(응답|said|responded)\s*[:：]\s*/i, '');
    }
    // Claude 웹 답변: 본문(markdown) 영역만 읽어 낭독용 제목·생각 요약·버튼 글자를 제외
    function replyText(message) {
        var found = Array.prototype.slice.call(message.querySelectorAll('.standard-markdown, .progressive-markdown'));
        var blocks = found.filter(function(b) {
            for (var p = b.parentElement; p && p !== message; p = p.parentElement) {
                if (found.indexOf(p) >= 0) return false;
            }
            return true;
        });
        if (!blocks.length) {
            return message.getAttribute('data-is-streaming') === 'true' ? '' : rowText(message);
        }
        var texts = blocks.map(rowText);
        // 본문 영역 밖에 붙는 생성 이미지·파일 미리보기
        var outside = Array.prototype.slice.call(message.querySelectorAll(MEDIA_SELECTOR));
        for (var i = 0; i < outside.length; i++) {
            var skip = false;
            for (var q = outside[i]; q && q !== message; q = q.parentElement) {
                var testId = mediaAttr(q, 'data-testid');
                if (blocks.indexOf(q) >= 0 || (testId && ROW_SKIP_TESTIDS[testId])) { skip = true; break; }
            }
            if (!skip) texts.push(finishText(bigMedia(outside[i])));
        }
        return texts.filter(function(t) { return t; }).join('\n\n');
    }
"""

/** 모델/effort 선택 버튼 찾기: 입력창 근처의 '모델명+숫자' 버튼 우선 (사이드바의 'Claude' 같은 버튼을 잘못 고르지 않도록) */
/** 메뉴 항목 글자가 고른 모델인지 판정. 등급 1=완전 일치, 2=항목이 이름을 포함, 3=이름의 단어를 모두 포함, 0=아님 */
internal const val MODEL_MATCH_JS = """
    // 이미 선택된 항목인지. 가장 가까운 선택 항목 하나만 확인 (더 바깥의 상태를 보면 다른 모델도 선택된 것으로 오판)
    function isChecked(el) {
        for (var p = el, i = 0; p && p.getAttribute && i < 4; i++, p = p.parentElement) {
            var role = p.getAttribute('role');
            if (role === 'menuitemradio' || role === 'option') {
                return p.getAttribute('aria-checked') === 'true' || p.getAttribute('aria-selected') === 'true';
            }
            if (role === 'menu' || role === 'listbox' || role === 'group') return false;
        }
        return false;
    }
    function modelMatcher(target) {
        // 정규화: 소문자, 공백/하이픈 제거. 점은 버전 숫자 사이만 남김 (5 와 5.5 를 구분)
        function normText(s) { return (s || '').toLowerCase().replace(/[\s\-]+/g, ' ').replace(/\.(?![0-9])/g, '').replace(/(^|[^0-9])\./g, '$1').replace(/ /g, ''); }
        // 숫자로 시작하거나 끝나는 이름은 그 앞뒤에 숫자나 '.'으로 이어진 숫자가 있으면 다른 버전
        function has(text, name) {
            for (var i = text.indexOf(name); i !== -1; i = text.indexOf(name, i + 1)) {
                var headOk = !/^[0-9]/.test(name) || !/[0-9]\.?$/.test(text.slice(0, i));
                var tailOk = !/[0-9]$/.test(name) || !/^\.?[0-9]/.test(text.slice(i + name.length));
                if (headOk && tailOk) return true;
            }
            return false;
        }
        var targetN = normText(target);
        // 웹 메뉴에는 회사 이름이 없음 (Gemini 웹의 항목은 '4 Neon', '4 Hydrogen')
        var toks = String(target).toLowerCase().split(/[\s\-]+/).filter(function(t) { return t && t !== 'claude' && t !== 'gemini'; });
        return function(txt) {
            var nt = normText(txt);
            if (!nt || !targetN) return 0;
            if (nt === targetN) return 1;
            if (has(nt, targetN)) return 2;
            if (toks.length && toks.every(function(t) { return has(nt, normText(t)); })) return 3;
            return 0;
        };
    }
"""

/** 모델 메뉴에서 읽은 항목 글자 → 모델 이름 목록. effort 항목과 업그레이드 안내 항목은 뺌 */
internal const val MODEL_LIST_JS = """
    // 모델 버튼을 다시 눌러 닫음. Claude Code 에서는 Escape 가 진행 중인 답변을 멈출 수 있어 보내지 않음
    function closeModelMenu(picker, stillOpen) {
        // 닫혀 있는데 누르면 오히려 열림
        if (!stillOpen()) return;
        fullClick(picker);
        setTimeout(function() {
            if (!stillOpen() || location.pathname.indexOf('/code') === 0) return;
            var menu = document.querySelector('[role="menu"], [role="listbox"]') || document.body;
            menu.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', code: 'Escape', keyCode: 27, which: 27, bubbles: true }));
        }, 250);
    }
    // 선택 표시 아이콘의 글자(check 등)는 뺀 메뉴 항목의 줄
    function menuLines(text) {
        return String(text || '').split('\n').map(function(l) { return l.trim(); }).filter(function(l) {
            return l && !/^(check|check_circle|done|lock|expand_more|expand_less|keyboard_arrow_(up|down)|chevron_right)$/i.test(l);
        });
    }
    var EFFORT_LINE = /^(낮음|중간|보통|높음|매우 높음|엑스트라|최대|low|medium|high|extra high|extra|x-?high|max)( |$)/i;
    // 모델 메뉴 항목 중 effort 만 웹에 보이는 글자로
    function effortNames(items) {
        var names = [];
        for (var i = 0; i < items.length; i++) {
            var first = menuLines(items[i].text)[0] || '';
            var m = EFFORT_LINE.exec(first);
            if (m && names.indexOf(m[1]) < 0) names.push(m[1]);
        }
        return names;
    }
    // Claude 는 'effort' 하위 메뉴, Gemini 는 모델 메뉴 아래의 '사고 수준' 펼침 줄
    function openEffortSubmenu(visBefore) {
        var items = queryAllDeep('[role="menuitem"], [role="button"], button, [aria-expanded]');
        var best = null;
        var bestLength = 0;
        for (var i = 0; i < items.length; i++) {
            if (visBefore.has(items[i]) || !isShown(items[i])) continue;
            var text = menuLines(items[i].innerText).join(' ');
            if (!/^(노력|effort|사고 수준|thinking level)/i.test(text)) continue;
            // 겹쳐 있으면 안쪽(글이 가장 짧고 뒤에 나오는 것)을 누름
            if (!best || text.length <= bestLength) { best = items[i]; bestLength = text.length; }
        }
        // 이미 펼쳐져 있으면 누르지 않음 (누르면 접힘)
        if (!best || best.getAttribute('aria-expanded') === 'true') return false;
        fullClick(best);
        return true;
    }
    function modelNames(items) {
        var names = [];
        for (var i = 0; i < items.length; i++) {
            if (/upsell/i.test(items[i].testId || '')) continue;
            var lines = menuLines(items[i].text);
            if (!lines.length) continue;
            if (EFFORT_LINE.test(lines[0])) continue;
            // 설명이 첫 줄인 메뉴(Gemini)는 버전 숫자가 있는 짧은 줄이 모델 이름
            var name = lines.filter(function(l) { return /[0-9]/.test(l) && l.length <= 24; })[0] || lines[0];
            // 용도 이름으로 저장된 선택도 모델 이름으로 보여줄 수 있게 짝을 남김
            if (name !== lines[0] && typeof window !== 'undefined') {
                (window.__mbtaModelAlias = window.__mbtaModelAlias || {})[lines[0]] = name;
            }
            if (name.length <= 40 && names.indexOf(name) < 0) names.push(name);
        }
        return names;
    }
"""

/**
 * 진단용: '건너뛰기' 버튼에서 위로 올라가며 대화 내용·입력창을 포함하지 않는 가장 큰 영역을 글로 옮김.
 * 앱의 카드 해석과 무관하게 실제 구조를 남김. 아이콘 글자는 {U+코드} 로 표시. 카드가 없으면 빈 글
 */
internal const val CARD_DUMP_JS = """
    function dumpQuestionCard() {
        var skips = queryAllDeep('button, [role="button"]').filter(function(b) { return /^(건너뛰기|skip)$/i.test((b.textContent || '').trim()); });
        if (!skips.length) return '';
        var card = skips[skips.length - 1];
        for (var up = 0; up < 8 && card.parentElement; up++) {
            if (card.parentElement.querySelector('.ProseMirror, [data-testid="transcript-row"], [data-testid="user-message"]')) break;
            card = card.parentElement;
        }
        function visible(t) {
            return t.replace(/[\uE000-\uF8FF\u4E00-\u9FFF]/g, function(c) { return '{U+' + c.charCodeAt(0).toString(16).toUpperCase() + '}'; });
        }
        var out = [], size = 0;
        function walk(node, depth) {
            if (size > 7000) return;
            var line = '';
            if (node.nodeType === 3) {
                var t = node.nodeValue.trim();
                if (t) line = '"' + visible(t.slice(0, 60)) + '"';
            } else if (node.nodeType === 1) {
                line = node.tagName.toLowerCase();
                Array.prototype.slice.call(node.attributes).forEach(function(a) {
                    if (/^(role|type|name|disabled|checked|tabindex|class)$|^(aria|data)-/.test(a.name)) line += ' ' + a.name + '=' + visible(a.value.slice(0, a.name === 'class' ? 80 : 40));
                });
                if (node.checked === true) line += ' [checked]';
            }
            if (line) { line = new Array(depth + 1).join(' ') + line; out.push(line); size += line.length; }
            if (node.nodeType === 1 && node.tagName.toLowerCase() !== 'svg') {
                Array.prototype.slice.call(node.childNodes).forEach(function(child) { walk(child, depth + 1); });
            }
        }
        walk(card, 0);
        if (size > 7000) out.push('(잘림)');
        return out.join('\n');
    }
"""

/**
 * Claude Code 웹의 질문 카드 해석. 읽기와 답 전송이 함께 씀. 2026-12-01 실기기 카드 구조 기준.
 * 선택지는 button[data-question-answer], 선택 상태는 aria-pressed, 단일 선택은 radio-mark 표시.
 * 복수 선택 카드의 표시는 아직 보지 못해, radio-mark 가 없으면 복수 선택으로 봄.
 */
internal const val QUESTION_CARD_JS = """
    function questionCard() {
        var answers = queryAllDeep('button[data-question-answer]');
        if (!answers.length) return null;
        var el = answers[answers.length - 1].closest('[data-approval-card-root]');
        if (!el) return null;
        function isOther(b) { return /^(기타|other)$/i.test(b.getAttribute('aria-label') || ''); }
        function textOf(node) { return node ? (node.textContent || '').trim() : ''; }
        var buttons = Array.prototype.slice.call(el.querySelectorAll('button[data-question-answer]'));
        var options = buttons.filter(function(b) { return !isOther(b); }).map(function(b) {
            var body = Array.prototype.slice.call(b.children).filter(function(c) { return c.tagName === 'DIV'; })[0];
            var label = body && body.children.length ? textOf(body.children[0]) : textOf(body || b);
            var description = body && body.children.length > 1 ? textOf(body.children[1]) : '';
            return { label: label, description: description === label ? '' : description, selected: b.getAttribute('aria-pressed') === 'true', el: b };
        });
        var question = (el.getAttribute('aria-label') || '').trim();
        if (!question || !options.length) return null;
        // 제출·다음·건너뛰기. 질문 사이를 오가는 화살표는 aria-label 만 있어 글자로 걸러짐
        function action(pattern) {
            return Array.prototype.slice.call(el.querySelectorAll('button')).filter(function(b) {
                return !b.getAttribute('aria-label') && pattern.test(textOf(b));
            })[0] || null;
        }
        return {
            el: el,
            question: question,
            options: options,
            multiSelect: !el.querySelector('.epitaxy-radio-mark'),
            other: buttons.filter(isOther)[0] || null,
            submit: action(/^(제출|다음|submit|next)/i)
        };
    }
"""

/**
 * 질문 카드에 답하는 순서. 단계마다 카드를 다시 읽고, 누르기 전에 선택 상태를 확인해
 * 원하는 상태로 맞춤 (이미 선택된 것을 눌러 해제하지 않음).
 * 사용자가 본 질문이 아니면 누르지 않고, 카드가 사라지거나 다른 질문이 되어야 성공(ok).
 */
internal const val ANSWER_FLOW_JS = """
    function runAnswer(question, idxs, text) {
        var steps = [];
        function finish(status) { report({ status: status, steps: steps }); }
        function current() {
            var card = questionCard();
            return card && card.question === question ? card : null;
        }
        var first = current();
        if (!first) return finish(questionCard() ? 'mismatch' : 'nocard');
        if (!idxs.length && !text) return finish('noop');
        if (idxs.some(function(i) { return i < 0 || i >= first.options.length; })) return finish('nooption');
        var multi = first.multiSelect;
        if (!multi && idxs.length + (text ? 1 : 0) > 1) return finish('single');
        var pressed = function(b) { return !!b && b.getAttribute('aria-pressed') === 'true'; };
        var clicks = 0;

        // 한 번에 하나씩 눌러 원하는 선택 상태로 맞춤
        function nextToggle(card) {
            for (var i = 0; i < card.options.length; i++) {
                var want = idxs.indexOf(i) >= 0;
                var option = card.options[i];
                // 단일 선택은 다른 것을 고르면 자동으로 해제되므로 해제하러 누르지 않음
                if (want !== option.selected && (want || multi)) return { name: '선택 ' + i, el: option.el };
            }
            if (text && !pressed(card.other)) return card.other ? { name: '기타', el: card.other } : null;
            if (!text && multi && pressed(card.other)) return { name: '기타 해제', el: card.other };
            return null;
        }
        function select() {
            var card = current();
            if (!card) {
                // 단일 선택은 누르자마자 다음으로 넘어갈 수 있음
                return finish(!multi && clicks > 0 && !text ? 'ok' : 'changed');
            }
            var step = nextToggle(card);
            if (!step) return text ? write(0) : submit(0);
            if (++clicks > card.options.length + 2) return finish('select-failed');
            steps.push(step.name);
            fullClick(step.el);
            setTimeout(select, 400);
        }
        function findInput(card) {
            return card.el.querySelector('textarea, input[type="text"], input:not([type]), [contenteditable="true"]');
        }
        function write(tries) {
            var card = current();
            if (!card) return finish('changed');
            if (!card.other) return finish('noinput');
            var input = findInput(card);
            if (!input) {
                if (tries >= 6) return finish('noinput');
                return setTimeout(function() { write(tries + 1); }, 400);
            }
            steps.push('입력');
            input.focus();
            if (input.isContentEditable) {
                document.execCommand('selectAll');
                document.execCommand('insertText', false, text);
            } else {
                var proto = input.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
                Object.getOwnPropertyDescriptor(proto, 'value').set.call(input, text);
                input.dispatchEvent(new Event('input', { bubbles: true }));
            }
            setTimeout(function() { submit(0); }, 400);
        }
        function submit(tries) {
            var card = current();
            if (!card) return finish('ok');
            var button = card.submit;
            if (button && !button.disabled && button.getAttribute('aria-disabled') !== 'true') {
                steps.push('제출');
                fullClick(button);
                return verify(0);
            }
            if (tries < 5) return setTimeout(function() { submit(tries + 1); }, 300);
            finish('nosubmit');
        }
        function verify(tries) {
            if (!current()) return finish('ok');
            if (tries >= 10) return finish('stuck');
            setTimeout(function() { verify(tries + 1); }, 300);
        }
        select();
    }
"""

/** claude.ai 의 모델 변경 확인창 처리. 고른 모델 이름이 적힌 확인창에서만 '모델 변경'을 누름 */
internal const val MODEL_CONFIRM_JS = """
    function modelConfirmDialog() {
        var ds = queryAllDeep('[role="alertdialog"]');
        for (var i = 0; i < ds.length; i++) {
            if (/모델을 변경|(change|switch) (the )?model/i.test(ds[i].innerText || '')) return ds[i];
        }
        return null;
    }
    function dialogButton(dialog, pattern) {
        var bs = dialog.querySelectorAll('button');
        for (var i = 0; i < bs.length; i++) {
            if (!bs[i].disabled && pattern.test((bs[i].innerText || '').trim())) return bs[i];
        }
        return null;
    }
    function confirmModelChange(target) {
        var dialog = modelConfirmDialog();
        if (!dialog) return false;
        var body = (dialog.innerText || '').toLowerCase();
        var words = String(target).toLowerCase().split(/[^a-z]+/).filter(function(w) { return w.length > 2 && w !== 'claude'; });
        if (!words.length || !words.every(function(w) { return body.indexOf(w) !== -1; })) return false;
        var ok = dialogButton(dialog, /^(모델 변경|change model|switch model)$/i);
        if (!ok) return false;
        ok.click();
        return true;
    }
    function dismissModelConfirm() {
        var dialog = modelConfirmDialog();
        var cancel = dialog && dialogButton(dialog, /^(취소|cancel)$/i);
        if (cancel) cancel.click();
    }
"""

internal const val WAIT_JS = """
    // stepMs 간격으로 확인. find(지난 ms) 가 값을 주면 바로 done(값), limitMs 가 지나면 done(null)
    function waitFor(find, limitMs, stepMs, done) {
        var waited = 0;
        (function check() {
            var value = null;
            try { value = find(waited); } catch (e) {}
            if (value) { done(value); return; }
            if (waited >= limitMs) { done(null); return; }
            waited += stepMs;
            setTimeout(check, stepMs);
        })();
    }
    // read 가 같은 sig 를 연속 두 번 줄 때만 값을 돌려줌 (그리는 중인 메뉴를 읽지 않게)
    function whenStable(read) {
        var last = null;
        return function(waited) {
            var value = read(waited);
            var same = !!value && value.sig === last;
            last = value ? value.sig : null;
            return same ? value : null;
        };
    }
"""

internal const val PICKER_FIND_JS = """
    function pickerLabel(b) { return ((b.innerText || '') + ' ' + (b.getAttribute('aria-label') || '')).trim(); }
    var VNUM = /(opus|sonnet|haiku|fable|gemini|gpt|neon|hydrogen)[^a-z0-9]{0,3}\d/i;
    // strictOnly: 모델 이름·모델 선택이 분명한 버튼만 (화면이 덜 그려진 때 다른 버튼을 고르지 않게)
    function findPicker(strictOnly) {
        var inputs = queryAllDeep('[contenteditable="true"], textarea, [role="textbox"]');
        for (var i = 0; i < inputs.length; i++) {
            var p = inputs[i];
            for (var up = 0; up < 7 && p; up++) {
                p = p.parentElement;
                if (!p) break;
                var bs = p.querySelectorAll('button, [role="button"], [aria-haspopup]');
                for (var j = 0; j < bs.length; j++) { if (VNUM.test(pickerLabel(bs[j]))) return bs[j]; }
            }
        }
        var all = queryAllDeep('button, [role="button"], [aria-haspopup]');
        var last = null;
        for (var k = 0; k < all.length; k++) { if (VNUM.test(pickerLabel(all[k]))) last = all[k]; }
        if (last) return last;
        for (var n = 0; n < all.length; n++) {
            if (/모드 선택|모델 선택|mode picker|model selector|select (a )?model/i.test(pickerLabel(all[n]))) return all[n];
        }
        if (strictOnly) return null;
        for (var m = 0; m < all.length; m++) {
            if (/gemini|claude|gpt|sonnet|opus|haiku|neon|hydrogen|model|모델|모드 선택/i.test(pickerLabel(all[m]))) return all[m];
        }
        return null;
    }
"""

internal const val DEEP_QUERY_JS = """
    function queryAllDeep(selector) {
        var results = [];
        function walk(root) {
            if (!root || !root.querySelectorAll) return;
            try {
                var found = root.querySelectorAll(selector);
                for (var i = 0; i < found.length; i++) results.push(found[i]);
            } catch(e) {}
            try {
                var all = root.querySelectorAll('*');
                for (var j = 0; j < all.length; j++) {
                    if (all[j].shadowRoot) walk(all[j].shadowRoot);
                    if (all[j].__mbtaShadowRoot && all[j].__mbtaShadowRoot !== all[j].shadowRoot) walk(all[j].__mbtaShadowRoot);
                    if (all[j].tagName === 'IFRAME') {
                        try {
                            if (all[j].contentDocument) walk(all[j].contentDocument);
                        } catch(e) {}
                    }
                }
            } catch(e) {}
        }
        walk(document);
        return results;
    }
"""
