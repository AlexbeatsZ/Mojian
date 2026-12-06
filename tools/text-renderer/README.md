# Mojian offline text renderer

`npm ci && npm run build` rebuilds `shared/text-renderer/renderer.html` and license notices.
`npm test` runs the real browser light/dark math, chemistry, Markdown, diagram-label and input-isolation checks.
Set `CHROME_PATH` when Google Chrome is installed elsewhere. `renderer.test.mjs` writes disposable-fixture
preview PNGs to `docs/previews/editor-0.9.1/`.

The generated HTML is a checked-in application asset, embedded identically by Android and Windows.
It has no remote scripts, fonts, image requests or application/vault bridge. Native hosts provide source,
width, font size and document color mode, then receive a transparent PNG and its document dimensions.
Editing always uses the original native source. See `docs/design/insert-and-export.md` before changing the
renderer, lifecycle, source preservation or output integration.
