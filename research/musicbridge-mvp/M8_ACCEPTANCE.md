# MusicBridge M8 验收记录

> 日期：2026-12-24
> 范围：浏览器扩展、桌面端联动、免安装压缩包、M1–M7 完整端到端验收。

## 1. 交付物

| 项目 | 值 |
| --- | --- |
| Windows 免安装包 | `release/MusicBridge-0.1.0-win32-x64.zip` |
| 压缩包大小 | 173,240,952 字节（约 165.2 MiB） |
| SHA-256 | `39bedd6cac8e71942c7766f5dfd32d2ddfea9ed695c01494eb1a5d475ec95b2d` |
| 文件清单 | `release/MusicBridge-0.1.0-win32-x64.files.txt`（154 个文件） |
| 解压后目录 | `MusicBridge-0.1.0-win32-x64/`（`MusicBridge.exe`、`resources/`、`backend/`、`extension/`、`config/`、`scripts/`、`README.md`） |

运行依赖（未随包附带，README 已明确）：Windows x64、Java 21、MySQL 8.4；数据库结构由后端 Flyway V1–V12 自动迁移。
用户数据目录：`%APPDATA%\MusicBridge\`（`backend.env.json`、会话/索引、`logs/`、`backend.pid`）；本地音乐默认 `%USERPROFILE%\Music\MusicBridge`。

## 2. 浏览器扩展

- 代码：`musicbridge-extension/`（TypeScript + WebExtensions MV3），构建产物 `dist/chrome`（Chrome/Edge 通用）与 `dist/firefox`（兼容构建）。
- 权限：`activeTab`、`scripting`、`storage`，`host_permissions` 仅 `http://127.0.0.1/*` 与 `http://localhost/*`；无 `<all_urls>`、Cookie、历史、webRequest、远程脚本。
- 功能：用户主动“获取当前网页信息”→ 读取标题/URL/来源/可选 HTML5 `<video>` 标题与播放位置/采集时间 → 预览 → 主动发送；显示连接状态、发送结果；查看最近上下文、快捷收藏/取消收藏关联曲目；全部 HTTP 经由 MV3 Service Worker 重新读取 `chrome.storage.local`，不依赖常驻内存。
- 与桌面端通信：复用后端 REST 与本地账号数据；扩展使用桌面端显示的本地配对令牌（`X-MusicBridge-Extension-Token`，后端 `app_setting` 持久化，可重置失效），只允许访问 `/api/v1/extension/**`；AuthFilter 同时校验 Origin 必须为扩展协议，网页来源 403。
- 关联 Recording：扩展提交 `clientContextId` 幂等创建 `web_context`（独立表，不修改 recording/work）；桌面端确认识别候选后调用 `POST /api/v1/web-contexts/{id}/link` 关联当前用户曲库中的 Recording；可从曲库详情按 recordingId 查看关联网页，也可解除关联（不删除上下文）。
- Firefox：提供 `manifest.firefox.json`（`background.scripts`），仅静态/单元兼容，未在真实 Firefox 运行时验证。

## 3. 桌面端联动

- 新增“浏览器扩展与网页上下文”区块：配对令牌显示/复制/重置、上下文列表（页面标题、URL、来源、视频标题/位置、采集时间、关联曲目/收藏状态）、打开网页、快捷收藏、解除关联、“用作本次识别上下文并开始采集”。
- 识别确认自动关联：选中网页上下文后，确认候选入库成功会调用关联接口并刷新；网页标题不会进入歌曲元数据。
- 曲库详情显示关联网页上下文并可打开原网页。
- 设置页新增“服务状态总览”：后端、MySQL、AudD Token、歌词生成 Provider、DeepL、Argos 本地模型、试听合规开关（默认关闭）、本地音乐目录、扩展配对状态；不显示任何密钥。
- 系统音频采集机制未改动（Windows Electron Loopback，M1 语义保持）；扩展不采集/下载音频、不静音标签页、不控制网页媒体。
- 后端启动、就绪检查与退出清理增强：发布包环境变量模板首次创建、`@userData` 路径解析、PID 文件、残留后端进程按命令行标识清理、日志尾部摘要错误提示、跨平台进程树终止（Windows `taskkill /T`，类 Unix 进程组）、SIGINT/SIGTERM 退出路径。

## 4. 端到端验收（流程 A–E）

自动化脚本：`scripts/m8-e2e.cjs`（本地受控桩服务 + 真实后端 + 真实 MySQL 8.4 + 真实桌面端下载管理模块）。
另执行真实第三方服务变体：`M8_REAL_LRCLIB=true` 与 `M8_REAL_ITUNES=true`。

| 流程 | 状态 | 说明 |
| --- | --- | --- |
| A 浏览器网页到识别与曲库 | **桩测试通过** | 扩展 HTTP 接口 + Chromium 真实扩展加载验证；AudD 使用本地桩，Windows 系统 Loopback 实机采集未在本 Linux 环境验证；Web 上下文去重、关联 Recording、收藏、曲库详情与取消收藏不删曲库均通过 |
| B 歌曲资料与试听 | **桩测试通过 + 真实 iTunes 部分验证** | iTunes 桩/真实接口元数据与封面、商店页、试听默认关闭 `TERMS_UNVERIFIED`；真实 iTunes 变体验证了真实元数据/封面可达性（见 `evidence/m8/m8-e2e-real-itunes-report.json`） |
| C 歌词与多语言 | **桩测试通过 + 真实 LRCLIB 部分验证** | LRCLIB 桩与真实网络歌词（39 行同步时间轴）、DeepL 桩翻译对齐、icu4j 真实音译、翻译失败后原文与已存译文保留；真实 LRCLIB 报告 `evidence/m8/m8-e2e-real-lrclib-report.json` |
| D 下载与本地管理 | **桩测试通过** | Internet Archive 桩（CC BY 4.0）来源查询、下载任务、真实桌面端 `DownloadManager`/`LocalMusicService` 流式落盘、文件头/大小校验、本地文件关联、缺失/变化检测、移除关联不误删曲库；本环境 archive.org 连接超时，未完成真实 Internet Archive 下载验证 |
| E AI 歌词草稿 | **桩测试通过** | 默认关闭 403 `AI_FEATURE_DISABLED`、主动启用并配置本地 OpenAI-compatible 桩、生成 `AI_DRAFT`、编辑、列表、删除、原始歌词与翻译/音译不变；没有真实模型 Key，未验证真实模型生成 |

## 5. 测试与构建结果

- 后端：`sh ./mvnw -B test`（`MB_RUN_MYSQL_IT=true`，MySQL 8.4.4）：**619 tests, 0 failures, 0 errors, 0 skipped**；Flyway V1–V12 从空库迁移和升级测试通过。
- MySQL 8.4 集成测试：包含 `M8WebContextMySqlTest`（网页上下文幂等/关联/收藏/跨用户隔离、扩展配对令牌持久化）。
- 桌面端：`npm run typecheck`、`npm run build`、`npm test`：**100 tests, 0 fail**（含 M8 客户端、配置模板、PID/残留进程、下载与本地文件）。
- 浏览器扩展：`npm run typecheck`、`npm test`：**5 tests, 0 fail**；另有真实 Chromium 130（Debian Chromium 156 内核）通过 CDP `Extensions.loadUnpacked` 加载验证：popup 加载、配对、连接状态、发送上下文、重复发送幂等、401 反馈、Service Worker 停止后唤醒恢复，见 `evidence/m8/extension-chromium-report.json` 与从 Windows 发布包解压扩展验证 `extension-chromium-winpkg-report.json`。
- 构建：`mvn package`、桌面 `npm run typecheck` / `npm run build`、扩展 `npm run build`（chrome+firefox）。
- 发布包验证：
  - Windows zip 在干净目录解压，校验 SHA-256、必需文件、无 `node_modules`/`src`/`tests`/Git/密钥；解压后的 `backend/musicbridge-backend-0.1.0-SNAPSHOT.jar` 真实启动并连接 MySQL 8.4，`/health` `/ready` 200，Flyway 1–12 成功；解压后的 `extension/chrome` 在 Chromium 中真实加载并联调后端通过。
  - 同打包脚本生成 Linux x64 包，在 Xvfb 中以非 root 用户启动打包 Electron，自动启动后端、`/health` `/ready` 200、页面加载完成、写入设置、退出无残留进程、再次启动设置保持（容器缺 user namespace，验证命令临时加 `--no-sandbox`；产品脚本与代码未使用该参数）。Windows 可执行文件本身未在 Linux 上直接运行，Windows GUI 实机验证仍需在 Windows 环境完成。
- `git diff --check`：通过。

## 6. 安全与合规

- Electron：`contextIsolation: true`、`nodeIntegration: false`、`sandbox: true` 保持；Renderer 仅白名单 IPC；令牌只在主进程。
- 扩展：最小权限、无全站访问、无远程代码；配对令牌可重置；Origin 与令牌双重校验；参数严格校验；密钥不进入扩展。
- 本地通信：后端仅 `127.0.0.1`；扩展接口 CORS 只做响应头放行，实际请求由 AuthFilter 拒绝非扩展 Origin；跨用户 404/过滤。
- 音频捕获：扩展不采集音频、不静音、不控制媒体、不绕过 DRM；桌面端仍为手动 Windows Loopback。
- 下载：只转发 Provider 确认许可的完整文件，限制域名/大小/格式；经桌面端校验落盘；移除关联与删除文件分离。
- Mock 隔离：`mvp` profile 全部 mock 禁用；所有桩测试与真实服务验证在报告中分别标注。

## 7. 遗留问题

- 真实 AudD 识别需真实 Token/额度，本次未调用真实 AudD（全部使用本地桩）；Windows 系统 Loopback 采集未在 Windows 实机验证。
- 真实 Internet Archive 下载因本环境连接超时未完成；以本地受控桩 + 桌面端真实文件流程验证。
- 真实模型生成、真实 DeepL 翻译未验证（DeepL/OpenAI 均由本地桩替代；Argos 本机未安装 argostranslate，状态接口正确显示不可用）。
- Firefox 构建未做真实浏览器运行验证；Edge 未单独启动（使用同一 Chromium 内核验证并加载 Chrome 构建）。
- Windows 打包可执行文件（MusicBridge.exe）与 `.bat` 脚本未在 Windows 实机执行；已在 Linux 以同脚本/Linux 包验证桌面端启动链路，Windows zip 已验结构、后端 jar、扩展真实加载。
