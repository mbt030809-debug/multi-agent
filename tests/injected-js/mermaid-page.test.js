// 앱이 mermaid 블록을 그리는 웹 페이지(MermaidBlock.kt 의 mermaidPage)가 소스를 안전하게 담는지
const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const SOURCE = fs.readFileSync(path.join(__dirname, '../../app/src/main/java/com/mbta/app/ui/MermaidBlock.kt'), 'utf8');
const template = /return """\n([\s\S]*?)\n    """\.trimIndent\(\)/.exec(SOURCE)[1];

// Kotlin 문자열 템플릿을 채움 (소스는 JSON 으로 감싸 </script> 가 페이지를 끝내지 못하게 함)
function page(source, dark) {
  const quoted = JSON.stringify(source).replace(/<\//g, '<\\/');
  const src = /MERMAID_SRC = "([^"]+)"/.exec(SOURCE)[1];
  return template.replace('$MERMAID_SRC', src).replace("'$theme'", `'${dark ? 'dark' : 'default'}'`).replace('$quoted', quoted);
}

function run(source) {
  const html = page(source, true);
  const script = /<script>\n([\s\S]*?)<\/script>/.exec(html)[1];
  const calls = [];
  const context = {
    mermaid: { initialize: o => calls.push(['init', o]), render: (id, src) => { calls.push(['render', src]); return Promise.resolve({ svg: '<svg/>' }); } },
    document: { getElementById: () => ({ set innerHTML(v) { calls.push(['html', v]); } }), documentElement: { scrollHeight: 100 } },
    Mermaid: { size: n => calls.push(['size', n]), fail: m => calls.push(['fail', m]) },
    Math, String,
  };
  vm.createContext(context);
  vm.runInContext(script, context);
  return { html, calls, done: new Promise(r => setTimeout(r, 10)) };
}

test('mermaid 소스는 그대로 render 에 전달되고, 보안 수준과 테마가 정해짐', async () => {
  const src = 'flowchart LR\n  A["a</script><b>"] --> B';
  const r = run(src);
  await r.done;
  assert.strictEqual(JSON.stringify(r.calls.find(c => c[0] === 'init')[1]), JSON.stringify({ startOnLoad: false, theme: 'dark', securityLevel: 'strict' }));
  assert.strictEqual(r.calls.find(c => c[0] === 'render')[1], src);
  assert.ok(r.calls.some(c => c[0] === 'size' && c[1] === 104));
  assert.ok(!r.html.includes('A["a</script>'), '소스의 </script> 가 페이지 코드를 끝내면 안 됨');
});
