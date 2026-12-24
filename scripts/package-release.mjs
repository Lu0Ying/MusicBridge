import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import {
  cpSync,
  existsSync,
  mkdirSync,
  readFileSync,
  readdirSync,
  rmSync,
  statSync,
  writeFileSync
} from 'node:fs';
import { dirname, join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const version = '0.1.0';
const targetArg = process.argv.find((arg) => arg.startsWith('--target='))?.split('=')[1] ?? 'win32';
const platform = targetArg === 'linux' ? 'linux' : 'win32';
const arch = 'x64';
const releaseRoot = join(root, 'release');
const packageName = `MusicBridge-${version}-${platform}-${arch}`;
const stageRoot = join(releaseRoot, '.stage');
const packagerOut = join(releaseRoot, `.packager-${platform}`);

function run(command, args, cwd) {
  console.log(`$ ${command} ${args.join(' ')}`);
  const result = spawnSync(command, args, { cwd, stdio: 'inherit' });
  if (result.status !== 0) {
    throw new Error(`命令失败：${command} ${args.join(' ')} (exit=${result.status})`);
  }
}

run(process.platform === 'win32' ? 'mvnw.cmd' : 'sh',
  process.platform === 'win32'
    ? ['-B', '-q', '-DskipTests', 'package']
    : ['./mvnw', '-B', '-q', '-DskipTests', 'package'],
  join(root, 'musicbridge-backend'));
run('npm', ['run', 'build'], join(root, 'musicbridge-desktop'));
run('npm', ['run', 'build'], join(root, 'musicbridge-extension'));

rmSync(stageRoot, { recursive: true, force: true });
rmSync(packagerOut, { recursive: true, force: true });
const stageApp = join(stageRoot, 'app');
mkdirSync(stageApp, { recursive: true });

cpSync(join(root, 'musicbridge-desktop', 'dist'), join(stageApp, 'dist'), { recursive: true });
cpSync(join(root, 'musicbridge-desktop', 'dist-electron'), join(stageApp, 'dist-electron'), { recursive: true });
mkdirSync(join(stageApp, 'config'), { recursive: true });
const packagedConfig = {
  apiBaseUrl: 'http://127.0.0.1:18080',
  healthPath: '/health',
  readyPath: '/ready',
  requestTimeoutMs: 8000,
  healthRefreshMs: 5000,
  backend: {
    cwd: '../../backend',
    command: 'java',
    args: ['-jar', 'musicbridge-backend-0.1.0-SNAPSHOT.jar', '--spring.profiles.active=mvp'],
    envFile: '@userData/backend.env.json',
    startupTimeoutMs: 120000
  }
};
writeFileSync(join(stageApp, 'config', 'app.config.json'), `${JSON.stringify(packagedConfig, null, 2)}\n`);
writeFileSync(join(stageApp, 'package.json'), `${JSON.stringify({
  name: 'MusicBridge',
  productName: 'MusicBridge',
  version,
  private: true,
  description: 'MusicBridge desktop (Electron + React + TypeScript)',
  author: 'MusicBridge',
  main: 'dist-electron/main.js'
}, null, 2)}\n`);

const packagerBin = join(root, 'musicbridge-desktop', 'node_modules', '.bin', 'electron-packager');
run(packagerBin, [
  stageApp,
  'MusicBridge',
  `--platform=${platform}`,
  `--arch=${arch}`,
  `--out=${packagerOut}`,
  '--overwrite',
  '--asar=false',
  '--prune=true',
  `--app-version=${version}`,
  '--electron-version=33.4.11'
], root);

const producedDir = join(packagerOut, `MusicBridge-${platform}-${arch}`);
if (!existsSync(producedDir)) {
  throw new Error(`未找到 electron-packager 输出目录：${producedDir}`);
}
const finalDir = join(releaseRoot, packageName);
rmSync(finalDir, { recursive: true, force: true });
mkdirSync(releaseRoot, { recursive: true });
cpSync(producedDir, finalDir, { recursive: true });

mkdirSync(join(finalDir, 'backend'), { recursive: true });
const jar = join(root, 'musicbridge-backend', 'target', 'musicbridge-backend-0.1.0-SNAPSHOT.jar');
cpSync(jar, join(finalDir, 'backend', 'musicbridge-backend-0.1.0-SNAPSHOT.jar'));

cpSync(join(root, 'musicbridge-extension', 'dist', 'chrome'), join(finalDir, 'extension', 'chrome'), { recursive: true });
cpSync(join(root, 'musicbridge-extension', 'dist', 'firefox'), join(finalDir, 'extension', 'firefox'), { recursive: true });

cpSync(join(root, 'packaging', 'config'), join(finalDir, 'config'), { recursive: true });
cpSync(join(root, 'packaging', 'scripts'), join(finalDir, 'scripts'), { recursive: true });
cpSync(join(root, 'packaging', 'README.md'), join(finalDir, 'README.md'));
writeFileSync(join(finalDir, 'VERSION.txt'), `MusicBridge ${version}\nplatform=${platform}\narch=${arch}\n`);

for (const name of ['node_modules', '.git', 'src', 'tests']) {
  if (existsSync(join(finalDir, 'resources', 'app', name))) {
    throw new Error(`发布包混入不应发布的目录：resources/app/${name}`);
  }
}

rmSync(stageRoot, { recursive: true, force: true });
rmSync(packagerOut, { recursive: true, force: true });

function listFiles(dir) {
  const entries = [];
  for (const name of readdirSync(dir).sort()) {
    const full = join(dir, name);
    const stat = statSync(full);
    if (stat.isDirectory()) {
      entries.push(...listFiles(full));
    } else {
      entries.push({ path: relative(finalDir, full), size: stat.size });
    }
  }
  return entries;
}

const files = listFiles(finalDir);
writeFileSync(join(releaseRoot, `${packageName}.files.txt`),
  `${files.map((file) => `${file.size}\t${file.path}`).join('\n')}\n`);

const zipFile = join(releaseRoot, `${packageName}.zip`);
if (existsSync(zipFile)) {
  rmSync(zipFile);
}
run('zip', ['-r', '-q', '-9', zipFile, packageName], releaseRoot);
const zipStat = statSync(zipFile);
const sha256 = createHash('sha256').update(readFileSync(zipFile)).digest('hex');
writeFileSync(join(releaseRoot, `${packageName}.zip.sha256`), `${sha256}  ${packageName}.zip\n`);

console.log(JSON.stringify({
  directory: finalDir,
  zip: zipFile,
  zipBytes: zipStat.size,
  fileCount: files.length,
  sha256
}, null, 2));
