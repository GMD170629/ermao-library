import { copyFile, mkdir } from 'node:fs/promises';
import './prepare-pdfjs-worker.mjs';

const root = new URL('../public/vendor/reader-ocr/v7/', import.meta.url);
const packages = new URL('../node_modules/', import.meta.url);
await mkdir(root, { recursive: true });

async function publish(from, name) {
  await copyFile(new URL(from, packages), new URL(name, root));
}

await publish('tesseract.js/LICENSE.md', 'TESSERACT-JS-LICENSE.txt');
await publish('tesseract.js-core/LICENSE', 'TESSERACT-CORE-LICENSE.txt');
await publish('tesseract.js/dist/worker.min.js', 'worker.min.js');
for (const suffix of ['', '-simd', '-relaxedsimd']) {
  const file = `tesseract-core${suffix}-lstm.wasm.js`;
  await publish('tesseract.js-core/' + file, file);
}
for (const language of ['eng', 'chi_sim', 'chi_tra', 'jpn', 'jpn_vert', 'kor']) {
  const file = language + '.traineddata.gz';
  await publish(`@tesseract.js-data/${language}/4.0.0_best_int/${file}`, file);
}
