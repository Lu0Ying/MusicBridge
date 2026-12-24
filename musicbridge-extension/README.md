# MusicBridge 浏览器扩展（M8）

TypeScript + WebExtensions MV3，面向 Chrome / Microsoft Edge（Chromium），另提供 Firefox 兼容构建。

## 功能边界

- 仅由用户主动点击触发：获取当前网页标题、URL、来源、可选 HTML5 video 标题/播放位置、采集时间。
- 不支持视频信息的页面明确显示“不可用”，不假设所有站点都使用标准 `<video>`。
- 不读取密码、Cookie、表单敏感信息或浏览器历史；不后台扫描；不采集/下载/提取网页音频；不静音或控制网页媒体。
- 扩展通过本机配对令牌（`X-MusicBridge-Extension-Token`）只访问 `/api/v1/extension/**` 受限接口；
  不包含任何第三方 Provider Key，不建立独立用户系统。
- 网页上下文独立存储，确认桌面端识别候选后通过 `/api/v1/web-contexts/{id}/link` 关联 Recording，不改写歌曲元数据。

## 权限清单（最小化）

| 权限 | 用途 |
| --- | --- |
| `activeTab` | 用户点击扩展时读取当前标签页标题/URL 并执行一次页面视频信息读取 |
| `scripting` | 在 activeTab 授权的当前页面读取 HTML5 `<video>` 的 `currentTime`/标题属性 |
| `storage` | 保存本机后端地址与扩展配对令牌 |
| `host_permissions: http://127.0.0.1/*, http://localhost/*` | 只访问本机 MusicBridge 后端 |

未申请 `<all_urls>`、`tabs` 全站读取、`webRequest`、`cookies`、`history` 等权限；不使用远程加载脚本。

## 构建

```bash
npm install
npm run build          # dist/chrome（Chrome/Edge）与 dist/firefox
npm run typecheck
npm test               # Node 单元/集成测试（manifest 权限、采集降级、API、SW 休眠恢复、幂等）
```

## 加载方式

- Chrome/Edge：打开 `chrome://extensions` 或 `edge://extensions` → 开启开发者模式 → 加载已解压的扩展程序 → 选择 `dist/chrome`。
- Firefox：临时加载 `dist/firefox/manifest.json`（Firefox 兼容构建使用 `background.scripts` 而非 service_worker）。
  **注意**：Firefox 构建仅做静态/单元兼容，未在真实 Firefox 浏览器中做运行时加载验证；Chrome/Edge 内核在 Chromium 中已完成真实加载与联调验证。

## 配对与使用

1. 在桌面端“浏览器扩展与网页上下文”区域显示并复制配对令牌。
2. 打开扩展 → “连接设置” → 填写本机后端地址（默认 `http://127.0.0.1:18080`）与令牌 → 保存并测试连接。
3. 在视频页面点击扩展 → “获取当前网页信息” → 检查预览 → “发送到 MusicBridge”。
4. 回到桌面端选中该上下文并开始手动系统 Loopback 采集；确认识别候选后自动关联。
5. 已关联曲目的上下文可在扩展内快捷收藏/取消收藏，并可在桌面端曲库查看完整内容。
