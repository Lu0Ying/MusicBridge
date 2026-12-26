const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const desktopRoot = path.join(__dirname, '..');
const projectRoot = path.join(desktopRoot, '..');
const read = (...parts) => fs.readFileSync(path.join(desktopRoot, ...parts), 'utf-8');

test('窗口语义：主窗口关闭触发真正退出，隐藏面板不退出应用', () => {
  const main = read('electron', 'main.ts');
  assert.match(main, /function requestQuit\(reason: string\): void/);
  assert.match(main, /mainWindow\.on\('close', \(event\) => \{[\s\S]*event\.preventDefault\(\);[\s\S]*requestQuit\('关闭主窗口'\)/);
  assert.match(main, /mainWindow\.on\('minimize',[\s\S]*主窗口已最小化到任务栏（应用与后端继续运行）/);
  assert.match(main, /ipcMain\.handle\('app:quit',[\s\S]*requestQuit\('界面退出按钮'\)/);
  assert.match(main, /onQuit: \(\) => requestQuit\('托盘退出菜单'\)/);
  const panel = read('electron', 'panel.ts');
  assert.match(panel, /panel\.on\('close', \(event\) => \{[\s\S]*if \(this\.quitting \|\| panel\.isDestroyed\(\)\) \{[\s\S]*return;[\s\S]*event\.preventDefault\(\);[\s\S]*this\.hide\(\);/);
});

test('退出清理：停止采集/试听/下载、清理后端并记录失败，清理后显式结束进程', () => {
  const main = read('electron', 'main.ts');
  assert.match(main, /app\.on\('before-quit',[\s\S]*captureController\?\.stop\('应用退出，采集已停止'\)/);
  assert.match(main, /退出清理：已释放试听资源/);
  assert.match(main, /playbackController\?\.dispose\(\)/);
  assert.match(main, /退出清理：主界面播放器资源已释放/);
  assert.match(main, /downloadManager\?\.shutdown\('应用退出'\)/);
  assert.match(main, /const backendCleaned = supervisor\?\.shutdown\(\)/);
  assert.match(main, /后端进程清理失败，已保留 PID 文件与错误日志/);
  assert.match(main, /app\.on\('window-all-closed',[\s\S]*if \(quitInProgress\)[\s\S]*app\.exit\(0\)/);
  const backend = read('electron', 'backend.ts');
  assert.match(backend, /shutdown\(\): boolean/);
  assert.match(backend, /退出清理：结束后端进程 pid=\$\{pid\} 失败，保留 PID 文件以便下次启动回收/);
  const downloads = read('electron', 'downloads.ts');
  assert.match(downloads, /shutdown\(reason = '应用退出'\): number[\s\S]*active\.controller\.abort\(\)/);
});

test('面板入口与退出操作：明确退出按钮、工作台跳转与快捷键提示', () => {
  const panel = read('src', 'panel', 'PanelApp.tsx');
  assert.match(panel, /window\.musicbridge\.openWorkbench\('home', recognition\.recognitionId\)/);
  assert.match(panel, /退出 MusicBridge/);
  assert.match(panel, /window\.musicbridge\.quitApp\(\)/);
  assert.match(panel, /隐藏面板不退出应用/);
  const preload = read('electron', 'preload.ts');
  assert.match(preload, /quitApp: \(\) => ipcRenderer\.invoke\('app:quit'\)/);
  assert.match(preload, /openWorkbench:/);
  assert.match(preload, /ipcRenderer\.on\('navigate', listener\)/);
});

test('开发启动脚本：结束桌面进程时停止后端进程树并记录失败', () => {
  const dev = fs.readFileSync(path.join(projectRoot, 'scripts', 'dev.mjs'), 'utf-8');
  assert.match(dev, /function killTree\(child\)/);
  assert.match(dev, /taskkill/);
  assert.match(dev, /结束子进程 pid=\$\{child\.pid\} 失败/);
  assert.match(dev, /desktopChild\.on\('exit', \(code\) => \{\s*shutdown\(code \?\? 0\);\s*\}\);/);
  assert.match(dev, /if \(backendStartedHere\)[\s\S]*stopBackend\(\)/);
  const desktopDev = read('scripts', 'dev.mjs');
  assert.match(desktopDev, /killTree\(vite\)/);
  assert.match(desktopDev, /killTree\(electron\)/);
});
