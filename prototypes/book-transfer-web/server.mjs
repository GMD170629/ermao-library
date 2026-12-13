import { createServer } from 'node:http';
import { createRequire } from 'node:module';
import { readFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';

const web = createRequire(new URL('../../apps/web/package.json', import.meta.url));
const { build } = createRequire(web.resolve('tsx'))('esbuild');
web('tsx/cjs');
const { importFormatGroups } = web('./features/imports/model/import-formats.ts');
const { budgets } = web('../../packages/reader-contracts/reader-safety-policy.json');
const files = {
  '/': ['index.html', 'text/html; charset=utf-8'],
  '/style.css': ['style.css', 'text/css'],
  '/tokens.css': ['../../apps/web/generated/visual-tokens.css', 'text/css'],
  '/brand.png': ['../../apps/web/public/icons/icon-192.png', 'image/png'],
  '/folder.svg': ['folder.svg', 'image/svg+xml'],
};
async function bundle() {
  const result = await build({
    absWorkingDir: fileURLToPath(new URL('.', import.meta.url)),
    entryPoints: ['main.jsx'],
    nodePaths: [fileURLToPath(new URL('../../apps/web/node_modules', import.meta.url))],
    define: {
      'process.env.NODE_ENV': '"production"',
      FORMATS: JSON.stringify(importFormatGroups),
      MAX_BYTES: String(budgets.originalMaxBytes),
    },
    bundle: true,
    write: false,
    jsx: 'automatic',
    minify: true,
  });
  return result.outputFiles[0].contents;
}
const port = Number(process.env.PORT || 4174);
createServer(async (req, res) => {
  try {
    const path = new URL(req.url, 'http://localhost').pathname;
    const asset = files[path];
    if (!asset && path != '/main.js') return res.writeHead(404).end();
    const data = asset ? await readFile(new URL(asset[0], import.meta.url)) : await bundle();
    res.writeHead(200, { 'Content-Type': asset ? asset[1] : 'text/javascript', 'Cache-Control': 'no-store' });
    res.end(data);
  } catch (e) {
    console.error(e);
    res.writeHead(500).end(String(e));
  }
}).listen(port, '127.0.0.1', () => console.log('http://127.0.0.1:' + port + '/'));
