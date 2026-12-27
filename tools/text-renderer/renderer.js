import MarkdownIt from 'markdown-it';
import footnote from 'markdown-it-footnote';
import texmath from 'markdown-it-texmath';
import katex from 'katex';
import 'katex/contrib/mhchem';
import mermaid from 'mermaid';
import DOMPurify from 'dompurify';
import hljs from 'highlight.js';
import html2canvas from 'html2canvas';

const md = new MarkdownIt({ html: false, breaks: true, linkify: false, highlight(code, lang) {
  return lang && hljs.getLanguage(lang) ? hljs.highlight(code, { language: lang }).value : '';
}}).use(footnote).use(texmath, { engine: katex, delimiters: ['dollars', 'brackets'],
  katexOptions: { throwOnError: false, trust: false, strict: 'ignore', maxExpand: 1000 } });
md.renderer.rules.image = (tokens, index) => `<span>[图片：${md.utils.escapeHtml(tokens[index].content)}]</span>`;
const defaultFence = md.renderer.rules.fence.bind(md.renderer.rules);
const diagrams = [];
md.renderer.rules.fence = (tokens, index, ...args) => tokens[index].info.trim() === 'mermaid'
  ? (diagrams.push(tokens[index].content), '<div class="diagram"></div>')
  : defaultFence(tokens, index, ...args);

function reply(id, result) {
  const value = JSON.stringify({ id, ...result });
  if (window.MojianRender) window.MojianRender.complete(value);
  else if (window.chrome?.webview) window.chrome.webview.postMessage(value);
  return { id, ...result };
}
let renderQueue = Promise.resolve();
window.renderMojian = function(request) {
  const task = renderQueue.then(() => renderMojianCore(request), () => renderMojianCore(request));
  renderQueue = task.catch(() => {});
  return task;
};
async function renderMojianCore(request) {
  const { id, source, width, fontSize = 16, dark = false, color = dark ? '#efefef' : '#202020' } = request;
  const host = document.getElementById('content');
  try {
    if (typeof source !== 'string' || source.length > 100000) throw new Error('文本过长，请拆分文本框');
    const safeWidth = Math.max(80, Math.min(2048, Number.isFinite(Number(width)) && Number(width) > 0 ? Number(width) : 440));
    const safeFontSize = Math.max(8, Math.min(128, Number.isFinite(Number(fontSize)) && Number(fontSize) > 0 ? Number(fontSize) : 16));
    const safeColor = typeof color === 'string' && /^(#[0-9a-fA-F]{3,8}|rgba?\([0-9.,\s%]+\))$/.test(color.trim())
      ? color.trim() : (dark ? '#efefef' : '#202020');
    document.body.className = dark ? 'dark' : '';
    document.body.style.color = safeColor;
    document.body.style.fontSize = `${safeFontSize}px`;
    host.style.width = `${safeWidth}px`;
    diagrams.length = 0;
    host.innerHTML = DOMPurify.sanitize(md.render(source));
    // Obsidian/Shale callouts retain ordinary blockquote semantics and inline formatting.
    host.querySelectorAll('blockquote').forEach(block => {
      const title = block.querySelector('p');
      if (title && /^\[![\w-]+\]/.test(title.textContent)) {
        block.classList.add('callout');
        const firstText = title.firstChild;
        if (firstText && firstText.nodeType === Node.TEXT_NODE) {
          firstText.nodeValue = firstText.nodeValue.replace(/^\[!([\w-]+)\][+-]?\s*/, '$1 · ');
        }
      }
    });
    mermaid.initialize({ startOnLoad: false, securityLevel: 'strict', theme: dark ? 'dark' : 'default',
      htmlLabels: false, flowchart: { htmlLabels: false }, maxTextSize: 50000, suppressErrorRendering: true });
    let sequence = 0;
    for (const node of host.querySelectorAll('.diagram')) {
      try {
        const { svg } = await mermaid.render(`diagram-${String(id).replace(/[^a-z0-9]/gi,'')}-${sequence++}`, diagrams[sequence - 1]);
        node.innerHTML = DOMPurify.sanitize(svg, { USE_PROFILES: { svg: true, svgFilters: true } });
      } catch (error) { node.className = 'error'; node.textContent = `图表：${error.message}`; }
    }
    await document.fonts.ready;
    const height = Math.ceil(host.getBoundingClientRect().height);
    if (height > 8192) throw new Error('渲染内容过高，请拆分文本框');
    const scale = Math.min(2, Math.sqrt(16000000 / (safeWidth * Math.max(1, height))));
    const canvas = await html2canvas(host, { backgroundColor: null, scale, logging: false, allowTaint: false,
      useCORS: false, windowWidth: Math.ceil(safeWidth), windowHeight: Math.max(1, height) });
    return reply(id, { png: canvas.toDataURL('image/png').split(',')[1], width: Math.ceil(host.offsetWidth), height });
  } catch (error) { return reply(id, { error: error.message }); }
}
window.mojianReady = true;
