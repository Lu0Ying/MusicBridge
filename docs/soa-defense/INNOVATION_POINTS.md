# MusicBridge 创新点提炼（答辩版）

> 口径：只列**当前 HEAD `282fa69` 中有代码实现 + 有可核对证据**的创新点，按「值得强调程度」排序。创新程度表述为「工程层面的自主设计与组合」，不宣称算法原创或分布式架构创新。每个点都给出尚存限制，避免答辩被追问时失分。

---

## 创新点 1（首推）：能力接口 + 统一编排治理，把 14 个异构 Provider 变成可替换的「服务」

**实际解决的问题**：AudD、iTunes、LRCLIB、MusicBrainz、Argos、DeepL、ICU4J、Internet Archive、OpenAI-compatible 的鉴权方式、限流规则、错误码、返回结构、计费口径全不同。业务代码若直接调 API，会退化成一堆分支与散落的 try/catch。

**传统/简单实现的不足**：一个 `RestClient` 包一层工具方法，或 `switch(provider)` 硬编码选路；无法统一限流、预算、降级、日志，替换一个供应商就要改业务流程。

**MusicBridge 的实现**：
- `provider/MusicProvider.java` 公共契约（`id/capability/checkConfig/probeHealth`）+ 8 个 `ProviderCapability`；8 个能力接口（`RecognitionProvider` … `LyricsDraftProvider`）+ 统一 DTO。
- `provider/registry/ProviderRegistry.java` 由 Spring 注入 `List<MusicProvider>` 自动注册；`candidates()` 按能力 + `priority` 选路；`routable()` 要求启用且配置就绪；`disableProvidersMissingApiKey()` 启动期把缺 Key 的 AudD 置为 disabled；`guardMockProviders()` 阻止 Mock 进入非 local/test profile。
- `provider/manager/ProviderManager.java`（715 行）：所有能力入口最终汇入 `execute(ProviderTask<T>, RequestContext)`，依次做缓存 → `SingleFlight` → 选路（能力/启用/冷却/熔断/静态配置）→ 预算 `tryConsumeCall()` → `RateLimiterRegistry.tryAcquire()` → `ProviderCallExecutor.call(timeout)` → `recordCallLog()` / `ProviderUsageStats` / `CostEstimator`；失败由 `handleFailure()`、`shouldSwitch()`、`canRetry()`、`backoff()` 分类处理。

**代码位置**：`musicbridge-backend/src/main/java/com/musicbridge/provider/{MusicProvider,registry,manager,ratelimit,circuit,cache,observability}/`、`common/RequestContext.java`、`config/ProviderProperties.java`、`settings/SettingsService.java`、`provider/admin/ProviderAdminService.java`。

**可展示的运行证据**：
- `application.yml` 的 `musicbridge.providers.policy`（`max-external-calls-per-task: 5`、`max-switches-per-task: 2`、`circuit-failure-threshold: 3`）与每个 Provider 的 `requests-per-second`/`cost-per-unit`。
- `musicbridge-backend/src/main/resources/db/migration/V2__provider_call_log.sql`：调用日志含 trace、重试、from/to Provider、切换原因、估算成本、缓存命中，**不含密钥与音频内容**。
- `D:/mb-accept-verify/result-settings.json`：设置页开关写入 `provider_overrides` 并在 API/存储层复核；`acceptance-report.json` 中 654 后端测试、129 桌面测试、5 扩展测试。
- `evidence/m8/m8-e2e-real-itunes-report.json` / `m8-e2e-real-lrclib-report.json`：真实 iTunes / 真实 LRCLIB 分别接入同一治理链路的端到端报告（各 54 项检查，且明确标注哪些服务是桩）。

**尚存限制**：治理是**进程内**实现（模块化单体），不是注册中心/服务网格；`acoustid`、`acrcloud` 只有配置占位无实现；`CandidateEnrichService`/`LyricsVariantService` 会用 `*From(providerId)` 显式指定来源（仍走 Manager 治理）；缺少生产规模压测数据，不要编造 QPS。

---

## 创新点 2：多源元数据融合与候选仲裁（不把「相关度高」当成「是同一首歌」）

**实际解决的问题**：识别候选的标题/艺人/时长不完整，MusicBrainz 返回的是「相关度 score」而非精确匹配，iTunes 是商店检索结果；直接取第一个结果会把别的歌的信息写进曲库。

**传统/简单实现的不足**：`result[0]` 或「哪个字段非空用哪个」，冲突时没有依据，也不记录来源。

**MusicBridge 的实现**：`metadata/fusion/MetadataFusionService.java` 是纯函数组件，规则明确：
- S1：ISRC 或 MBID 命中 → `MATCHED`（0.95）；S2：标题归一 + 艺人交集 + 时长差 ≤ 5s → `PARTIAL`（0.75）；S3：其他 → `UNMATCHED`（置信度为 null，只返回识别结果本身）。
- 双方都有 ISRC 但不等 → `identifierConflict()` 直接 UNMATCHED 并记 `FusionConflict`；MusicBrainz 的 `score` 不参与匹配判定。
- `pickFields()` 字段级优先级：标题/艺人/专辑/发行日 MB → iTunes → 候选；时长 候选 → MB → iTunes；ISRC/MBID 只认 MusicBrainz；商店页只认 iTunes；空值不覆盖有效值，输出 `provenance` 与冲突列表。
- `recognition/CandidateEnrichService.java` 用 `lookupMetadataFrom("musicbrainz")` 与 `lookupMetadataFrom("itunes")` 取两路结果，并经 `CandidateAccessService`、`EnrichRateGuard` 约束访问与补全频率。

**代码位置**：`musicbridge-backend/src/main/java/com/musicbridge/metadata/fusion/*`、`recognition/CandidateEnrichService.java`、`metadata/MetadataText.java`。

**可展示的运行证据**：`evidence/m2/mb-search.json`、`mb-isrc-endpoint.json`、`itunes-tw.json`（真实接口样本）；`evidence/m8/m8-e2e-real-itunes-report.json`（真实 iTunes 链路）；`MetadataFusionServiceTest` 等单元测试可用固定样本逐条演示 S1/S2/S3 与 ISRC 冲突。

**尚存限制**：MusicBrainz 默认关闭；真实 AudD 识别候选触发的端到端融合未验证；融合是确定性规则，不是机器学习模型。

---

## 创新点 3：歌词候选评分 → LRC 规范化 → 三语逐行关联 → 真实播放器同步

**实际解决的问题**：LRCLIB 一次搜索返回多个同名/翻唱版本，LRC 时间戳格式不统一；翻译与音译若只整段处理，会与原文行错位；歌词页自己计时会导致与播放进度漂移。

**传统/简单实现的不足**：取第一个搜索结果、正则粗分时间戳、把翻译整段塞进另一个文本框、歌词页 `setInterval` 自己走时间轴。

**MusicBridge 的实现**：
- `provider/lrclib/LrclibLyricsProvider.matches()` 三重校验（标题归一、艺人归一包含、时长差 ≤ 5s），`score()` 专辑匹配 +3 / 时长 ≤1s +2、≤5s +1 / 有同步歌词 +1，降序选第一个可解析候选。
- `lyrics/LrcParser.java`：支持 `[mm:ss]`、`[mm:ss.xx]`、`[mm:ss.xxx]`，多时间戳展开、稳定排序、`(startMs,text)` 去重、行号重排；`lyrics/LyricsConsistencyService.java` 用事务保证 `plain_text` 与 `lyric_line` 跨表一致性。
- `lyrics/LyricsVariantService.java`：按 `logicalLines()` 逐行翻译/音译，强制结果行数等于原文行数，拒绝把 Mock 结果保存为正式译文，`buildLines()` 按 `lineNo/startMs` 重建变体并写 `source_lyrics_id`；同语言返回 `SAME_LANGUAGE`，模型缺失返回 `ARGOS_NOT_INSTALLED` 等明确原因。翻译/音译是**两个能力、两个接口、两个字段**（`TranslationProvider` vs `TransliterationProvider`）。
- `electron/player-store.ts` 作为主进程单一进度源：`publishPlayerProgress` / `subscribePlayerProgress` / `resolveTimelinePositionMs` / `requestPlayerToggle` / `requestPlayerSeek`；`src/components/LyricsViewer.tsx` 用 `useSyncExternalStore` 订阅真实音频进度。

**代码位置**：上述文件 + `src/components/PlayerBar.tsx`、`src/App.tsx`。

**可展示的运行证据**（本轮隔离真机，最值得现场演示）：
- `D:/mb-accept-verify/result-lyrics.json`：Yesterday 真实 LRCLIB 20 行；播放进度 29.86→32.38s 时高亮行从 index 3 → 4；点击歌词行跳转到 50.81s（目标 50s）；时间轴拖到 60s 后音频 61.15s；歌词页暂停/继续作用于真实音频。
- `D:/mb-accept-verify/result-transliteration.json`：晴天 39 行真实歌词 + ICU4J 拼音 39 行（示例 `gu shi de xiao huang hua ...`）；同语言翻译返回 `SAME_LANGUAGE`。
- 截图 `D:/mb-accept-verify/07-lyrics-lines.png`、`08-lyrics-transliteration.png`、`09-lyrics-pinyin.png`、`05-player-playing.png`。

**尚存限制**：跨语言翻译需 Argos 模型或 DeepL 凭据（目前只有桩/自动化测试）；音译仅支持中文拼音与日文罗马音，英文歌词按设计返回 `TRANSLITERATION_UNSUPPORTED`。

---

## 创新点 4：把合规、许可与安全边界做成可执行的服务约束，而不是文档免责声明

**实际解决的问题**：试听有 Apple Promo Content 条件、下载必须确认 CC/公有领域许可、网页来源不可信、本机路径与 API Key 不能外泄。

**传统/简单实现的不足**：UI 上写一句「仅供试听」，或把 API Key 直接放进渲染层配置。

**MusicBridge 的实现**：
- `preview/PreviewCompliance.java` 逐条核对 Apple 条件，`streamingAllowed()` 默认 false，`blockingConditions()` 返回 `STORE_PAGE_LINK_MISSING` 等未满足条目，未确认时 `/preview` 一律 `TERMS_UNVERIFIED`；`LICENSE = STREAMING_PREVIEW_ONLY`，后端只做代理转发、不落盘音频字节。
- `provider/archive/ArchiveOrgDownloadProvider.licenseLabel()` 只接受 `/licenses/` 或 `/publicdomain/` 的许可 URL，拒绝 `LICENSE_NOT_ALLOWED` / `SOURCE_ACCESS_RESTRICTED`，`formatRank()` 排序并附 license/licenseUrl/pageUrl。
- `security/AuthFilter.java` 对 `/api/v1/extension/**` 校验扩展 Origin（`chrome-extension://` / `moz-extension://`）与 `X-MusicBridge-Extension-Token`；`ExtensionPairingService` 令牌只存本地 `app_setting`；本地自动登录仅回环地址；后端仅监听 127.0.0.1。
- `library/LocalImportService.java` 与 `web/library/LibraryController.java` 只接收元数据、不接收路径；路径仅存本机 `local-music.json`；`SettingsService` 的 SettingsView 只回 `apiKeyConfigured` 布尔值，不回显 Key；`OpenAiCompatibleLyricsProvider` 系统提示禁止还原/仿写受版权保护歌词，AI 草稿以 `AI_DRAFT` 独立保存。

**代码位置**：上述 + `electron/local-music.ts`、`electron/local-music-policy.ts`、`security/ExtensionPairingService.java`、`lyricsdraft/LyricsDraftService.java`。

**可展示的运行证据**：`D:/mb-accept-verify/result-extension.json`（缺令牌 401、网页 Origin 403、令牌设置页默认遮蔽/按需显示）、`result-settings.json`（API 无 `apiKey` 字段、设置页无密钥明文）、`result-library.json`（本机索引中的绝对路径不进后端）、`evidence/m8/*` 中「试听保持默认关闭与合规门禁」「服务状态接口…不泄露密钥」「AI 草稿不影响原始歌词」、`evidence/m2/preview-range-headers.txt`。

**尚存限制**：本机单机信任模型，`57cc788` 已移除登录体系，不适合多用户远程部署；真实 Archive.org 来源查询曾超时；在线试听需用户确认合规条款后才可开启。

---

## 创新点 5：桌面端本机能力 + 后端 SOA 编排 + 浏览器扩展的跨进程服务组合闭环

**实际解决的问题**：识别发生在「看视频」场景，需要扩展提供网页上下文、Electron 提供系统音频与本地文件、后端提供数据与服务治理，三者必须协同且职责不混杂。

**传统/简单实现的不足**：把所有逻辑塞进一个网页或桌面程序；或把音频/文件传到后端处理，既违背路径隔离又增加复杂度。

**MusicBridge 的实现**：
- 扩展 `src/{collector,api,background-core}.ts` 只提交网页上下文；`webcontext/WebContextService` 按 `clientContextId` 幂等，上下文独立存储、不改写歌曲元数据。
- Electron `electron/capture/controller.ts` 的 `desktopCapturer` + `audio: 'loopback'`、`capture/wav.ts`、`electron/playback.ts`（本地 `app://musicbridge-local` 协议 + Range）、`electron/local-music*.ts` 负责本机音频与文件；`preload.ts` 保持 `contextIsolation`。
- 后端提供 21 个 REST 控制器与 Flyway V1–V12 数据模型，`electron/main.ts` 的 `requestQuit` 统一清理采集/试听/播放器/下载/后端进程；`electron/backend.ts` 追踪并回收真实 Java 进程树。
- `web/library/LibraryController` 的本地导入与删除、`LibraryPreviewController` 的曲库试听把「本地文件」和「在线 Provider」区分成不同能力路径。

**代码位置**：`musicbridge-desktop/electron/*`、`musicbridge-extension/src/*`、`musicbridge-backend/src/main/java/com/musicbridge/{web,webcontext,library,preview}/*`。

**可展示的运行证据**：`D:/mb-accept-verify/acceptance-report.json`（53 项检查、51 项通过；退出日志显示采集/试听/播放器/下载/托盘全部释放）、`result-player.json`（8/8：解码字节、暂停继续、拖动、切歌、音量、文件缺失提示）、`result-library-2.json`（9/9：曲库/收藏/歌单/识别历史）、`result-exit.json`；截图 `01-library-imported.png`、`03-playlist.png`、`06-player-file-missing.png`、`10-settings-extension.png`。

**尚存限制**：**Windows Loopback 真机采集 → 真实 AudD 识别全链路未验证**（`evidence/m8/m8-e2e-report.json` 明确标注）；进程间通信是本机 REST + Electron IPC，不是消息队列或分布式编排。

---

## 不建议当作创新点强调的内容

- 「SOA/微服务架构」本身：当前是模块化单体 + 服务抽象，答辩时应主动说明这一区别（见 `ARCHITECTURE.md`），避免被问到注册中心/服务发现时失分。
- 单纯「调用了 LRCLIB / iTunes / OpenAI API」：这是服务复用，不是创新。
- 「AI 原创歌词」「跨语言翻译」「真实识曲」：代码已落地但缺真实凭据/模型，只能作为**设计完整性与可插拔性**展示，不能宣称已真实验收。
- 视觉主题（日系磁带与 City Pop）：是界面质量加分项，与 SOA 技术增量无关。
