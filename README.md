# MusicBridge

本机 Windows 桌面音乐工具：在观看视频时呼出桌面悬浮面板，采集系统音频并识别背景音乐，支持曲库、收藏与歌单、歌词同步/翻译/音译、AI 原创歌词草稿、本机音乐保存，以及浏览器扩展网页上下文配对。

- 桌面端：Electron + React + TypeScript（`musicbridge-desktop`）
- 后端：Java 21 + Spring Boot 3.5（`musicbridge-backend`，仅监听 `127.0.0.1:18080`）
- 数据库：本机 MySQL 8（默认 `127.0.0.1:3306`，库名 `musicbridge_dev`，不存在时自动创建并执行 Flyway 迁移）
- 浏览器扩展：`musicbridge-extension`

## 直接启动开发环境

前置条件：本机已安装 Java 21、Node.js 与 MySQL 8（MySQL 服务已启动），依赖已安装（`musicbridge-desktop/node_modules`）。

1. 首次使用：复制 `musicbridge-backend/.env.example` 为 `musicbridge-backend/.env`，填写本机 MySQL 账号与密码（该文件已被 git 忽略，不会提交）。
2. 在项目根目录执行：

```bash
npm run dev
```

脚本会依次完成：

- 检查 MySQL 端口是否可连接；
- 若 `18080` 尚无可用的后端，则通过 Maven Wrapper（`mvnw.cmd`）启动后端并等待 `/ready` 就绪（日志输出到 `evidence/dev/`）；
- 启动 `musicbridge-desktop` 的 Electron + Vite 开发模式；退出桌面端时自动停止本脚本启动的后端。

当前为本机单用户模式：打开桌面端即直接进入主界面，无需用户名/密码登录。浏览器扩展端点仍强制校验扩展配对令牌与扩展来源。

数据库默认连接 `127.0.0.1:3306` 的 `root`，库名为 `musicbridge_dev`；已有其他库不会被清理或改写。生产部署可通过 `MYSQL_URL` / `MYSQL_USER` / `MYSQL_PASSWORD` 覆盖，无需改代码。

## 可选第三方服务

所有第三方服务均不是启动前置条件，未配置时应用仍可启动，对应功能会给出提示：

- 识曲（AudD Token）、DeepL、AI 歌词模型：可在桌面端「设置」中填写 API Key（只写入后端，不会回显）；
- Argos 本地翻译、LRCLIB 歌词、Internet Archive 下载、ICU4J 音译默认启用；
- 也可通过 `musicbridge-backend/.env` 环境变量配置（见 `.env.example`）。

## 界面与退出行为

- 主界面采用「日系磁带与 City Pop」视觉：暖纸底点阵背景、钴蓝主色与朱红印记、硬描边偏移阴影；左侧为带 A1–A5 编号的磁带脊导航，首页包含海报、磁带状态卡、当前识别状态与曲目单式最近识别。
- 页面分为首页、曲库、歌曲详情、歌词、设置；设置集中收纳识别服务、翻译与 AI、浏览器扩展及本地与高级配置。
- 曲库支持「导入本地音乐」（MP3 / M4A / WAV / FLAC / OGG）：读取文件标签写入标题、艺人、专辑与时长并落为正式曲库记录；本地文件绝对路径只保存在本机 `local-music.json`，不上传后端。
- 曲库行和歌曲详情页都提供「删除」按钮：确认后把歌曲移出当前用户曲库，并清理该歌曲的收藏、歌单条目、网页上下文关联、正在播放的状态和本机文件索引；不删除本机音频文件，也不删除曲库目录数据（work / recording / release）。
- 主界面底部播放器：本地导入歌曲点击「试听 / 播放」直接播放已保存的本地音频，不打开悬浮监听面板；在线歌曲复用曲库试听端点（保留试听合规开关，仅流式播放合法预览片段），没有可用预览时直接提示。播放器支持播放/暂停、进度拖动、时长与音量控制，切换歌曲会停止上一首，播放结束或退出时释放音频资源。
- 歌词页与播放器联动：播放当前歌曲时时间轴、当前行高亮、拖动进度、播放/暂停和点击歌词行跳转都会作用于真实播放进度；未播放该歌曲时保留手动时间轴预览。翻译与音译按行随原文同步显示。
- 悬浮面板是快捷入口：`Ctrl+Shift+M` 可随时呼出或隐藏，面板右上角 `×` 只隐藏面板并停止采集/试听，不会退出应用，之后仍可用快捷键再次呼出。
- 真正退出应用：关闭主窗口，或在侧边栏、悬浮面板底部、托盘菜单点击「退出 MusicBridge」。退出时会停止进行中的采集、试听与下载任务，并清理本应用启动的后端进程；开发模式下根目录启动脚本也会结束对应的 Maven / Spring Boot 与 Vite 进程，失败会记录错误。

## 常用命令

```bash
# 根目录：启动完整开发环境
npm run dev

# 桌面端
cd musicbridge-desktop
npm test          # 单元测试
npm run typecheck
npm run build

# 后端
cd musicbridge-backend
./mvnw.cmd test
./mvnw.cmd spring-boot:run
```
