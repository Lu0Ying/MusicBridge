# MusicBridge 0.1.0 Windows 免安装版

本压缩包是解压即用的免安装版本，不需要运行安装向导。程序文件与用户配置、数据库、本地音乐文件分开存放，升级程序时只需替换程序目录。

## 1. 运行依赖（请先安装）

- **Windows 10/11 x64**
- **Java 21（JRE 或 JDK）**：未随包附带，请安装 Temurin/OpenJDK 21 并确保 `java -version` 可用。
- **MySQL 8.4**：外部依赖，未随包附带。需要一个本机 MySQL 8.4 服务和可访问的数据库账号。

> 当前 MVP 的系统音频采集使用 Windows 系统 Loopback；不支持 macOS/Linux 音频采集。

### 初始化 MySQL（首次一次）

1. 启动本机 MySQL 8.4（默认监听 `127.0.0.1:3306`）。
2. 用管理员账号执行 `scripts\init-mysql.sql`：
   ```sql
   CREATE DATABASE IF NOT EXISTS musicbridge CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
   CREATE USER IF NOT EXISTS 'musicbridge'@'127.0.0.1' IDENTIFIED BY '你的密码';
   GRANT ALL PRIVILEGES ON musicbridge.* TO 'musicbridge'@'127.0.0.1';
   FLUSH PRIVILEGES;
   ```
3. 表结构由后端启动时 Flyway 自动迁移（V1–V12），无需手工建表。

## 2. 首次启动

1. 完整解压本压缩包到任意目录（不要直接在压缩软件中双击运行）。
2. 双击 `scripts\start-musicbridge.bat`。启动脚本会检查 Java 21。
3. 首次运行会创建用户配置模板：
   `%APPDATA%\MusicBridge\backend.env.json`
4. 用记事本打开该文件，至少填写：
   - `MYSQL_PASSWORD`：MySQL 密码
   - `MUSICBRIDGE_LOCAL_PASSWORD`：MusicBridge 桌面端登录密码（用户名默认 `local`）
   - 如需真实音乐识别：设置 `AUDD_RECOGNITION_ENABLED` 为 `"true"`，并填写 `AUDD_API_KEY`
   - 可选 DeepL：设置 `DEEPL_ENABLED` 为 `"true"` 并填写 `DEEPL_API_KEY`
5. 保存后重新双击 `scripts\start-musicbridge.bat`。Electron 会自动启动 `backend\musicbridge-backend-0.1.0-SNAPSHOT.jar`（Java 进程）并等待 `/health` 与 `/ready` 就绪。
6. 在桌面端工作台登录，首次可查看“设置 → 服务状态总览”确认数据库、Provider、试听开关与扩展配对状态。

后端默认只监听 `127.0.0.1:18080`；如修改 `MB_SERVER_PORT`，需同步在桌面端“连接配置”里修改 API Base URL。

## 3. 关闭

- 从托盘菜单退出，或直接关闭工作台窗口；Electron 会结束自己启动的后端 Java 进程。
- 如遇异常退出，运行 `scripts\stop-musicbridge.bat` 清理残留的 `MusicBridge.exe` 与后端 PID（读取 `%APPDATA%\MusicBridge\backend.pid`）。
- 应用下次启动时也会检查该 PID 文件，仅当命令行包含 `musicbridge-backend` 时清理残留进程。

## 4. 浏览器扩展（Chrome / Edge / Firefox）

- 构建产物在 `extension\chrome`（Chrome/Edge 通用）与 `extension\firefox`（兼容构建，未做真实 Firefox 运行时验证）。
- Chrome/Edge：打开 `chrome://extensions` 或 `edge://extensions`，开启“开发者模式”，选择“加载已解压的扩展程序”，指向 `extension\chrome`。
- 扩展权限仅包含：`activeTab`、`scripting`、`storage` 以及本机后端 `http://127.0.0.1/*`、`http://localhost/*`。不申请全站访问、Cookie、历史或 webRequest。
- 在桌面端“浏览器扩展与网页上下文”区域查看/复制扩展配对令牌，填入扩展“连接设置”并保存。
- 使用方式：在视频网页打开扩展 → 点击“获取当前网页信息” → 点击“发送到 MusicBridge” → 在桌面端“浏览器扩展与网页上下文”中将该上下文“用作本次识别上下文并开始采集” → 确认识别候选后会自动关联该网页上下文。扩展不采集音频、不静音标签页、不控制网页播放。

## 5. 用户数据目录与升级备份

| 内容 | 位置 |
| --- | --- |
| 程序文件 | 解压目录（`MusicBridge.exe`、`resources\`、`backend\`、`extension\`、`scripts\`、`config\`） |
| Electron 用户配置/会话/本地音乐索引/扩展配对令牌缓存 | `%APPDATA%\MusicBridge\` |
| 后端环境变量配置（含密钥，请勿外传） | `%APPDATA%\MusicBridge\backend.env.json` |
| 日志 | `%APPDATA%\MusicBridge\logs\` |
| 数据库数据 | MySQL 8.4 数据目录（外部管理） |
| 本地音乐文件 | 默认 `%USERPROFILE%\Music\MusicBridge`，可在桌面端“设置 → 本地音乐”修改 |

升级：退出程序后解压新版本到新目录（或替换程序文件），不要删除 `%APPDATA%\MusicBridge\`、MySQL 数据与本地音乐目录，用户设置、登录会话、曲库与本地文件关联会保留。
备份：备份 MySQL 的 `musicbridge` 数据库、`%APPDATA%\MusicBridge\` 与本地音乐目录。`backend.env.json` 含密码与 API Key，不要放入发布包或提交到 Git。

## 6. 可选功能说明

- **试听**：默认关闭（`PREVIEW_TERMS_VERIFIED=false`），保持 M2 合规门禁；未确认前返回 `TERMS_UNVERIFIED`。
- **AI 原创歌词草稿**：默认关闭；需在桌面端设置中主动启用并配置兼容 OpenAI Chat Completions 的 Base URL/模型/API Key，或在设置中指向本机兼容服务。
- **翻译**：默认本地 Argos 侧车（需要本机 Python 与 argostranslate 及语言模型，未安装时明确显示不可用）；DeepL 为可选，默认关闭。
- **Mock Provider**：`mvp` profile 下全部禁用，不能写入正式曲库；开发/测试环境使用 Mock 时界面会明确标注“非真实识别”。

## 7. 故障排查

- 启动后显示“后端未启动/未就绪”：检查 `%APPDATA%\MusicBridge\logs\backend-run-*.log` 与“设置 → 服务状态总览”。
- 数据库错误：确认 MySQL 8.4 正在运行、账号密码与 `MYSQL_URL` 一致、数据库 `musicbridge` 已创建。
- 识别提示“未配置识别密钥”：填写 AudD Token 并在桌面端设置中启用，或保持未启用（此时不会发起真实识别）。
- 扩展显示“配对令牌无效”：在桌面端重置配对令牌并在扩展中重新填写。
