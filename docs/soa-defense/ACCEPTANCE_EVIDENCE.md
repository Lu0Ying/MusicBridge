# MusicBridge 验收证据清单

> 基线：当前 HEAD `282fa69`（2026-12-26）。证据分四级：**真实第三方服务** / **本机真实能力（隔离真机）** / **桩或自动化测试** / **未验证**。不得把桩测试写成真实服务验收。

## 1. 已通过的功能（本机真实能力，隔离真机）

来源：`D:/mb-accept-verify/acceptance-report.json` 与同目录 `result-*.json`、10 张截图。隔离方式：临时库 `mb_local_accept_20261226`、后端 `18081`、CDP `9223`、独立 `D:/mb-accept-userdata`；验收后临时库、夹具、脚本、userData 均已清理，**未改动用户数据库/曲库/配置/密钥**。53 项检查 51 通过，2 项非产品失败（一次对话框自动化时序超时，后续单独成功；英文歌词音译按设计不支持，已用中文曲目复测覆盖）。

| 领域 | 通过内容 | 证据 |
|---|---|---|
| 本地导入 | WAV INFO 标签读取（Yesterday / The Beatles / Help! / 126s）、重复导入幂等、第二首导入、本机索引只存 `local-music.json` | `result-library.json`、`result-library-2.json`、`01-library-imported.png` |
| 曲库/收藏/歌单/历史/删除 | 2 首曲目展示、收藏/取消收藏与收藏标签、创建歌单/加歌/移除、识别历史空态与 API 一致；`9c8382f` 新增的删除按钮在曲库行与详情页均真机验证 | `result-library-2.json`、`02-library-two-tracks.png`、`03-playlist.png`、`04-history-empty.png`、`D:/mb-delete-verify/` |
| 播放器 | `app://musicbridge-local` 解码字节 118784→196608、进度 1.01→1.92s；暂停静止、继续推进、拖动 40s、音量 0.35、切歌单路、文件缺失提示、恢复后可再播 | `result-player.json` 8/8、`05-player-playing.png`、`06-player-file-missing.png` |
| 退出清理 | 界面退出按钮触发 `requestQuit`：采集停止、试听/播放器释放、下载任务 0、窗口与托盘释放 | `result-exit.json`、桌面主进程退出日志（本轮临时日志已清理，结论记录于 `acceptance-report.json`） |
| 歌词与联动 | LRCLIB 真实歌词 20 行；时间轴随真实播放推进、点击行 seek 50s、拖动到 60s、歌词页暂停/继续；中文 39 行 + ICU4J 拼音 39 行；同语言 `SAME_LANGUAGE` | `result-lyrics.json`、`result-transliteration.json`、`07/08/09-*.png` |
| 扩展协作 | 令牌 + 扩展 Origin 校验（缺令牌 401、网页来源 403）、上下文提交 201 / 幂等 200 / 读取、关联曲目、快捷收藏与取消 | `result-extension.json` 10/10、`10-settings-extension.png` |
| 设置与配置 | 令牌默认遮蔽按需显示、Provider 开关写入 `provider_overrides`（API + 数据库双层核对）、密钥不回显 | `result-settings.json` 7/7 |
| 设置 Bug 修复（`282fa69`） | 修复前保存必然 400（`aiLyrics.model` 为空）；修复后 `SettingsSection.save()` 只提交非空项、`SettingsService.validateUpdateInputs()` 前置校验，复测 7/7 | `result-settings.json`、`SettingsServiceTest.invalidAiModelDoesNotApplyProviderOverrides` |

## 2. 真实第三方服务验证情况

| 服务 | 结论 | 证据 |
|---|---|---|
| LRCLIB | **真实服务已验证**：`https://lrclib.net/api`；本轮隔离验收真实取回 Yesterday 20 行与晴天 39 行同步歌词 | `evidence/m8/m8-e2e-real-lrclib-report.json`（`lrclib: real`，54/54）、`D:/mb-accept-verify/result-lyrics.json`、`result-transliteration.json` |
| iTunes / Apple 试听 | **真实服务已验证**：`evidence/m8/m8-e2e-real-itunes-report.json`（`itunes: real https://itunes.apple.com`，54/54，含候选封面 JPEG、合规门禁）；`evidence/m2/itunes-tw.json`、`itunes-tw-trackview.json`、`caa-headers.txt`、`preview-range-headers.txt`；此前隔离验收曾实测 30s / 206 流式试听 | 同上 |
| MusicBrainz | 真实接口探测样本存在（`evidence/m2/mb-search.json`、`mb-isrc-endpoint.json`、`mb-recording.json`），但**默认关闭、未做本轮端到端真实服务验收** | `evidence/m2/*` |
| 本地 ICU4J 音译（非外部服务） | **本机真实能力已验证**：39 行中文拼音 | `result-transliteration.json`、`09-lyrics-pinyin.png` |
| AudD | **未验证**：需 `AUDD_API_KEY`，本阶段禁止调用计费服务；`ProviderRegistry.disableProvidersMissingApiKey()` 保证缺 Key 不发起请求 | `evidence/m8/*` 明确 `stubServices: ["AudD", ...]` |
| DeepL / 云端 AI 模型 | **未验证**：只有桩配置/桩模型服务与明确错误码（`API_KEY_MISSING`、`AI_FEATURE_DISABLED`） | `evidence/m8/*`、`result-lyrics.json`（`ARGOS_NOT_INSTALLED`） |
| Argos 本地离线翻译 | **本机模型缺失**：返回 `ARGOS_NOT_INSTALLED`，功能按设计明确阻断而非静默失败 | `result-lyrics.json`、`acceptance-report.json` |
| Internet Archive | 代码与许可校验已实现并默认启用，但**真实来源查询未完成验证**：隔离验收网络超时；`evidence/m8/*` 的来源是桩 | `evidence/m8/m8-e2e-real-itunes-report.json`（`查看真实来源能力（Internet Archive 桩）`） |
| Windows Loopback + 真实识别全链路 | **未验证**：`evidence/m8/m8-e2e-report.json` 明确 "Windows loopback 实机未验证"；采集代码与状态机有自动化测试 | `electron/capture/*`、`tests/capture.test.cjs`、`evidence/m8/*` |

## 3. 自动化测试情况（本轮 `282fa69` 之后实测）

| 范围 | 总数 | 通过 | 失败 | 跳过 |
|---|---|---|---|---|
| 后端 `./mvnw.cmd -q test` | 654 | 607 | 0（错误 0） | 47（MySQL 集成测试默认跳过） |
| 桌面 `npm test` | 129 | 129 | 0 | 0 |
| 扩展 `npm test` | 5 | 5 | 0 | 0 |

- 后端 86 个测试类，桌面 16 个测试文件（`tests/*.cjs`），扩展 `tests/extension.test.mjs`。
- 构建：桌面 `npm run typecheck`、`npm run build`；后端 `mvnw -DskipTests package`（可执行 jar）；扩展 `npm run build`（chrome + firefox）均通过。
- `git diff --check` 通过；本阶段只新增 `docs/soa-defense/` 文档。
- **不得声称跳过的 47 项通过**：它们是 MySQL 集成测试，默认跳过；以往批次曾在独立临时库上做过部分集成验证，但本轮未重跑完整集成套件。

## 4. 未完成 / 仅自动化测试的验证项（答辩必须如实标注「待真实凭据验证」）

1. 真实 AudD 识别（含 `user_library` 由识别确认写入、识别历史终态）——需 Token，且属计费服务。
2. Windows 真实 Loopback 采集到 AudD 的端到端流程 A。
3. 跨语言歌词翻译（Argos 模型 / DeepL Key）；云端 AI 原创歌词生成（真实模型凭据）。
4. 真实 archive.org 来源查询与完整文件下载（许可校验代码已完成，真实网络未通）。
5. MusicBrainz 默认关闭下的双源融合真实链路。
6. 生产规模性能/容量数据：**不存在**，不要编造 QPS、延迟或并发数字；可参考 `application.yml` 的配置阈值与 `ConcurrencyReliabilityTest` 等单元/并发测试作为「设计口径」。
7. 在线试听需要用户确认 Apple Promo Content 条款后才允许开启（`PreviewCompliance.streamingAllowed()` 默认 false）。

## 5. 可用于现场演示的流程（按可靠性从高到低）

| 顺序 | 演示 | 需要什么 | 对应证据 |
|---|---|---|---|
| 1 | 本地导入 → 曲库 → 收藏 → 歌单 → 删除 | `npm run dev` + 一个本地音频文件，无外部凭据 | `01/02/03-*.png`、`result-library*.json` |
| 2 | 本地播放 → 暂停/继续/拖动/切歌/音量 → 歌词时间轴同步、点击歌词行跳转 | 同上 + LRCLIB（免费，需网络） | `05-player-playing.png`、`07-lyrics-lines.png`、`result-player.json`、`result-lyrics.json` |
| 3 | 中文歌词音译（39 行拼音） + 同语言翻译明确提示 | 本地 ICU4J，无外部服务 | `09-lyrics-pinyin.png`、`result-transliteration.json` |
| 4 | 浏览器扩展配对 → 网页上下文提交 → 关联曲目 → 快捷收藏 | 扩展 + 本机后端 + 配对令牌 | `10-settings-extension.png`、`result-extension.json` |
| 5 | 设置页 Provider 开关保存与持久化、密钥不回显 | 本机后端 + MySQL | `result-settings.json`、`provider_overrides` 存储层证据 |
| 6 | 架构讲解：能力接口 / 注册选路 / 统一治理 / 调用日志表 | 代码与本文档的 Mermaid 图 | `SOA_TECHNICAL_ANALYSIS.md`、`ARCHITECTURE.md`、`V2__provider_call_log.sql` |
| 7（条件允许） | iTunes 真实元数据/试听（需合规开关）、LRCLIB 真实歌词 | 网络 + 合规确认，不使用计费服务 | `evidence/m8/m8-e2e-real-*`、`evidence/m2/*` |

**建议不要现场演示**：真实 AudD 识别、跨语言翻译、云端 AI 草稿、Internet Archive 下载（缺凭据或不可达）。可用代码 + 桩/自动化测试结论解释「可插拔但未做真实服务验收」。

## 6. 与 SOA 核心能力相关的提交（已核实存在于当前历史）

| 提交 | 内容 |
|---|---|
| `57cc788` | 移除 ZIP 发布体系与登录，默认本机开发运行 |
| `741d392` | 本地音乐导入入库打通（`LocalImportService`、本机索引） |
| `cdfe254` | 播放器与监听面板分离（`PlaybackController`、`PlayerBar`、曲库试听端点） |
| `b653f5c` | 全项目审查修复：设置 Provider 快照覆盖、歌词与播放器联动、同语言翻译短路等 |
| `9c8382f` | 曲库/详情删除歌曲（后端 DELETE + 本机索引清理，不删文件） |
| `282fa69` | 修复未配置 AI 时设置保存必然失败（前置输入校验 + 回归测试） |
| 更早的主干 | `28ee4df`(M3 曲库)、`ea84348`(M4 歌词)、`e0fa29b`(M5 翻译音译)、`662eced`(M6 下载)、`a493984`(M7 AI 草稿)、`a40fde7`(M8 扩展联动) |

历史共 77 个提交；`git log --oneline` 与 `git show -s` 可现场复核。
