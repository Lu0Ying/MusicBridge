import { contextBridge, ipcRenderer } from 'electron';

/**
 * 采集工作窗口的窄接口：只允许上报采集进度与 PCM，不暴露任何文件系统或网络能力。
 */
const api = {
  ready: () => ipcRenderer.send('capture:worker-ready'),
  started: (sampleRate: number) => ipcRenderer.send('capture:worker-started', { sampleRate }),
  level: (value: number) => ipcRenderer.send('capture:worker-level', value),
  chunk: (payload: {
    pcm: ArrayBuffer;
    frames: number;
    sampleRate: number;
    rms: number;
    peak: number;
  }) => ipcRenderer.send('capture:worker-chunk', payload),
  error: (message: string) => ipcRenderer.send('capture:worker-error', message),
  ended: () => ipcRenderer.send('capture:worker-ended'),
  onCommand: (callback: (command: string) => void) => {
    const listener = (_event: Electron.IpcRendererEvent, command: unknown) => {
      if (typeof command === 'string') {
        callback(command);
      }
    };
    ipcRenderer.on('capture:worker-command', listener);
    return () => {
      ipcRenderer.removeListener('capture:worker-command', listener);
    };
  }
};

contextBridge.exposeInMainWorld('captureWorker', api);
