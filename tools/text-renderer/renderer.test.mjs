import { test } from 'node:test';
import assert from 'node:assert/strict';
import { chromium } from '@playwright/test';
import { mkdir, writeFile } from 'node:fs/promises';

test('offline Markdown, chemistry, math and Mermaid render; source cannot execute or network', async () => {
  const browser = await chromium.launch({ executablePath: process.env.CHROME_PATH || '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome', headless: true });
  try {
    const page = await browser.newPage();
    const external = [];
    page.on('request', request => { if (/^https?:/.test(request.url())) external.push(request.url()); });
    await page.goto(new URL('../../shared/text-renderer/renderer.html', import.meta.url).href);
    const source = '# 标题\n\n**加粗** 与 $E=mc^2$\n\n$$\\ce{H2O <=> H+ + OH-}$$\n\n| A | B |\n|---|---|\n| 1 | 2 |\n\n```js\nconst a = 1;\n```\n\n```mermaid\nflowchart TD\n A[原料] --> B[产物]\n```\n\n> [!note] 提示\n> 内容\n\n<script>window.pwned=1</script>\n![x](https://example.invalid/leak)';
    for (const dark of [false, true]) {
      const output = await page.evaluate(async ({ source, dark }) => {
        const result = await window.renderMojian({ id: dark ? 'dark' : 'light', source, width: 440, dark });
        return { result, math: document.querySelectorAll('.katex').length, diagrams: document.querySelectorAll('.diagram svg').length,
          labels: [...document.querySelectorAll('.diagram svg text')].map(x => x.textContent), table: !!document.querySelector('table'), code: !!document.querySelector('.hljs-keyword'), callout: !!document.querySelector('.callout'),
          errors: [...document.querySelectorAll('.error,.katex-error')].map(x => x.textContent), pwned: window.pwned };
      }, { source, dark });
      assert.equal(output.result.error, undefined);
      assert.equal(output.math, 2);
      assert.equal(output.diagrams, 1);
      assert.ok(output.labels.some(x => x.includes("原料")) && output.labels.some(x => x.includes("产物")));
      assert.ok(output.table && output.code && output.callout);
      assert.deepEqual(output.errors, []);
      assert.equal(output.pwned, undefined);
      assert.ok(output.result.png.length > 10000 && output.result.height > 250);
      const out = new URL('../../docs/previews/editor-0.9.1/', import.meta.url);
      await mkdir(out, { recursive: true });
      await writeFile(new URL(`markdown-${dark ? 'dark' : 'light'}.png`, out), Buffer.from(output.result.png, 'base64'));
    }
    assert.deepEqual(external, []);
    const error = await page.evaluate(() => window.renderMojian({ id: 'limit', source: '# ' + 'a'.repeat(100001), width: 300 }));
    assert.match(error.error, /文本过长/);
  } finally { await browser.close(); }
});
