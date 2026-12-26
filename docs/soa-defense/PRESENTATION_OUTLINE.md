# MusicBridge 课程展示与答辩提纲

> 依据当前 HEAD `282fa69` 与 `ACCEPTANCE_EVIDENCE.md`、`SOA_TECHNICAL_ANALYSIS.md`、`INNOVATION_POINTS.md`、`ARCHITECTURE.md`。
> 展示原则：**先给可运行的软件，再给架构与创新，最后主动交代边界**。凡是没有真实服务凭据的环节，用代码 + 自动化测试 + 明确错误提示解释，不冒充真实验收。

## 一、建议展示结构（约 12 页 + 现场演示）

| 页 | 标题 | 建议内容 | 本页应展示的截图/架构图/运行证据 |
|---|---|---|---|
| 1 | 问题与场景 | 「看视频时听到背景音乐，想识别并保存/看歌词」；桌面悬浮面板 + 主工作台；强调是本地桌面工具，无账号、无云账号体系 | `D:/mb-d-theme-shots/12-panel.png`（历史截图）、`D:/mb-d-theme-shots/01-home.png` |
| 2 | 产品全景 | 一页讲清 5 个页面（首页/曲库/歌曲详情/歌词/设置）+ 底部播放器 + 悬浮面板；给出当前版本与启动方式 `npm run dev` | `D:/mb-accept-verify/01-library-imported.png`、`02-library-two-tracks.png`、`05-player-playing.png` |
| 3 | 系统架构 | 明确「Electron 桌面端 + Spring Boot 本地后端 + MySQL + 浏览器扩展 + 外部 Provider」，**主动说明是模块化单体 + 服务抽象，不是微服务集群** | `ARCHITECTURE.md` 的系统架构 Mermaid 图 |
| 4 | SOA 核心：能力接口与注册选路 | `MusicProvider` / 8 个 `ProviderCapability` / 8 个能力接口 / `ProviderRegistry.candidates()` 与 `enabledCandidates()` / `guardMockProviders()`；说明「加一个 Provider 不改业务代码」 | `provider/MusicProvider.java`、`registry/ProviderRegistry.java` 关键代码片段；`application.yml` 的 `entries` |
| 5 | SOA 核心：统一编排与治理 | `ProviderManager.executeSingle()` 的选路顺序图（缓存→单飞→能力/启用/冷却/熔断→预算→限流→调用→日志/成本），列出 `policy` 的 5/2/3 阈值 | `ARCHITECTURE.md` 的服务协作流程 Mermaid 图；`V2__provider_call_log.sql` 表字段 |
| 6 | 创新 1：多源融合与候选仲裁 | S1/S2/S3、ISRC 冲突不合并、字段级优先级与 provenance | `MetadataFusionService.fuse()` 规则表；`evidence/m2/mb-search.json`、`itunes-tw.json` |
| 7 | 创新 2：歌词候选评分 + 三语逐行联动 | `matches()` 三重校验 + `score()` 权重 + `LrcParser` 规范化 + `LyricsVariantService` 行数一致性 + `player-store` 单一进度源 | `D:/mb-accept-verify/07-lyrics-lines.png`、`09-lyrics-pinyin.png`；`result-lyrics.json` 的 seek 50s 数据 |
| 8 | 创新 3：合规、许可与安全边界 | `PreviewCompliance` 默认关闭、`ArchiveOrgDownloadProvider.licenseLabel()`、扩展令牌 + Origin 401/403、路径只在本机、Key 不回显 | `result-extension.json`、`result-settings.json`、`10-settings-extension.png` |
| 9 | 服务组合五条流程 | A 识别 / B 补全 / C 歌词 / D 下载 / E AI 草稿，逐条标注「真实可运行 / 待凭据 / 仅桩」 | `SOA_TECHNICAL_ANALYSIS.md` §3 的流程表；`evidence/m8/m8-e2e-real-lrclib-report.json` 的 `flows` 字段（明确 stub-pass / partial-real） |
| 10 | 验收与测试成绩 | 53 项隔离真机检查 51 通过；654 后端（47 MySQL IT 默认跳过）/129 桌面/5 扩展测试；构建通过；提交历史 77 次 | `D:/mb-accept-verify/acceptance-report.json`、`git log --oneline` |
| 11 | 失败与修复（体现工程闭环） | 试听按钮误呼出监听面板 → `cdfe254`；曲库为空 → `741d392`；设置 Provider 快照覆盖启用 → `b653f5c`；缺 AI 时设置保存 400 → `282fa69`；附每个修复的复测证据 | `result-settings.json`（7/7 复测）、`result-player.json`（8/8） |
| 12 | 边界与后续 | 主动列出未验证项（真实 AudD、Loopback 全链路、Argos 模型、DeepL/云端 AI、真实 archive.org、性能数据）；说明不继续堆注册中心/消息队列的理由 | `ACCEPTANCE_EVIDENCE.md` §4；`evidence/m8/m8-e2e-report.json` 的 "Windows loopback 实机未验证" |

## 二、现场演示顺序（约 10–12 分钟）

按**不依赖外部凭据 → 依赖免费服务 → 最后讲架构**的顺序，避免现场网络或凭据问题打断演示：

1. **启动**（1 min）：`npm run dev`，展示 `/ready`、设置页「本地服务在线」与真实 API Base URL。
2. **本地闭环**（3 min）：导入本地音频 → 曲库出现带标签的曲目 → 收藏 → 收藏标签 → 新建歌单/加歌/移除 → 详情页删除。对应 `01/02/03-*.png`。
3. **播放器 + 歌词**（3 min）：播放 → 暂停/继续 → 拖动 → 切歌 → 音量；打开歌词页，展示高亮行随真实播放推进、点击歌词行跳转、时间轴拖动、暂停/继续。对应 `05/07-*.png`。
4. **音译与翻译边界**（1.5 min）：中文曲目点击「音译」得到逐行拼音；点「翻译」展示 `SAME_LANGUAGE` / `ARGOS_NOT_INSTALLED` 的**明确错误提示**，说明可插拔但未做真实凭据验收。对应 `09-lyrics-pinyin.png`。
5. **扩展与设置**（2 min）：设置页显示配对令牌（默认遮蔽）、扩展提交网页上下文 → 关联曲目 → 快捷收藏；保存设置后演示 Provider 开关持久化与密钥不回显。对应 `10-settings-extension.png`。
6. **退出与资源清理**（0.5 min）：点击退出，展示日志中采集/试听/播放器/下载/托盘释放。
7. **架构收尾**（1–2 min）：切到架构图与 `ProviderManager` 代码，讲能力接口与治理，明确「模块化单体，不是微服务集群」。

**演示前检查**：本机 MySQL 8.4 已启动、`musicbridge-backend/.env` 存在、已构建 `dist`/`dist-electron`、准备一个带标签或可识别的本地音频文件；不填任何 AudD/DeepL/云端 AI 密钥，不打开试听合规开关。

## 三、可能的答辩问题及回答依据

| 问题 | 回答要点 | 依据 |
|---|---|---|
| 「这算 SOA 吗？不是就调了几个 API？」 | 不是按部署形态，而是按**服务抽象与组合**：8 类能力接口、14 个 Provider 实现、注册表按能力+优先级选路、`ProviderManager` 统一治理、统一 DTO 与错误码、跨桌面/后端/扩展组合。主动说明是模块化单体，没有注册中心。 | `SOA_TECHNICAL_ANALYSIS.md` §2；`provider/*` |
| 「替换一个服务商要改多少代码？」 | 实现对应能力接口 + `@Component` + `entries` 配置即可，业务不感知；但融合/变体场景会用 `lookupMetadataFrom`/`translateFrom` 显式指定来源，仍统一走 Manager 治理，不直接调 API 客户端。 | `ProviderRegistry` 构造注入、`CandidateEnrichService` |
| 「多源数据冲突怎么处理？」 | S1 标识符 / S2 标题+艺人+时长 / S3 不采信；ISRC 冲突判 UNMATCHED 并记冲突；字段级优先级与 provenance；MusicBrainz score 不参与匹配。 | `MetadataFusionService.java` |
| 「限流熔断是配置说说而已吗？」 | 有实装：令牌桶 `TokenBucketRateLimiter`、三态 `CircuitBreaker`、`RequestContext` 单任务预算（5 次调用 / 2 次切换）、`SingleFlight`、失败分类停用/冷却、调用日志落 `provider_call_log`。配置在 `application.yml` 的 `policy`。 | `provider/{ratelimit,circuit,manager,cache}/`、`V2__provider_call_log.sql` |
| 「歌词同步是自己计时还是真跟音频？」 | 主进程 `player-store` 单一进度源，歌词页 `useSyncExternalStore` 订阅真实音频；点击行/拖时间轴反向 `requestPlayerSeek`。有 50s / 60s 的真机数值。 | `result-lyrics.json`、`electron/player-store.ts` |
| 「有没有真实调用第三方服务？」 | 有：LRCLIB 真实歌词（20/39 行）、iTunes 真实元数据与试听（历史 54/54 报告，含封面与 Range）。**没有**：AudD、DeepL、云端 AI、真实 archive.org 下载；这些明确标注待凭据。 | `evidence/m8/m8-e2e-real-*`、`acceptance-report.json` |
| 「 AudD 识别为什么没演示？」 | 需 Token 且为计费服务；`ProviderRegistry.disableProvidersMissingApiKey()` 保证缺 Key 不发起请求；Windows Loopback 真机全链路也未验证。可展示采集状态机、任务队列、确认入库的自动化测试与代码，不谎称实机。 | `evidence/m8/m8-e2e-report.json`、`RecognitionWorker.java` |
| 「AI 功能是真模型吗？」 | 是 OpenAI-compatible 可插拔 Provider，但真实云端调用未做；只验证过本地桩兼容服务与「默认关闭时拒绝」逻辑；输出独立 `AI_DRAFT`，不写原歌词表、不带伪造时间轴。 | `provider/openai/*`、`lyricsdraft/*`、`evidence/m8/*` |
| 「安全与合规怎么保证？」 | 试听合规门禁默认关闭并逐条列阻塞条件；下载只认 CC/CC0 许可 URL；扩展接口校验令牌与 Origin，缺令牌 401 / 网页来源 403；本地路径只存 `local-music.json`；Key 只写不回显；后端仅 127.0.0.1。 | `PreviewCompliance.java`、`ArchiveOrgDownloadProvider.java`、`AuthFilter.java`、`result-extension/settings.json` |
| 「测试覆盖如何？有没有性能数据？」 | 后端 654（607 通过、47 MySQL IT 默认跳过）、桌面 129、扩展 5，全部 0 失败；构建与类型检查通过。**没有生产规模性能数据**，只能给配置阈值与并发测试，不编造 QPS。 | `acceptance-report.json`、`application.yml` |
| 「为什么不拆微服务 / 上消息队列？」 | 单机本地桌面工具，跨进程组合已足够；拆分会增加部署与一致性成本，且无多用户/远程场景。SOA 价值在能力抽象、可替换与治理，不在进程数量。 | `AGENTS.md` §3；`57cc788` |
| 「最大的遗留风险？」 | 核心识别链路（Loopback + 真实 AudD）没有端到端真机证据；跨语言翻译/云端 AI 需模型或凭据；真实下载来源网络不可达。已用「明确阻断 + 可插拔设计」降低风险，但不能算已验收。 | `ACCEPTANCE_EVIDENCE.md` §4 |

## 四、讲解纪律

- 提到 `evidence/m8/*` 时必须同时说明报告里的 `stubServices` / `flows: stub-pass` 字段，避免把桩说成真实服务。
- 47 项跳过的 MySQL 集成测试要说「默认跳过」，不能算通过数。
- 不要把 `acoustid` / `acrcloud` 的配置占位说成已实现 Provider。
- 架构图只画实际的 4 类本地组件 + 外部 Provider，不画服务发现、消息队列、网关集群。
