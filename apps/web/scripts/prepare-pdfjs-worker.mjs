import { copyFile, cp, mkdir, readFile, rm } from 'node:fs/promises';
import { dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const expectedVersion = '6.1.200';
const packageFile = new URL('../node_modules/pdfjs-dist/package.json', import.meta.url);
const source = new URL('../node_modules/pdfjs-dist/legacy/build/pdf.worker.mjs', import.meta.url);
const destination = new URL('../public/vendor/pdfjs/pdf.worker.legacy.mjs', import.meta.url);
const resources = [
  ['../node_modules/pdfjs-dist/wasm/', '../public/vendor/pdfjs/wasm/'],
  ['../node_modules/pdfjs-dist/cmaps/', '../public/vendor/pdfjs/cmaps/'],
  ['../node_modules/pdfjs-dist/standard_fonts/', '../public/vendor/pdfjs/standard_fonts/']
];
const packageJson = JSON.parse(await readFile(packageFile, 'utf8'));

if (packageJson.version !== expectedVersion) {
  throw new Error(`pdfjs-dist worker version mismatch: expected ${expectedVersion}, found ${packageJson.version}`);
}

await mkdir(dirname(fileURLToPath(destination)), { recursive: true });
await Promise.all([
  copyFile(source, destination),
  ...resources.map(([from, to]) => cp(
    new URL(from, import.meta.url),
    new URL(to, import.meta.url),
    { recursive: true, force: true }
  ))
]);

// Remove the retired generated worker; it must not remain an alternate runtime.
await rm(new URL('../public/vendor/pdfjs/pdf.worker.legacy.min.mjs', import.meta.url), { force: true });
