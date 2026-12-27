import { build } from 'esbuild';
import { readFile, mkdir, writeFile } from 'node:fs/promises';
const base = new URL('.', import.meta.url);
const script = await build({ entryPoints: [new URL('renderer.js', base).pathname], bundle: true, write: false,
  minify: true, format: 'iife', target: 'chrome110', legalComments: 'inline' });
const css = await build({ entryPoints: [new URL('renderer.css', base).pathname], bundle: true, write: false,
  minify: true, loader: { '.woff': 'dataurl', '.woff2': 'dataurl', '.ttf': 'dataurl' } });
const safeCss = css.outputFiles[0].text.replace(/<\/style/gi, '<\\/style');
const safeScript = script.outputFiles[0].text.replace(/<\/script/gi, '<\\/script');
const html = `<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src data: blob:; font-src data:; connect-src 'none'"><style>${safeCss}</style></head><body><main id="content"></main><script>${safeScript}</script></body></html>`;
const output = new URL('../../shared/text-renderer/', base);
await mkdir(output, { recursive: true });
await writeFile(new URL('renderer.html', output), html);
const names = ['markdown-it', 'markdown-it-footnote', 'markdown-it-texmath', 'katex', 'mermaid', 'dompurify', 'html2canvas', 'highlight.js'];
let notices = 'Mojian offline text renderer third-party notices\n\n';
for (const name of names) {
  const pkg = JSON.parse(await readFile(new URL(`node_modules/${name}/package.json`, base), 'utf8'));
  let license = '';
  for (const filename of ['LICENSE', 'LICENSE.md', 'LICENSE.txt', 'license', 'license.md']) {
    try { license = await readFile(new URL(`node_modules/${name}/${filename}`, base), 'utf8'); break; } catch {}
  }
  if (!license) throw new Error(`Missing license: ${name}`);
  notices += `=== ${name} ${pkg.version} (${pkg.license}) ===\n${license}\n\n`;
}
await writeFile(new URL('third-party-notices.txt', output), notices);
console.log(`Built offline renderer (${html.length} characters)`);
