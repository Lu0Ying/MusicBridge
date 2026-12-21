import { BrowserWindow, screen } from 'electron';

export interface PanelControllerDeps {
  preloadPath: string;
  pageUrl: string;
  isDev: boolean;
  log: (message: string) => void;
  /** 面板隐藏时的默认行为：停止采集（安全默认） */
  onHide: () => void;
}

const PANEL_WIDTH = 420;
const PANEL_HEIGHT = 560;

/**
 * 悬浮面板窗口：无边框、置顶、不进任务栏。
 * 面板只承载采集状态与结果，业务逻辑仍在主进程；隐藏面板默认停止采集。
 */
export class PanelController {
  private panel: BrowserWindow | null = null;

  constructor(private readonly deps: PanelControllerDeps) {}

  getWindow(): BrowserWindow | null {
    return this.panel && !this.panel.isDestroyed() ? this.panel : null;
  }

  isVisible(): boolean {
    const window = this.getWindow();
    return window !== null && window.isVisible();
  }

  show(): void {
    const window = this.ensureWindow();
    this.position(window);
    window.show();
    window.focus();
    this.deps.log('悬浮面板已显示');
  }

  hide(): void {
    const window = this.getWindow();
    if (!window) {
      return;
    }
    window.hide();
    this.deps.log('悬浮面板已隐藏');
    this.deps.onHide();
  }

  toggle(): boolean {
    if (this.isVisible()) {
      this.hide();
      return false;
    }
    this.show();
    return true;
  }

  broadcast(channel: string, payload: unknown): void {
    const window = this.getWindow();
    if (window) {
      window.webContents.send(channel, payload);
    }
  }

  destroy(): void {
    const window = this.getWindow();
    this.panel = null;
    if (window) {
      window.destroy();
    }
  }

  private ensureWindow(): BrowserWindow {
    const existing = this.getWindow();
    if (existing) {
      return existing;
    }
    const panel = new BrowserWindow({
      width: PANEL_WIDTH,
      height: PANEL_HEIGHT,
      show: false,
      frame: false,
      resizable: false,
      maximizable: false,
      minimizable: false,
      fullscreenable: false,
      skipTaskbar: true,
      alwaysOnTop: true,
      backgroundColor: '#0f172a',
      title: 'MusicBridge 悬浮面板',
      webPreferences: {
        preload: this.deps.preloadPath,
        contextIsolation: true,
        nodeIntegration: false,
        sandbox: true
      }
    });
    panel.setAlwaysOnTop(true, 'floating');
    panel.setMenuBarVisibility(false);

    // 关闭按钮 / Alt+F4 一律当作「隐藏 + 停止采集」，避免采集在无可见出口的情况下继续
    panel.on('close', (event) => {
      if (!panel.isDestroyed()) {
        event.preventDefault();
        this.hide();
      }
    });
    panel.on('closed', () => {
      this.panel = null;
    });

    if (this.deps.isDev) {
      void panel.loadURL(this.deps.pageUrl);
    } else {
      void panel.loadFile(this.deps.pageUrl);
    }
    this.panel = panel;
    return panel;
  }

  private position(window: BrowserWindow): void {
    const display = screen.getPrimaryDisplay();
    const { x, y, width } = display.workArea;
    window.setPosition(x + width - PANEL_WIDTH - 24, y + 24, false);
  }
}
