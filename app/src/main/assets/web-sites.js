// AI 웹마다 다른 규칙(대화 읽기, 작업 중 판정, 중지 버튼)은 이 파일에만 둔다.
// 보낼 때·다시 읽을 때·작업 표시·중지·새로고침 보류가 모두 같은 규칙을 쓴다.
// 확인 간격, 완료 판정, 앱 대화에 합치기처럼 웹과 상관없는 공통 규칙은 여기에 두지 않는다.
// 필요: DEEP_QUERY_JS(queryAllDeep), 대화를 읽을 때는 ROW_TEXT_JS(rowText·replyText·plainReplyText·needsRowText)
function mbtaSite(kind) {
    var host = location.hostname || '';
    var path = location.pathname || '';

    function all(selector) { return Array.prototype.slice.call(queryAllDeep(selector)); }
    function inside(el, selector) { return !!(el.closest && el.closest(selector)); }
    function shownText(el) { return (el.innerText || '').trim(); }
    function buttonNamed(pattern) {
        return all('button[aria-label]').filter(function(b) { return pattern.test((b.getAttribute('aria-label') || '').trim()); })[0] || null;
    }
    // 화면의 줄 {user, el} 을 글로 바꾸고, 도구 실행 등으로 나뉜 한 답은 하나로 합침 (모든 웹 공통)
    function toMessages(turns, textOf) {
        var out = [];
        var last = '';
        turns.forEach(function(turn) {
            var text = textOf(turn);
            if (!text || text === last) return;
            last = text;
            var role = turn.user ? 'user' : 'assistant';
            var prev = out.length ? out[out.length - 1] : null;
            if (prev && prev.role === 'assistant' && role === 'assistant') prev.content += '\n\n' + text;
            else out.push({ role: role, content: text });
        });
        return out;
    }
    function site(rules) {
        rules.messages = function() { return toMessages(rules.turns(), rules.textOf); };
        if (!rules.working) rules.working = function() { return !!rules.stopButton(); };
        // 보내는 중에 읽을 답 칸. null 이면 전송 스크립트의 선택자를 씀
        if (!rules.replyNodes) rules.replyNodes = function() { return null; };
        if (!rules.replyText) rules.replyText = function(node) { return plainReplyText(node); };
        return rules;
    }

    // 새 구조가 화면에 있으면 current, 없으면 old 를 부를 때마다 고름.
    // 빈 새 대화에서 만든 규칙이 예전 화면에 고정되지 않게 함
    function either(shape, current, old) {
        var rules = {};
        ['messages', 'turns', 'textOf', 'stopButton', 'working', 'replyNodes', 'replyText'].forEach(function(name) {
            rules[name] = function() {
                var picked = all(shape).length ? current : old;
                return picked[name].apply(picked, arguments);
            };
        });
        return rules;
    }

    // Claude Code 웹 (2026-12-02 실기기 구조)
    function claudeCode() {
        function userPart(el) {
            if (el.getAttribute && el.getAttribute('data-testid') === 'user-message') return el;
            return el.querySelector ? el.querySelector('[data-testid="user-message"]') : null;
        }
        var rules = {
            turns: function() {
                var rows = all('[data-testid="transcript-row"]');
                if (!rows.length) rows = all('[data-testid="user-message"], [data-testid="assistant-message"]');
                return rows.map(function(el) { return { el: el, user: !!userPart(el) }; });
            },
            textOf: function(turn) { return turn.user ? shownText(userPart(turn.el)) : rowText(turn.el); },
            stopButton: function() { return buttonNamed(/^(중지|stop|interrupt)$/i); },
            working: function() {
                var line = document.querySelector('[data-testid="code-working-line"]');
                if (line && line.getAttribute && line.getAttribute('data-turn-working')) return line.getAttribute('data-turn-working') === 'true';
                return !!rules.stopButton();
            }
        };
        return site(rules);
    }

    // Gemini (2026-12-02 실기기 구조): 내 글에는 낭독용 제목("You said …")이 같이 있고,
    // 답 칸에는 생각 과정(spark-thinking-steps)이 답 본문(message-content)과 따로 있음
    function gemini() {
        function answerBodies(root) {
            return Array.prototype.slice.call(root).filter(function(b) { return !inside(b, 'spark-thinking-steps'); });
        }
        return site({
            turns: function() {
                return all('user-query, model-response').map(function(el) {
                    return { el: el, user: (el.tagName || '').toLowerCase() === 'user-query' };
                });
            },
            textOf: function(turn) {
                if (turn.user) {
                    var lines = Array.prototype.slice.call(turn.el.querySelectorAll('.query-text-line'));
                    if (lines.length) return lines.map(function(l) { return (l.innerText || '').replace(/\n+$/, ''); }).join('\n').trim();
                    return shownText(turn.el).replace(/^(?:말씀하신\s*내용|You\s*said)\s*[:：]?\s*\n+/i, '').trim();
                }
                // 본문이 아직 없으면(생각 중) 답 칸의 다른 글을 답으로 읽지 않음
                var bodies = answerBodies(turn.el.querySelectorAll('message-content'));
                return bodies.length ? plainReplyText(bodies[bodies.length - 1]) : '';
            },
            replyNodes: function() { return answerBodies(all('message-content')); },
            stopButton: function() { return buttonNamed(/^(대답 생성 중지|stop response|stop generating)$/i); }
        });
    }

    // ChatGPT (2026-12-02 실기기 구조): 내 글 [data-user-message-bubble], 답 [data-response-body],
    // 작업 중이면 턴의 data-talvt-turn-state="in_progress". 이 표시가 없는 예전 화면은 예전 규칙
    function chatgpt() {
        var old = unverified('[data-message-author-role="user"], [data-message-author-role="assistant"]');
        var shape = '[data-user-message-bubble="true"], [data-response-body]';
        var rules = {
            turns: function() {
                return all(shape).map(function(el) { return { el: el, user: !!(el.getAttribute && el.getAttribute('data-user-message-bubble')) }; });
            },
            textOf: function(turn) {
                if (!turn.user) return plainReplyText(turn.el);
                var passage = turn.el.querySelector('[data-thread-reading-passage]');
                return shownText(passage || turn.el);
            },
            replyNodes: function() { return all('[data-response-body]'); },
            stopButton: function() { return buttonNamed(/^(중지|stop|stop streaming)$/i); },
            working: function() { return !!document.querySelector('[data-talvt-turn-state="in_progress"]') || !!rules.stopButton(); }
        };
        return either(shape, site(rules), old);
    }

    // Claude 채팅 (2026-12-02 실기기 구조): 내 글 [data-testid="user-message"], 답 [data-testid="assistant-message"],
    // 생성 중이면 data-is-streaming="true", 중지 버튼은 '응답 중지'
    function claudeChat() {
        var old = unverified('[data-testid="user-message"], .font-user-message, .font-claude-response, .font-claude-message');
        var shape = '[data-testid="user-message"], [data-testid="assistant-message"]';
        var rules = {
            turns: function() {
                return all(shape).map(function(el) { return { el: el, user: el.getAttribute('data-testid') === 'user-message' }; });
            },
            textOf: function(turn) { return turn.user ? shownText(turn.el) : replyText(turn.el); },
            replyNodes: function() { return all('[data-testid="assistant-message"]'); },
            replyText: function(node) { return replyText(node); },
            stopButton: function() { return buttonNamed(/^(응답 중지|stop response)$/i); },
            working: function() { return !!document.querySelector('[data-is-streaming="true"]') || !!rules.stopButton(); }
        };
        return either(shape, site(rules), old);
    }

    // 아래는 실제 화면 구조를 아직 확인하지 못한 웹: 확인 전까지 예전 규칙 그대로
    function unverified(selector) {
        function attr(el, name) { return (el.getAttribute && el.getAttribute(name)) || ''; }
        var rules = {
            turns: function() {
                return all(selector).map(function(el) {
                    var cls = (el.className || '').toString().toLowerCase();
                    var tag = (el.tagName || '').toLowerCase();
                    var user = attr(el, 'data-message-author-role') === 'user' || tag === 'user-query' || attr(el, 'data-testid') === 'user-message' ||
                        cls.indexOf('user-message') !== -1 || cls.indexOf('user-query') !== -1;
                    return { el: el, user: user };
                });
            },
            textOf: function(turn) {
                var el = turn.el;
                var text = shownText(el).replace(/^Claude\s*(응답|said|responded)\s*[:：]\s*/i, '');
                if (turn.user) return text;
                var cls = (el.className || '').toString().toLowerCase();
                if (cls.indexOf('font-claude-response') !== -1 || cls.indexOf('font-claude-message') !== -1) return replyText(el) || text;
                if (attr(el, 'data-message-author-role') === 'assistant') {
                    var bodies = el.querySelectorAll('.markdown');
                    var body = bodies.length ? bodies[bodies.length - 1] : null;
                    if (body && needsRowText(body)) return rowText(body) || text;
                }
                // 이미지·미디어가 있으면 innerText 로는 사라짐
                return el.querySelector && el.querySelector('img, video, audio, canvas, iframe') ? (rowText(el) || text) : text;
            },
            stopButton: function() {
                return document.querySelector('button[aria-label*="Stop"], button[aria-label*="중지"], button[data-testid="stop-button"]');
            },
            working: function() { return !!rules.stopButton() || !!document.querySelector('[data-is-streaming="true"]'); }
        };
        return site(rules);
    }

    if (host.indexOf('claude.ai') >= 0 && (kind === 'REMOTE_WEB' || path.indexOf('/code') === 0)) return claudeCode();
    if (kind === 'GEMINI_WEB' || host === 'gemini.google.com') return gemini();
    if (kind === 'CHATGPT_WEB' || host === 'chatgpt.com') return chatgpt();
    if (kind === 'CLAUDE_WEB' || host === 'claude.ai') return claudeChat();
    if (kind === 'REMOTE_WEB') return unverified('[data-testid="user-message"], .font-user-message, .font-claude-response, .font-claude-message, [data-message-author-role], article');
    return unverified('[data-message-author-role], user-query, model-response, article');
}
