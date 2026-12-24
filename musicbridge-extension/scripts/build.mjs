import { cpSync, existsSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { buildSync } from 'esbuild';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const targetArg = process.argv[2] ?? 'all';
const targets = targetArg === 'all' ? ['chrome', 'firefox'] : [targetArg];
const outRoot = join(root, 'dist');

for (const target of targets) {
  if (target !== 'chrome' && target !== 'firefox') {
    throw new Error(`不支持的构建目标：${target}`);
  }
  const outDir = join(outRoot, target);
  rmSync(outDir, { recursive: true, force: true });
  mkdirSync(outDir, { recursive: true });
  for (const entry of ['background', 'popup']) {
    buildSync({
      entryPoints: [join(root, 'src', `${entry}.ts`)],
      bundle: true,
      format: 'iife',
      target: 'es2020',
      outfile: join(outDir, `${entry}.js`),
      logLevel: 'silent'
    });
  }
  cpSync(join(root, 'src', 'popup.html'), join(outDir, 'popup.html'));
  cpSync(join(root, 'src', 'popup.css'), join(outDir, 'popup.css'));
  const manifest = JSON.parse(readFileSync(join(root, `manifest.${target}.json`), 'utf-8'));
  writeFileSync(join(outDir, 'manifest.json'), `${JSON.stringify(manifest, null, 2)}\n`);
  console.log(`built ${target} -> ${outDir}`);
}
