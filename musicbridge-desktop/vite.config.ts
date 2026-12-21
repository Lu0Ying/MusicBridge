import { resolve } from 'node:path';
import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

export default defineConfig({
  plugins: [react()],
  // 打包后由 Electron 通过 file:// 加载，资源使用相对路径
  base: './',
  server: {
    port: 5173,
    strictPort: true
  },
  build: {
    outDir: 'dist',
    rollupOptions: {
      // 三个入口：工作台、悬浮面板、隐藏采集窗口
      input: {
        main: resolve(__dirname, 'index.html'),
        panel: resolve(__dirname, 'panel.html'),
        capture: resolve(__dirname, 'capture.html')
      }
    }
  }
});
