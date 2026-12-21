import { Menu, Tray, nativeImage, type NativeImage } from 'electron';

export type TrayState = 'IDLE' | 'CAPTURING' | 'OFFLINE' | 'ERROR';

export interface TrayControllerDeps {
  log: (message: string) => void;
  onOpenPanel: () => void;
  onOpenWorkbench: () => void;
  onStartCapture: () => void;
  onStopCapture: () => void;
  onQuit: () => void;
}

const COLORS: Record<TrayState, [number, number, number]> = {
  IDLE: [100, 116, 139],
  CAPTURING: [239, 68, 68],
  OFFLINE: [148, 163, 184],
  ERROR: [245, 158, 11]
};

const LABELS: Record<TrayState, string> = {
  IDLE: '空闲',
  CAPTURING: '采集中',
  OFFLINE: '后端未就绪',
  ERROR: '采集错误'
};

/** 用 BGRA 位图生成 16×16 圆点图标，避免引入二进制素材 */
function createDotIcon(color: [number, number, number]): NativeImage {
  const size = 16;
  const buffer = Buffer.alloc(size * size * 4);
  const center = (size - 1) / 2;
  const radius = 6.2;
  for (let y = 0; y < size; y += 1) {
    for (let x = 0; x < size; x += 1) {
      const distance = Math.sqrt((x - center) ** 2 + (y - center) ** 2);
      const index = (y * size + x) * 4;
      if (distance <= radius) {
        // 边缘做一点抗锯齿
        const alpha = distance > radius - 1 ? Math.round(255 * (radius - distance)) : 255;
        buffer[index] = color[2];
        buffer[index + 1] = color[1];
        buffer[index + 2] = color[0];
        buffer[index + 3] = Math.max(0, Math.min(255, alpha));
      }
    }
  }
  return nativeImage.createFromBitmap(buffer, { width: size, height: size });
}

/**
 * 托盘：采集状态必须始终有一个可见出口（空闲 / 采集中 / 后端未就绪 / 错误）。
 */
export class TrayController {
  private tray: Tray | null = null;
  private state: TrayState = 'IDLE';

  constructor(private readonly deps: TrayControllerDeps) {
    try {
      this.tray = new Tray(createDotIcon(COLORS.IDLE));
      this.tray.setToolTip('MusicBridge · 空闲');
      this.tray.on('double-click', () => this.deps.onOpenPanel());
      this.rebuildMenu();
      this.deps.log('托盘图标已创建');
    } catch (error) {
      this.deps.log(`托盘创建失败：${error instanceof Error ? error.message : String(error)}`);
      this.tray = null;
    }
  }

  update(state: TrayState, tooltip: string): void {
    this.state = state;
    if (!this.tray) {
      return;
    }
    this.tray.setImage(createDotIcon(COLORS[state]));
    this.tray.setToolTip(`MusicBridge · ${LABELS[state]} · ${tooltip}`);
    this.rebuildMenu();
  }

  destroy(): void {
    this.tray?.destroy();
    this.tray = null;
  }

  private rebuildMenu(): void {
    if (!this.tray) {
      return;
    }
    const capturing = this.state === 'CAPTURING';
    const menu = Menu.buildFromTemplate([
      { label: `状态：${LABELS[this.state]}`, enabled: false },
      { type: 'separator' },
      { label: '打开悬浮面板', click: () => this.deps.onOpenPanel() },
      {
        label: '开始监听（10 秒）',
        enabled: !capturing,
        click: () => this.deps.onStartCapture()
      },
      { label: '停止监听', enabled: capturing, click: () => this.deps.onStopCapture() },
      { type: 'separator' },
      { label: '打开工作台', click: () => this.deps.onOpenWorkbench() },
      { label: '退出 MusicBridge', click: () => this.deps.onQuit() }
    ]);
    this.tray.setContextMenu(menu);
  }
}
