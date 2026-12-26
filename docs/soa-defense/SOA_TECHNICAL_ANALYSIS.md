# MusicBridge SOA 技术成果分析

> 本文以 2026-12-26 实际 HEAD `282fa69`（`fix(settings): 修复未配置 AI 时设置保存始终失败`）的代码为准撰写，不复用旧报告的架构描述。所有类名、方法名、路径均可在当前仓库中核对。
> 定位：**MusicBridge 是「一个 Spring Boot 本地后端 + 一个 Electron 桌面端 + 一个浏览器扩展 + 一个 MySQL 库」构成的模块化单体 + 服务抽象架构，不是已部署的微服务集群**。其 SOA 特征体现在能力接口、统一服务编排与治理、跨进程服务组合，而不是进程拆分或注册中心。

## 0. 现状核实

| 项 | 实际值 |
|---|---|
| HEAD | `282fa69`，与 `origin/master` 一致 |
| 历史提交数 | 77（重点提交 `57cc788` / `741d392` / `cdfe254` / `b653f5c` / `9c8382f` / `282fa69` 均在历史中） |
| 后端 | Java 21 / Spring Boot 3.5.6，86 个 `*Test.java`，Flyway V1–V12 |
| 桌面端 | Electron 33 + React 18 + TypeScript，`electron/` 27 个主进程模块，16 个测试文件 |
| 扩展 | Chrome/Firefox MV3，`src/background-core.ts` 等 |
| 后端控制器 | 26 个 `*Controller.java`（其中 `web/` 下 20 个；另有 `ExtensionApiController`、`ExtensionPairingController`、`ProviderAdminController` 等） |
| 数据库 | MySQL 8.4，Flyway 迁移 V1–V12，含 `provider_call_log`（V2） |
| 本阶段 | 只新增 `docs/soa-defense/` 文档；不改业务逻辑、不调用计费服务 |

## 1. 服务清单与状态

状态口径：**真实服务验证** = 有真实第三方服务/真实本机能力的调用证据；**本地真实能力** = 不依赖外部凭据、可在隔离环境真机运行；**仅 Mock/自动化测试** = 只有桩或单元/接口测试；**待真实凭据** = 代码已落地但未取得凭据或本地模型；**未实现** = 只有配置占位。

### 1.1 Provider 实现（14 个，按 `MusicProvider.id()` 核对）

| Provider ID | 能力 | 实现位置 | 默认启用 | 状态 |
|---|---|---|---|---|
| `audd` | RECOGNITION | `provider/audd/AuddRecognitionProvider.java` | 否 | **待真实凭据**（`AUDD_API_KEY`；`Registry.disableProvidersMissingApiKey()` 缺 Key 直接不参与选路） |
| `musicbrainz` | METADATA | `provider/musicbrainz/MusicBrainzMetadataProvider.java` | 否 | 仅 Mock/自动化测试；`evidence/m2/mb-search.json`、`mb-isrc-endpoint.json` 为真实接口探测样本 |
| `itunes` | METADATA + PREVIEW | `provider/itunes/ItunesProvider.java`（同时 `implements MetadataProvider, PreviewProvider`） | 否 | **真实服务验证**：`evidence/m8/m8-e2e-real-itunes-report.json` 标注 `itunes: real https://itunes.apple.com`，54/54 检查通过；此前隔离验收曾实测 30s / 206 试听流 |
| `lrclib` | LYRICS | `provider/lrclib/LrclibLyricsProvider.java` | 是 | **真实服务验证**：`evidence/m8/m8-e2e-real-lrclib-report.json`（`lrclib: real https://lrclib.net/api`，54/54）；`D:/mb-accept-verify/result-lyrics.json`（Yesterday 20 行同步歌词）、`result-transliteration.json`（晴天 39 行） |
| `argos` | TRANSLATION | `provider/argos/ArgosTranslationProvider.java` + `ProcessArgosTranslateClient.java` | 是 | **待外部环境**（需本地 Argos 模型；缺模型返回 `ARGOS_NOT_INSTALLED`，`D:/mb-accept-verify/result-lyrics.json`） |
| `deepl` | TRANSLATION | `provider/deepl/DeeplTranslationProvider.java` | 否 | **待真实凭据**（`DEEPL_API_KEY`）；`evidence/m8/*` 明确标注「DeepL 桩」 |
| `icu4j` | TRANSLITERATION | `provider/transliteration/Icu4jTransliterationProvider.java` | 是 | **本地真实能力**：中文拼音 39 行已真机验证（`D:/mb-accept-verify/result-transliteration.json`）；日文 Kuromoji + ICU4J 罗马音在配置注释与代码中有实现，本轮未单独真机验证；`evidence/m8/*` 标注 `icu4j transliteration real local` |
| `archiveorg` | DOWNLOAD | `provider/archive/ArchiveOrgDownloadProvider.java` | 是 | 代码已实现且默认启用，但**真实服务验证未完成**：隔离验收中查询超时，`evidence/m8/*` 的下载来源是「Internet Archive 桩」，桌面端下载与文件校验为真实本机实现 |
| `openai-compatible` | LYRICS_GENERATION | `provider/openai/OpenAiCompatibleLyricsProvider.java` | 否（AI 草稿默认关闭） | **待真实凭据**：只验证过本地假 OpenAI 兼容服务（`evidence/m8/*` 标注「桩」）与后端拒绝逻辑 |
| `mock-recognition` / `mock-metadata` / `mock-lyrics` / `mock-translation` / `mock-transliteration`（5 个） | 对应能力 | `provider/mock/*` | 否 | **仅 Mock**：`ProviderRegistry.guardMockProviders()` 禁止非 `local/test` profile 启用；`RecognitionConfirmService.confirm()` 拒绝把 Mock 候选写入曲库 |

配置占位但**无实现**（不得计入服务清单）：`application.yml` 中的 `acoustid`、`acrcloud` 仅有 `entries` 配置项，没有对应 Provider 类。

### 1.2 非 Provider 但构成服务组合的能力

| 能力 | 位置 | 状态 |
|---|---|---|
| 浏览器扩展上下文协作 | `musicbridge-extension/src/{background-core,api,collector}.ts`；`webcontext/ExtensionApiController.java`；`security/ExtensionPairingService.java`；`security/AuthFilter.java` | **本地真实能力**：令牌 + 扩展 Origin 校验（401/403）、上下文提交/幂等/关联、快捷收藏；`D:/mb-accept-verify/result-extension.json` 10/10 |
| Windows 系统 Loopback 采集 | `musicbridge-desktop/electron/capture/controller.ts`（`setDisplayMediaRequestHandler` + `audio: 'loopback'`）、`capture/wav.ts` | 代码与自动化测试已落地；**Windows 真实采集到 AudD 识别全链路未验证**（`evidence/m8/m8-e2e-report.json` 明确写 "Windows loopback 实机未验证"） |
| 本地音乐导入/播放/存储 | `electron/local-music.ts`、`local-music-store.ts`、`audio-metadata.ts`、`playback.ts`、`player-store.ts`；`library/LocalImportService.java` | **本地真实能力**：`D:/mb-accept-verify/result-library*.json`、`result-player.json` 8/8；路径只写本机 `local-music.json` |
| 曲库/收藏/歌单/识别历史/删除 | `web/library/LibraryController.java`、`library/*`、`playlist/*`、`web/history/*` | **本地真实能力**：隔离真机验收通过 |
| 试听合规门禁 | `preview/PreviewCompliance.java`、`preview/PreviewService.java`、`web/library/LibraryPreviewController.java` | 默认关闭且逐条列阻塞条件；开启后曾实测 iTunes 30s 流式试听 |
| 设置/Provider 启停与持久化 | `settings/SettingsService.java`、`provider/admin/*`、`web/settings/SettingsController.java` | **本地真实能力**：`D:/mb-accept-verify/result-settings.json` 7/7，含 `282fa69` 修复后的复测 |
| AI 原创歌词草稿 | `lyricsdraft/LyricsDraftService.java`、`web/lyricsdraft/LyricsDraftController.java` | 生成/编辑/删除链路完整，但只有桩服务验证；输出独立 `AI_DRAFT`，不写 `lyrics`/`lyric_line` |

## 2. 服务抽象与解耦（以代码为准）

### 2.1 三层契约

- 公共契约 `provider/MusicProvider.java`：`id()`、`capability()`、`checkConfig()`（**静态检查，不发外部请求**）、`probeHealth()`（默认不参与主链路）。能力枚举 `ProviderCapability` 含 8 类：RECOGNITION / METADATA / LYRICS / TRANSLATION / TRANSLITERATION / PREVIEW / DOWNLOAD / LYRICS_GENERATION。
- 能力接口（均在 `provider/<capability>/`）：`RecognitionProvider.recognize`、`MetadataProvider.lookup`、`LyricsProvider.fetch`、`TranslationProvider.translate`、`TransliterationProvider.transliterate`、`PreviewProvider.describe`、`DownloadProvider.search`、`LyricsDraftProvider.generate`。接口注释明确「选择、降级、熔断与计量由 ProviderManager 负责」。
- 统一 DTO：`provider/dto/`（`MetadataRecord`、`RecordingDTO`、`RecordingRelationDTO`、`ReleaseDTO`、`SourceRef` 等）与 `provider/{lyrics,recognition,translation,transliteration,preview,download,lyricsdraft}/` 下的 `*DTO`/`*Query`/`*Result`。业务层拿到的是统一 DTO，不是 iTunes/AudD 原始 JSON。

### 2.2 注册与选路：`provider/registry/ProviderRegistry.java`

- 构造注入 `List<MusicProvider>`（Spring 自动收集所有实现），`add()` 校验非空 ID 与 ID 唯一；`register()` 供测试注入临时 Provider。
- `candidates(ProviderCapability)`：按能力过滤 + 按 `ProviderProperties.ProviderSetting.priority` 升序；`enabledCandidates()` 再过滤 `routable()`（启用 + 静态配置就绪）。
- `disableProvidersMissingApiKey()`：启动时把缺 Key 的 `audd` 置为 disabled，避免「显示启用却必然失败」。
- `guardMockProviders()`：非 `local/test` profile 启用 `mock-*` 直接启动失败，防止 Mock 进生产选路。
- `provides()` 的特例：`PreviewProvider` 可由主能力为 METADATA 的 `ItunesProvider` 兼任，注释说明是为了避免重复配置与互相独立（实际并不独立）的限流/熔断。

### 2.3 统一编排与治理：`provider/manager/ProviderManager.java`（715 行）

按能力暴露统一入口：`recognize()`、`lookupMetadata()`、`lookupMetadataFrom()`、`describePreview()`、`searchDownloadSources()`、`fetchLyrics()`、`translate()`、`translateFrom()`、`transliterate()`、`transliterateFrom()`、`generateLyricsDraftFrom()`，最终都汇入泛型 `execute(ProviderTask<T>, RequestContext)` / `executeSingle()`。

`executeSingle()` 与 `selectCandidates()` 的实际顺序：

1. 缓存：`CaffeineProviderQueryCache.get()`；命中可用返回，`STALE_CACHE` 仅在无候选时兜底；`SingleFlight.run()` 防同键并发击穿造成重复计费。
2. 选路：`registry.enabledCandidates(capability)` → `task.providerFilter()` → `ProviderRuntimeState.isDisabled()` / 冷却 → `CircuitBreakerRegistry.state() == OPEN` 跳过 → `provider.checkConfig().ready()`，不完整时 `runtimeState.disableProvider()`。
3. 调用：`CircuitBreaker.tryAcquire()` → `RequestContext.budget().tryConsumeCall()` → `RateLimiterRegistry.tryAcquire()` → `ProviderCallExecutor.call(timeoutMs, ...)`。
4. 结果：`matchPredicate()` 判空结果、`recordCallLog()` 写 `ProviderCallLog`、`ProviderUsageStats` 计数、`CostEstimator` 估算成本、熔断 `onSuccess()`。
5. 失败：`handleFailure()` 按错误码分支——`CONFIG_ERROR`/`AUTH_INVALID` 停用 Provider，`PERMISSION_DENIED` 能力冷却或账号级停用，`QUOTA_EXCEEDED` Provider 冷却，`RATE_LIMITED` 冷却 + 熔断，`TEMPORARY_UNAVAILABLE` 熔断；`shouldSwitch()` 决定是否跨 Provider 降级；`canRetry()`/`backoff()` 定义 5xx 指数退避 + 抖动、429 遵守 `Retry-After` 且只重试 1 次；`cacheNegative()` 缓存空结果。

配套组件：`provider/ratelimit/TokenBucketRateLimiter.java`、`circuit/CircuitBreaker.java`（CLOSED/OPEN/HALF_OPEN，半开许可）、`cache/*`、`observability/{JdbcProviderCallLogRecorder,ProviderUsageStats,DefaultCostEstimator}.java`，以及落库表 `V2__provider_call_log.sql`（记录 trace/provider/capability/重试/切换原因/估算成本/缓存命中，**不记密钥与音频内容**）。配置常量在 `application.yml` 的 `musicbridge.providers.policy`：`max-external-calls-per-task: 5`、`max-switches-per-task: 2`、`circuit-failure-threshold: 3` 等。

### 2.4 配置、启停与可替换性

- `config/ProviderProperties.java`：`entries` 表按 providerId 配 `enabled/priority/timeout-ms/requests-per-second/burst-capacity/cost-per-unit/base-url/api-key`；`policy` 为全局治理阈值。
- `provider/admin/ProviderAdminService.listProviders()` 汇总启用、优先级、配置就绪、熔断状态、运行时停用原因与冷却时间；`probe()` 受白名单 + 10 分钟缓存约束（避免健康检查产生计费）。
- `settings/SettingsService.java` 在运行时应用 `provider_overrides`（`app_setting` 表），并持久化 DeepL Key、AI 配置与 AudD Token；`update()`（含 `282fa69` 新增的 `validateUpdateInputs()`）在任何变更应用前先做纯校验。`SettingsServiceTest` 有回归用例。
- **替换 Provider 是否需要改业务代码**：新增同能力实现（实现能力接口 + Spring `@Component` + `entries` 配置）即可被注册与选路，**无需改业务代码**；替换配置优先级/开关/限流/熔断阈值也只改配置与 `provider_overrides`。
- **诚实的例外**：少数业务场景需要「指定来源」而非按能力仲裁——`recognition/CandidateEnrichService.java` 用 `providerManager.lookupMetadataFrom(MUSICBRAINZ_ID/ITUNES_ID, ...)` 取两路结果做融合；`lyrics/LyricsVariantService.java` 用 `translateFrom(provider, ...)`、`transliterateFrom(...)`；`lyricsdraft/LyricsDraftService.java` 用 `generateLyricsDraftFrom(PROVIDER_ID, ...)`。这些调用仍**经过统一 Manager 治理**（限流/熔断/预算/日志/错误归一），不直接触碰 `RestClient*ApiClient`，因此解耦边界仍成立，但不应宣称「业务代码完全没有 providerId」。

### 2.5 错误归一与 API 边界

`provider/error/ProviderException.java` + `ProviderErrorCode`（CONFIG_ERROR / AUTH_INVALID / PERMISSION_DENIED / RATE_LIMITED / QUOTA_EXCEEDED / TEMPORARY_UNAVAILABLE / NO_MATCH / UNSUPPORTED_INPUT）把各服务商 HTTP 状态归一；`error/ErrorCatalog.java` 与 `web/ApiExceptionHandler.java` 把后端错误转成带 `code/message/source/retryable` 的 `ApiError`；`common/RequestContext.java` 的预算贯穿一次业务任务。桌面端 `electron/error-policy.ts` 与 `src/lib/` 侧按错误码给出可重试提示。

## 3. 服务组合与业务流程（实际链路）

### A. 视频背景音乐识别：网页上下文 → 桌面端 → Loopback → 识曲 → 候选 → 确认入库

1. 扩展 `src/collector.ts` 采集网页上下文，`src/api.ts` 经 `X-MusicBridge-Extension-Token` + 扩展 Origin 提交到 `webcontext/ExtensionApiController.create()`（`WebContextService.create()` 按 `clientContextId` 幂等）。
2. 桌面端 `WebContextSection` 的 `useContext()` 把上下文设为「本次识别上下文」，并触发 `capture:start`。
3. `electron/capture/controller.ts` 的 `setDisplayMediaRequestHandler` 返回 `audio: 'loopback'`，`capture/wav.ts` 的 `analyzePcm()`/`encodeWav()` 生成片段，经 `electron/clips.ts` 上传 `web/clips/ClipController.java`。
4. `web/recognitions/RecognitionController.java` → `recognition/RecognitionTaskService.submit()` → `RecognitionQueue`/`RecognitionWorker.process()`；Worker 用 `ProviderManager.recognize()` 调 `AuddRecognitionProvider`，终态写入 `RecognitionHistoryService.recordTerminal()`。
5. 候选经 `recognition/CandidateEnrichService` 补全，`recognition/RecognitionConfirmService.confirm()` 校验归属/过期/SUCCEEDED/**拒绝 Mock 结果**，复用或新建 Recording、写 `external_ref` 与占位发行、可选加入 `user_library`，并写 `MusicEventWriter` 事件。

**真实可运行程度**：扩展上下文、桌面端上下文选择、后端识曲任务状态机、候选与确认入库均有自动化测试或真实接口证据；**Loopback 真机采集 + 真实 AudD 全链路未验证**（缺 Token，且 `evidence/m8/m8-e2e-report.json` 标注 Windows loopback 实机未验证）。`FingerprintVault` 明确「指纹不落库，重启即取消」也是可靠性设计。

### B. 歌曲资料补全：识别结果 → 元数据查询 → 候选处理 → 字段补全 → 曲库

`recognition/CandidateEnrichService.enrich()` 先经 `CandidateAccessService`（归属/状态）、`EnrichRateGuard`，再用 `lookupMetadataFrom("musicbrainz")` 与 `lookupMetadataFrom("itunes")` 两路查询；结果交给 `metadata/fusion/MetadataFusionService.fuse(candidate, musicbrainz, itunes)`：

- S1 ISRC/MBID 命中 → `MATCHED` 0.95；S2 标题归一相等 + 艺人交集 + 时长差 ≤ 5s → `PARTIAL` 0.75；S3 其余 → `UNMATCHED`（不编造置信度、只返回识别结果本身）。
- 双方 ISRC 冲突 → `identifierConflict()` 判 UNMATCHED 并记 `FusionConflict`；MusicBrainz 的 `score` 是相关度，**不参与匹配判定**。
- `pickFields()` 按字段级优先级取第一个有效值：标题/艺人/专辑/发行日 MB → iTunes → 候选；时长 候选 → MB → iTunes；ISRC/MBID 只认 MusicBrainz；商店页只认 iTunes；记录 `provenance` 与冲突。

**证据**：`evidence/m2/mb-search.json`、`mb-isrc-endpoint.json`、`itunes-tw.json`（真实接口样本）；`evidence/m8/m8-e2e-real-itunes-report.json`（真实 iTunes 元数据链路，54 项检查）；`MetadataFusionService` 是纯函数组件，有 `MetadataFusionServiceTest`（另有 `ProviderManagerRoutingTest`、`ConcurrencyReliabilityTest` 覆盖选路与并发）。**限制**：MusicBrainz 默认关闭；真实 AudD 候选触发的端到端补全未验证。

### C. 歌词处理：歌曲信息 → LRCLIB → 候选校验 → LRC 解析 → 时间轴 → 翻译/音译 → 播放器同步

`lyrics/LyricsService` → `ProviderManager.fetchLyrics()` → `provider/lrclib/LrclibLyricsProvider.fetch()`：

- `matches()` 三重校验：`MetadataText.sameTitle()`、艺人 `artistMatches()`（归一后包含关系）、时长 `DURATION_TOLERANCE_MS = 5_000`；
- `score()`：专辑归一匹配 +3、时长差 ≤1s +2 / ≤5s +1、有 `syncedLyrics` +1，按分降序挑第一个可解析候选；
- `lyrics/LrcParser.parse()` 支持 `[mm:ss]` / `[mm:ss.xx]` / `[mm:ss.xxx]`，多时间戳展开、稳定排序、`(startMs,text)` 去重、行号重排；`lyrics/LyricsConsistencyService` 保证 `plain_text` 与 `lyric_line` 跨表一致性（同事务先写后校验，失败回滚）。
- `lyrics/LyricsVariantService.translate()/transliterate()`：按 `logicalLines(original)` 逐行请求，校验译文行数必须等于原文行数、拒绝 Mock 结果作正式译文，`buildLines()` 把译文/音译重新绑定到原 `lineNo/startMs`，`LyricsStore.saveVariant()` 以 `source_lyrics_id` 关联；同语言返回 `SAME_LANGUAGE`；失败明确返回 `ARGOS_NOT_INSTALLED`、`API_KEY_MISSING`、`TRANSLITERATION_UNSUPPORTED` 等。
- 桌面端 `electron/player-store.ts`（`publishPlayerProgress` / `subscribePlayerProgress` / `resolveTimelinePositionMs` / `requestPlayerToggle` / `requestPlayerSeek`）+ `src/components/PlayerBar.tsx` + `src/components/LyricsViewer.tsx` 形成真实进度联动。

**真实证据**：`D:/mb-accept-verify/result-lyrics.json`（Yesterday 20 行，时间轴随播放推进、点击歌词行 seek 50s、拖动到 60s）、`result-transliteration.json`（晴天 39 行拼音）、`evidence/m8/m8-e2e-real-lrclib-report.json`（真实 lrclib.net）。**限制**：跨语言翻译只有桩/自动化测试，Argos 模型缺失；英文歌词按设计不支持音译。

### D. 音乐获取：曲库歌曲 → 来源查询 → 许可/格式校验 → 下载任务 → 本地文件关联

`download/RecordingSourceService.sources()` → `ProviderManager.searchDownloadSources()` → `provider/archive/ArchiveOrgDownloadProvider.search()`：只接受 `/licenses/` 或 `/publicdomain/` 的许可 URL（`licenseLabel()` 生成 CC/CC0 标签）、排除 `SOURCE_ACCESS_RESTRICTED`、按 `formatRank()` 排序，返回 `DownloadSourceDescriptor`（含 license / licenseUrl / pageUrl / mimeType / sizeBytes）。`download/DownloadTaskService.create()/beginStream()/transfer()` 支持进度、取消与失败回报，`HttpDownloadRemoteClient` 做大小上限与格式校验；桌面端 `electron/downloads.ts` + `local-music-policy.ts` 的 `inspectDownloadedFile()`（魔数嗅探 + 大小/时长）与 `local-music.ts` 把文件登记到本机索引。试听与完整下载是**不同能力**：`PreviewCompliance.streamingAllowed()` 默认 false，未确认条款时一律返回 `TERMS_UNVERIFIED`。

**证据**：`evidence/m8/m8-e2e-real-itunes-report.json` 中「桌面端创建并启动下载任务 / 下载完成并保存到本地目录 / 后端任务状态已完成」为真实桌面端 + 桩来源；`evidence/m2/preview-range-headers.txt` 为真实试听 Range 证据。**限制**：真实 archive.org 来源查询在隔离验收中网络超时；在线试听合规开关默认关闭。

### E. AI 原创歌词：用户输入 → AI Provider → 原创草稿 → 编辑与保存

`web/lyricsdraft/LyricsDraftController` → `lyricsdraft/LyricsDraftService.generate()` → `ProviderManager.generateLyricsDraftFrom("openai-compatible", ...)` → `provider/openai/OpenAiCompatibleLyricsProvider.generate()`。系统提示明确禁止还原/仿写已有受版权保护歌词、禁止输出 LRC 时间戳；输出以 `AI_DRAFT` 独立保存，不写 `lyrics`/`lyric_line`，不进时间轴。`list/get/update/delete` 提供草稿管理。默认关闭，必须由用户在设置中主动启用。

**证据**：`evidence/m8/*` 中「AI 歌词生成默认关闭时后端拒绝 / 用户主动启用并生成 AI_DRAFT / 编辑 / 删除 / 不影响原始歌词与变体」均为**本地桩模型服务**；`D:/mb-accept-verify/result-settings.json` 证明配置持久化与密钥不回显。**限制**：真实云端模型需用户凭据，本阶段禁止调用计费服务。

## 4. 自主技术增量（逐项：问题 / 简单实现不足 / 本实现 / 代码 / 证据 / 限制）

1. **多 Provider 统一管理与可替换机制**
   - 问题：多个异构服务商的鉴权、限流、错误码、返回结构都不同；逐个 `if (provider == ...)` 会让业务与厂商耦合。
   - 简单实现不足：直接 `RestClient` 调 API，失败就抛错，无法降级与计量。
   - 实现：`MusicProvider` + 8 个能力接口 + `ProviderRegistry` 注入注册/优先级选路 + `ProviderManager.execute()` 统一封装缓存、单飞、预算、限流、熔断、重试、降级、成本估算、调用日志。
   - 代码：`provider/MusicProvider.java`、`registry/ProviderRegistry.java`、`manager/ProviderManager.java`、`manager/ProviderTask.java`、`common/RequestContext.java`。
   - 证据：`V2__provider_call_log.sql` 表结构；`SettingsService`/`ProviderAdminService` 的 14 个 Provider 状态；`D:/mb-accept-verify/result-settings.json`（开关持久化）。
   - 限制：`acoustid`/`acrcloud` 只有配置占位；治理策略为进程内实现，不是分布式服务网格。
2. **多源资料补全与候选仲裁**
   - 实现与证据见 §3-B；代码 `metadata/fusion/MetadataFusionService.java`、`recognition/CandidateEnrichService.java`。限制：MusicBrainz 默认关闭，真实 AudD 候选触发的融合未端到端验证。
3. **歌词候选评分、LRC 时间轴与真实播放器同步、三语逐行关联**
   - 实现与证据见 §3-C；代码 `provider/lrclib/LrclibLyricsProvider.java`、`lyrics/LrcParser.java`、`lyrics/LyricsVariantService.java`、`electron/player-store.ts`。限制：跨语言翻译需模型/凭据。
4. **服务限流、熔断、仲裁与配置管理**
   - 实现见 §2.3–2.4；代码 `provider/{ratelimit,circuit,cache,observability}/`、`config/ProviderProperties.java`、`settings/SettingsService.java`、`provider/admin/ProviderAdminService.java`。证据：`application.yml` 的 `policy` 常量、`V2__provider_call_log.sql`、`result-settings.json`。限制：无生产流量下的大规模压测数据，**不得编造性能数字**；已有 `ConcurrencyReliabilityTest` 等单元/并发测试。
5. **下载来源许可与格式校验、试听合规门禁**
   - 代码 `provider/archive/ArchiveOrgDownloadProvider.java`、`download/*`、`preview/PreviewCompliance.java`、`electron/local-music-policy.ts`；证据 `evidence/m8/*`、`evidence/m2/preview-range-headers.txt`。限制：真实 archive.org 不可达/超时。
6. **扩展与桌面端安全协作、路径与密钥隔离**
   - 问题：网页来源不可信、本机路径不应上传、Key 不能进前端。
   - 实现：`AuthFilter` 对 `/api/v1/extension/**` 校验扩展 Origin + `X-MusicBridge-Extension-Token`；`ExtensionPairingService` 只在本地 `app_setting` 持久化令牌；本地自动登录仅回环地址；`LocalImportService` 只接收元数据不接收路径，路径仅存 `local-music.json`；`SettingsService` 的 SettingsView 只回 `apiKeyConfigured` 布尔值。
   - 证据：`D:/mb-accept-verify/result-extension.json`（401/403、令牌默认遮蔽）、`result-library.json`（路径只在本地索引）、`result-settings.json`（API 无 `apiKey` 字段）。
   - 限制：本机单机信任模型，未做多用户远程鉴权（`57cc788` 已刻意移除登录体系）。

## 5. 技术难点及解决方案（可答辩复述）

| 难点 | 解决方式 | 代码 |
|---|---|---|
| 多服务商错误语义不一致导致降级乱套 | `ProviderException` + `ProviderErrorCode` 归一；`handleFailure()` 按错误码决定停用/冷却/熔断；`shouldSwitch()` 限定可降级场景 | `provider/error/*`、`ProviderManager` |
| 计费/限流风险 | 单任务预算 `RequestContext.Budget`、令牌桶本地限流、`SingleFlight` 防击穿、主动探测白名单 + 10 分钟缓存、`cost-per-unit` 估算与调用日志 | `manager/*`、`ratelimit/*`、`observability/*`、`V2` |
| 多源元数据冲突甚至张冠李戴 | 纯函数 S1/S2/S3 判定、ISRC 冲突直接 UNMATCHED、字段级优先级与 provenance | `metadata/fusion/MetadataFusionService.java` |
| 歌词与译文/音译行错位 | LRC 规范化 + 行数一致性校验 + 按 `lineNo/startMs` 重建变体 + 跨表一致性事务 | `lyrics/LrcParser.java`、`LyricsVariantService.java`、`LyricsConsistencyService.java` |
| 播放器与歌词时间轴各自计时 | 主进程 `player-store` 作为单一进度源，歌词页订阅并反向 `requestPlayerToggle/Seek` | `electron/player-store.ts`、`src/components/{PlayerBar,LyricsViewer}.tsx` |
| 网页来源伪造与本地文件泄露 | 扩展令牌 + Origin 白名单、后端只监听 127.0.0.1、路径不出本机、Key 只写不读 | `AuthFilter.java`、`ExtensionPairingService.java`、`local-music.ts` |
| 崩溃/退出后资源与孤儿进程 | `requestQuit` 统一退出清理、后端进程树追踪、下载任务中止、识别任务恢复 | `electron/main.ts`、`backend.ts`、`downloads.ts`、`recognition/RecognitionRecovery.java` |

## 6. 结论与风险提示

- **SOA 特征的落点**：能力接口 + 注册表 + 统一编排治理 + 跨 Electron/后端/扩展/数据库的服务组合 + 统一错误与调用日志；不是微服务部署。
- **最大证据风险**：核心「视频背景音乐识别」链路的真实 AudD 与 Windows Loopback 未端到端验证；跨语言翻译、云端 AI、真实 Archive.org 下载来源也缺凭据或可达性。答辩必须把这些标为「待真实凭据验证」，不能把 `evidence/m8/*` 的 stub-pass 说成真实第三方服务验收。
- **可证明的强项**：治理层代码量大且规则具体；多源融合、歌词候选评分与逐行关联、合规门禁与安全边界是明确自研逻辑；本地闭环（导入/播放/曲库/歌词/扩展/设置）有 51/53 项隔离真机检查与 654+129+5 项自动化测试支撑。
