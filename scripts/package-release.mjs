import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import {
  copyFileSync,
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
// 构建机平台：决定用哪套命令包装（Maven wrapper、npm、electron-packager、压缩工具）
const isWindows = process.platform === 'win32';

function quoteArg(arg) {
  return /[\s"]/.test(arg) ? `"${arg.replace(/"/g, '""')}"` : arg;
}

// 目录复制不依赖 fs.cpSync：部分 Node 版本在 Windows 上复制目录会以 EIO 中断，
// 这里用 mkdir + copyFile 递归实现，行为与 cpSync(recursive) 对普通文件的复制一致。
function copyTree(src, dest) {
  if (statSync(src).isDirectory()) {
    mkdirSync(dest, { recursive: true });
    for (const name of readdirSync(src)) {
      copyTree(join(src, name), join(dest, name));
    }
    return;
  }
  copyFileSync(src, dest);
}

function run(command, args, cwd) {
  console.log(`$ ${command} ${args.join(' ')}`);
  // Windows 下 npm、mvnw.cmd、electron-packager.cmd 均为批处理，spawnSync 不能直接执行，需经 shell 解析
  const result = isWindows
    ? spawnSync([command, ...args.map(quoteArg)].join(' '), { cwd, stdio: 'inherit', shell: true })
    : spawnSync(command, args, { cwd, stdio: 'inherit' });
  if (result.status !== 0) {
    throw new Error(`命令失败：${command} ${args.join(' ')} (exit=${result.status})`);
  }
}

run(isWindows ? 'mvnw.cmd' : 'sh',
  isWindows
    ? ['-B', '-q', '-DskipTests', 'package']
    : ['./mvnw', '-B', '-q', '-DskipTests', 'package'],
  join(root, 'musicbridge-backend'));
run('npm', ['run', 'build'], join(root, 'musicbridge-desktop'));
run('npm', ['run', 'build'], join(root, 'musicbridge-extension'));

rmSync(stageRoot, { recursive: true, force: true });
rmSync(packagerOut, { recursive: true, force: true });
const stageApp = join(stageRoot, 'app');
mkdirSync(stageApp, { recursive: true });

copyTree(join(root, 'musicbridge-desktop', 'dist'), join(stageApp, 'dist'));
copyTree(join(root, 'musicbridge-desktop', 'dist-electron'), join(stageApp, 'dist-electron'));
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

const packagerBin = join(root, 'musicbridge-desktop', 'node_modules', '.bin',
  isWindows ? 'electron-packager.cmd' : 'electron-packager');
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
copyTree(producedDir, finalDir);

mkdirSync(join(finalDir, 'backend'), { recursive: true });
const jar = join(root, 'musicbridge-backend', 'target', 'musicbridge-backend-0.1.0-SNAPSHOT.jar');
copyTree(jar, join(finalDir, 'backend', 'musicbridge-backend-0.1.0-SNAPSHOT.jar'));

copyTree(join(root, 'musicbridge-extension', 'dist', 'chrome'), join(finalDir, 'extension', 'chrome'));
copyTree(join(root, 'musicbridge-extension', 'dist', 'firefox'), join(finalDir, 'extension', 'firefox'));

copyTree(join(root, 'packaging', 'config'), join(finalDir, 'config'));
copyTree(join(root, 'packaging', 'scripts'), join(finalDir, 'scripts'));
copyTree(join(root, 'packaging', 'README.md'), join(finalDir, 'README.md'));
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
// Windows 没有 Info-ZIP 的 zip 命令，改用系统自带 bsdtar 生成同结构的 zip 包
run(isWindows ? 'tar' : 'zip',
  isWindows ? ['-a', '-c', '-f', zipFile, packageName] : ['-r', '-q', '-9', zipFile, packageName],
  releaseRoot);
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
