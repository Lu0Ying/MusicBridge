# M2 任务拆解（实施用 · 2026-12-21）

> 文档性质：**只写文档，未修改任何代码、迁移、既有契约与规划文件**。
> 代码基线：`master` @ `a3a003d`（M1 缺陷修复已推送）。
> 上游依据：[`M2_API_CONTRACT.md`](M2_API_CONTRACT.md)、[`M2_IMPLEMENTATION_PLAN.md`](M2_IMPLEMENTATION_PLAN.md)、[`MVP_IMPLEMENTATION_PLAN.md`](MVP_IMPLEMENTATION_PLAN.md)。
> 配套测试方案：[`M2_TEST_PLAN.md`](M2_TEST_PLAN.md)。
> 证据等级沿用既有约定：**L1 = 本次真实外部请求/真实进程**；**L2 = 自动化测试（单元或接口）**；**L3 = 设计推演或模拟数据**。L3 不作为可用性依据。

---

## 一、基线与前提

### 1.1 基线

| 项 | 值 |
| --- | --- |
| 代码基线 | `a3a003d`（`fix(desktop): 采集授权 scope 改用 CAPTURE_LOOPBACK，识别轮询改 90 秒退避并区分识别终态`） |
| 后端 | `musicbridge-backend`，Spring Boot 模块化单体，MySQL 8.4 |
| 桌面端 | `musicbridge-desktop`，Electron 33 + React 18 + TypeScript |
| 数据库迁移 | `V1`–`V7`，**M2 不新增迁移** |

### 1.2 M1 已验收前提（本批不再改动）

| 事实 | 证据 | 等级 |
| --- | --- | --- |
| 采集授权使用 `scope=CAPTURE_LOOPBACK`，手动导入仍 `RAW_AUDIO` | `electron/clips.ts`（`createConsent(retentionDays, purpose, scope)`）、`electron/capture/consent.ts`；测试 `tests/capture.test.cjs` 中「采集授权使用 CAPTURE_LOOPBACK，手动导入仍为 RAW_AUDIO」 | L2 |
| 轮询 1 s 起步、3 s 封顶退避、90 s deadline 截止 | `electron/recognition-policy.ts`（`POLL_DEADLINE_MS`、`POLL_START_INTERVAL_MS`、`nextPollIntervalMs`、`isPollDeadlineReached`） | L2 |
| `DONE` 只表示"片段已提交"，识别终态独立 | `electron/capture/controller.ts` 状态机注释与 `captureStateForRecognition` | L2 |
| 桌面端测试 24 项通过 | 本批实际执行 `npm test`：`tests 24 / pass 24 / fail 0`（2026-12-21） | L1（本机真实执行） |
| 后端测试 285 项 | 本批实际执行 `.\mvnw.cmd -B test`：`Tests run: 285, Failures: 0, Errors: 0, Skipped: 31`（跳过的是 `MB_RUN_MYSQL_IT=true` 才启用的 MySQL 集成用例） | L1（本机真实执行） |

**约束**：M1 的采集状态机（`electron/capture/*`）、授权（`electron/capture/consent.ts`、`electron/clips.ts`）与轮询策略（`electron/recognition-policy.ts`）**本批不改**。M2 唯一可能触及的 M1 文件是 `electron/main.ts` 的依赖装配段（新增试听控制器与两处"停止试听"调用），不改既有采集行为；见 §9 待确认项 D2。

---

## 二、M2 范围

### 2.1 做

| 能力 | 落位 |
| --- | --- |
| 元数据补全（MusicBrainz 为主，iTunes 为辅助） | 后端 `POST /api/v1/recognitions/{recognitionId}/candidates/{candidateId}/enrich` |
| 字段级来源、可信度、冲突记录 | 同一响应体 `provenance` / `conflicts` / `matchStatus`，**不落库** |
| 专辑封面（iTunes 优先，CAA 可选，均不可用则 404 交桌面端占位） | 后端 `GET .../cover?size=250\|500` |
| 试听资源仲裁与流式代理（iTunes 已验证；Deezer 视为可选且当前不实现） | 后端 `GET .../preview`、`GET .../preview/stream` |
| 轻量悬浮面板展示：结果卡补封面/发行信息、未匹配态、试听条与失败文案 | 桌面端 `src/panel/PanelApp.tsx`、`electron/*` 主进程 |

### 2.2 不做（写死，防蔓延）

收藏、歌单、历史、下载、歌词、翻译、音译、Provider 管理后台、打包、浏览器扩展、数据库迁移、`music_resource` 写库、封面转存/缓存服务、Deezer 适配器（见 R8）、`App.tsx` 大重构。

---

## 三、对既有契约的修订点（需标注，不得静默改）

以下为**实施时与既有文档结论不一致**之处。本批**未修改** `M2_API_CONTRACT.md` 与 `M2_IMPLEMENTATION_PLAN.md`，仅在此登记；建议在 M2-A 开工前由用户确认后另批修订原文。

| # | 既有结论（出处） | 事实/需求 | 建议处理 | 影响 |
| --- | --- | --- | --- | --- |
| **R1** | 试听仲裁"Deezer 启用且可达 → 优先，否则 iTunes"（契约 §7 第 2–3 条）；`itunes` 默认 `enabled=false`（`application.yml:160-165`） | Deezer 本机不可达、条款未核实（实施计划 §2.5）；iTunes 是唯一已验证可用的试听源（实施计划 §2.3 #14/#15） | 仲裁顺序改为 **iTunes（TW→HK→US）为主**；Deezer 仅在显式启用且探测可达时参与。仓库默认仍 `itunes.enabled=false`，开发/验收用环境变量显式开启，避开"默认合规"争议 | 契约 §7、§4.2 的 `source` 取值与文案；不改变响应结构 |
| **R2** | 封面路径"MB `cover-art-archive` 预判 → CAA → iTunes → 404"（实施计划 §六 M2-B）；契约示例 `source=MUSICBRAINZ`（§3.3） | CAA 实际 307 跳 `archive.org`，本机全超时（实施计划 §2.2 #8–#11）；iTunes 封面 600×600 实测可取（§2.3 #16） | 封面顺序改为 **iTunes 优先** → CAA（仅当 MB `artwork=true` 且真实可达）→ 404 `COVER_NOT_FOUND`。`cover.source` 取值新增 `ITUNES` | 契约 §3.3、§六 6.2 与 §十 错误码表的示例与枚举 |
| **R3** | "封面/试听引用用既有 `music_resource` 承载，能复用"（契约 §8、实施计划 §五） | `music_resource.recording_id` 为 `NOT NULL` 且有外键指向 `recording`（`V1__core_schema.sql:85-103`）；M2 工作在**未确认候选**上，此时没有 `recording` 行，无法合法写入 | **M2 不写 `music_resource`**：试听引用只放进程内 15 min TTL（与描述符一致），封面不记录引用行。写库留到"确认入库后"的后续批次；若坚持落库需单独授权放宽约束（DDL 不在 M2） | 契约 §7 第 1 条"复用未过期 `music_resource`"在 M2 走不到，需改写为"进程内引用" |
| **R4** | S1"候选带 `externalIds.MBID` → MB 直查"（契约 §6.1） | AudD 适配器只产出 `ITUNES_ID` / `SPOTIFY_ID` / `DEEZER_ID` / `ISRC`，**不含 MBID**（`provider/audd/AuddRecognitionProvider.java:252-259`） | S1 实际以 **ISRC 直查**为主（`recording?query=isrc:`）；MBID 分支保留但当前无数据来源，不得假设存在 | 契约 §6.1 与 §6.3 第 1 步的措辞与实现顺序 |
| **R5** | iTunes `previewUrl` 的可用性证据来自 `HEAD` 200（实施计划 §2.3 #15） | `HEAD 200` 只证明端点存在，不证明可播放/可分段/Electron 能解码 | L1 证据降级为"HTTP 可达"；**M2-C 必须以 `GET` + `Range` + Electron 实际播放复核**，验收记录写明方法、状态码、字节数 | 实施计划 §2.3 结论强度；测试方案 E 层强制项 |
| **R6** | 桌面端对齐点只列"试听失败文案"与 IPC（契约 §9） | 用户新增硬要求：开始采集、隐藏面板、切换歌曲必须暂停并释放试听 | 契约 §9 增补"试听生命周期"对齐点；接线落在 `electron/main.ts` 装配段与面板 UI | 桌面端实现范围（M2-C3/M2-D2） |
| **R7** | 响应 `cached` 表示"命中后端 10 min TTL 缓存"（契约 §3.3） | `ProviderManager.lookupMetadata` 已带 Caffeine `METADATA` 缓存与 single-flight（`provider/manager/ProviderManager.java:149-159`） | 不新增第二层响应缓存：`cached` 反映 Provider 缓存命中，避免"两层缓存各自过期"造成的语义歧义 | 契约 §3.3 `cached` 的定义细化 |
| **R8** | "Deezer 在 `ProviderRegistry` 中启用"（契约 §7） | 仓库**当前没有 `deezer` 配置条目**（`application.yml` 的 `entries` 只有 mock-*、audd、acoustid、acrcloud、musicbrainz、itunes、lrclib 等；全仓 `deezer` 仅出现在 AudD 请求参数与 `DEEZER_ID` 映射） | M2 **不实现 Deezer 适配器**，仅保留 `reason=PROVIDER_UNREACHABLE` 语义与文案。若后续要接入，需新增配置条目 + 适配器 + 条款核实，单独立项 | 契约 §7、§4.2 的 `source`/`reason` 示例 |

> 结论：R1、R2、R4、R8 直接改变实现路径；R3 改变"是否落库"；R5 改变证据强度；R6、R7 是补充。**未确认前按本文档建议实现，并在代码注释中引用 R 编号。**

---

## 四、批次总览

| 批次 | 目标 | 端 | 依赖 | 真实外部调用 | 证据等级 |
| --- | --- | --- | --- | --- | --- |
| **M2-A1** | MusicBrainz / iTunes 元数据适配器落地并接入统一治理 | 后端 | 无 | 有（2 次，验收用） | L1+L2 |
| **M2-A2** | 元数据融合服务（S1/S2/S3、字段仲裁、冲突、provenance） | 后端 | A1 | 无（用 fixture） | L2 |
| **M2-A3** | `enrich` 端点与校验链、错误码、缓存语义 | 后端 | A2 | 有（复用 A1 验收） | L1+L2 |
| **M2-B1** | 封面候选判定与代理端点（iTunes 优先，CAA 可选，404 兜底） | 后端 | A3 | 有（1 次） | L1+L2 |
| **M2-B2** | 封面展示与授权约束（占位图、来源标注、禁缓存） | 桌面端 | B1、D1 | 无 | L1（真机） |
| **M2-C1** | `ProviderCapability.PREVIEW`、试听仲裁与描述符 | 后端 | A3 | 有（1 次 GET） | L1+L2 |
| **M2-C2** | 试听流代理（Range/上限/并发/超时/不落盘） | 后端 | C1 | 有（复用 C1） | L1+L2 |
| **M2-C3** | 桌面端 `app://` 协议、播放与资源释放 | 桌面端 | C2、D1 | 有（真机播放） | L1（真机） |
| **M2-D1** | 面板结果卡：封面、发行信息、未匹配态、试听条与文案 | 桌面端 | A3、B1、C1 | 无 | L1（真机） |
| **M2-D2** | 生命周期接入与端到端验收（采集开始/隐藏/切换暂停并释放） | 两端 | B2、C3、D1 | 有（端到端 1 轮） | L1（真机） |

---

## 五、批次详情

### M2-A1 元数据适配器

**范围**

- 新增 `provider/musicbrainz/MusicBrainzApiClient.java`（窄接口）+ `RestClientMusicBrainzApiClient.java`（`RestClient.Builder` 注入，写死可识别 `User-Agent`；不做重试、不写日志，重试与限流交给 `ProviderManager`）。
- 新增 `provider/musicbrainz/MusicBrainzMetadataProvider.java`（`id()="musicbrainz"`，`capability()=METADATA`，实现 `MetadataProvider#lookup`）。
- 新增 `provider/itunes/ItunesApiClient.java` + `RestClientItunesApiClient.java` + `ItunesMetadataProvider.java`（`id()="itunes"`）。
- 配置：`application.yml` 已有 `musicbrainz`（`base-url: ${MUSICBRAINZ_BASE_URL:...}`）与 `itunes`（`priority: 200`、`requests-per-second: 0.3`，**无 `base-url`**）。仅补 `itunes.base-url: ${ITUNES_BASE_URL:https://itunes.apple.com}`，便于测试指向本地桩；**无 DDL、无新能力枚举**。
- 注册方式：`ProviderRegistry` 通过构造注入 `List<MusicProvider>` 自动收集，无需改注册表；`guardMockProviders` 逻辑不变。

**关键约束**

- 适配器只做"HTTP 响应 → `MetadataRecord`"的规范化映射，禁止在适配器内做降级与记账（既有 `AuddRecognitionProvider` 同构）。
- `MetadataRecord` 已有字段足够承载：`RecordingDTO.externalIds` 放 ISRC，`coverUrls` 放 iTunes `artworkUrl` 升尺寸后的地址（`provider/dto/MetadataRecord.java`、`RecordingDTO.java`）。
- 适配器不得把第三方原始响应写入日志或数据库。

**验收点**

1. U：MB `recording` + `releases` JSON → `MetadataRecord`（艺人、时长、`releaseDate`、`externalIds.ISRC`、`coverUrls` 为空）。
2. U：iTunes `results[0]` → `MetadataRecord`（`trackName`、`artistName`、`collectionName`、`releaseDate`、`trackTimeMillis`、`artworkUrl100` 升 600）。
3. S：`MockRestServiceServer`（先例 `RestClientAuddApiClientTest`）断言请求 URL、`User-Agent`、`country` 顺序；上游 503 → `ProviderException(TEMPORARY_UNAVAILABLE)`；iTunes `resultCount=0` → `hasMatch()==false`。
4. S：配置绑定测试确认 `itunes`/`musicbrainz` 默认 `enabled=false`，环境变量开启后生效。
5. R：真实 MB 直查 1 次、真实 iTunes TW 1 次（记录时间、状态码、字节数，更新验收记录）。
6. 回归：后端全量测试通过，数量不低于基线。

**不做**：不写库、不下载封面、不做重试/限流策略、不实现 Deezer。

---

### M2-A2 元数据融合服务

**范围**

- 新增 `metadata/fusion/MetadataFusionService.java`、`FusionRequest.java`、`FusionResult.java`（含 `matchStatus`、`confidence`、`metadata`、`provenance`、`conflicts`）。
- 规则实现（契约 §6，按 R4 调整）：

| 级别 | 判定 | 输出 |
| --- | --- | --- |
| S1 | 候选 `externalIds.ISRC` 直查 MB 命中；或 `externalIds.MBID` 存在且直查命中 | `MATCHED`，`confidence=0.95` |
| S2 | 无标识符时：标题规范化（去空格/全半角/大小写）相等 **且** 艺人有交集 **且** `|Δduration| ≤ 5 s` | `PARTIAL`，`confidence=0.75` |
| S3 | 以上不成立 | `UNMATCHED`，`confidence=null`，`metadata` 回填候选原值，`provenance` 全 `RECOGNITION_CANDIDATE`，`cover.available=false` |

- 字段仲裁按契约 §6.2：`title`/`artists`/`album` → MB > iTunes > 候选；`releaseDate` → MB 最早发行 > iTunes；`durationMs` → 候选优先；`isrc`、`recordingMbid`、`releaseMbid` 仅 MB，缺失即 `null`。
- 非空不覆盖、冲突必记（`field`/`chosen`/`rejected`/`source`/`reason`）；`UNMATCHED` 不得把候选值伪装为已核实。
- 关键反例必须由 S2 挡住：MB 检索 `晴天` 的 top hit 是陈松伶（score=100），艺人校验不通过即 `UNMATCHED`。

**关键约束**

- 纯函数式：输入"候选 + 若干 `MetadataRecord`"，输出响应体 DTO；不发起外部调用、不读数据库。
- 不做可配置权重、不做规则引擎、不引入模板化评分。

**验收点**

1. U：S1/S2/S3 各至少 3 例（含 ISRC 命中、繁体专辑名差异、无专辑候选）。
2. U：错艺人反例（陈松伶 fixture）→ `UNMATCHED` 且 `provenance` 全候选来源。
3. U：空值不覆盖（MB `album=null` 时保留 iTunes/候选值）；冲突写入 `conflicts[]` 且 `chosen` 来自高优先级源。
4. U：`durationMs` 候选优先；`isrc`/MBID 不推算、不伪造。
5. S：以真实响应样本做 fixture（新增 `src/test/resources/fixtures/`，脱敏、无密钥、无个人路径）。

**不做**：不落库、不翻译、不音译、不合并多源音频。

---

### M2-A3 `enrich` 端点

**范围**

- 新增 `web/recognitions/CandidateEnrichController.java`（JSON）与响应 DTO（`EnrichResponse`）。
  - **理由（代码事实）**：`RecognitionController` 类级声明 `produces = MediaType.APPLICATION_JSON_VALUE`（`web/recognitions/RecognitionController.java:32`），二进制/流端点无法复用该类，须独立控制器。
- 新增 `recognition/CandidateEnrichService.java`：校验链 + 组装融合请求 + 调用 `ProviderManager.lookupMetadata`。
- 校验顺序（契约 §3.2）：401（`AuthFilter` 自动覆盖，`security/AuthFilter.java:40-49` 白名单不含新端点）→ 400 `VALIDATION_FAILED`（路径参数非 UUID）→ 404 `NOT_FOUND`（任务不存在/跨用户，`RecognitionRepository.findByIdAndUserId`）→ 409 `CONFLICT`/`TASK_NOT_SUCCEEDED` → 404（候选不属于该任务）→ 503 `METADATA_UNAVAILABLE`。
- 错误映射：在 `web/ApiExceptionHandler.java` 增加 `METADATA_UNAVAILABLE`(503, `retryable`) 与 `TASK_NOT_SUCCEEDED`(409)，复用 `ApiError(code,message,provider)` 结构。
- 缓存：按 R7，`cached` 取自 `ProviderManager` 的 `METADATA` 缓存命中，不新增第二层缓存。

**关键约束**

- 不写任何表（R3）；不修改 `/clips`、`/recognitions` 既有响应语义。
- 补全失败（上游全挂）返回 503 + `retryable`，**不返回** `UNMATCHED`（两者语义不同）。
- 单候选最多 3 次外部请求；不做批量预取。

**验收点**

1. S（MockMvc）：401 / 400 / 404 跨用户 / 409 非终态 / 503 无可用 Provider / 200 正常。
2. S：`UNMATCHED` 响应 `metadata` 为候选原值且 `provenance` 全候选；无 `music_resource` 写入（断言表行数不变，需 MySQL IT 或仓储替身）。
3. S：同一候选 30 s 内重复请求且上游 503 → 429 `RATE_LIMITED`（契约 §3.4）。
4. R：真实识别链路之后对同一候选补全，抓取响应留档（脱敏）。
5. 回归：既有 `/recognitions` 全量测试无变化。

**不做**：不做 `refresh` 参数、不做通用搜索端点、不做字段持久化。

---

### M2-B1 封面候选与代理端点

**范围**

- 新增 `web/recognitions/CandidateCoverController.java`（二进制）+ `media/CoverService.java`。
- 来源顺序（R2）：**iTunes `artworkUrl100` 升 `250`/`500`** → 若 MB 返回 `cover-art-archive.artwork=true` 再请求 CAA（307 后跟随时受超时约束）→ 都不可用返回 404 `COVER_NOT_FOUND`。
- 响应约束：`Content-Type` 白名单 `image/jpeg`、`image/png`；`Cache-Control: no-store`；`Content-Length` 为上游长度；单次上限 2 MiB；`X-Cover-Source: ITUNES|CAA`；不落盘、不转存、不做缩略图生成。
- 超时：建连 5 s、读 10 s；上游非 2xx → 502 `COVER_UPSTREAM_FAILED`。

**验收点**

1. S：`artwork=false` 时不发起 CAA 请求（断言请求计数）。
2. S：CAA 307 后超时 → 502，且**不**写任何本地文件。
3. S：404 分支返回 `COVER_NOT_FOUND`；`size` 非白名单 → 400。
4. S：非图片 `Content-Type` 被拒绝（502/415，取其一并在契约记录）。
5. R：iTunes 真实取一张 500×500（记录字节数）。
6. E：桌面端显示；无封面 → 占位图。

**不做**：不做封面缓存/转存系统；不生成或修改图片。

---

### M2-B2 封面展示与授权约束

**范围**

- 桌面端：主进程用 `net.fetch` 取后端 `cover` 端点（注入 Bearer），把字节交给 Renderer 作为 `Blob`/`data` 一次性展示；**不写入磁盘、不写入配置、不进入 HTTP 持久缓存**。
- 无封面时使用打包内置占位图（`src/panel/` 静态资源），并标注"封面：未提供"。
- 有封面时标注来源（iTunes / CAA），不做"已核实"暗示。

**验收点**

1. E：有封面显示，来源标注正确；断网显示占位图，不出现破图。
2. E：`userData` 与临时目录在打开/关闭封面前后无新增文件（记录目录快照对比）。
3. 代码检索：封面路径无 `writeFile` / 无 `fs` 写入调用。

**不做**：不做本地封面库、不做离线缓存、不做 REMOTE URL 直连。

---

### M2-C1 试听能力与仲裁

**范围**

- `provider/ProviderCapability.java` 新增 `PREVIEW`（实施前重新全仓核查引用，确认无 exhaustive `switch`；既有 12 处均为返回/传参）。
- 新增 `provider/preview/PreviewProvider.java`（`MusicProvider` 子接口 + `PreviewDescriptor describe(PreviewQuery, RequestContext)`）、`PreviewQuery`、`PreviewDescriptor`。
- 新增 `provider/itunes/ItunesPreviewProvider.java`：复用 iTunes `search`（`entity=song`）拿 `previewUrl`、`trackTimeMillis`；地区顺序 `TW → HK → US`，记录实际 `region`。
- 新增 `preview/PreviewService.java`：仲裁 + 15 min 进程内描述符缓存（R3：不落库）；`downloadAllowed` 恒 `false`；`license=STREAMING_PREVIEW_ONLY`。
- 新增 `web/recognitions/CandidatePreviewController.java`：`GET .../preview`。

**关键约束**

- **Deezer 不实现**（R8）。响应仍保留 `PROVIDER_UNREACHABLE` 语义，供未来接入。
- 可用性判定**不得使用 `HEAD`**（R5）：以 `GET` 首字节可达 + 已知 `Content-Type`/长度为准。
- 无试听属正常业务结果：200 + `available=false` + `reason`，不用 4xx/5xx 表达。
- `reason` 枚举仅限契约 §4.2 五项；桌面端只按 `reason` 映射中文，不解析 `detail`。

**验收点**

1. U：仲裁分支（有引用复用、TW 命中、TW 空→HK→US、全部失败）。
2. S：iTunes 空 `previewUrl` → `available=false` + `NO_PREVIEW_FOUND`；上游超时 → `PROVIDER_UNREACHABLE` + `retryable=true`。
3. R：iTunes 真实 `GET`（非 HEAD）拿到 30 s 片段，记录状态码、`Content-Type`、字节数。
4. S：响应体不含任何第三方域名（断言 `streamUrl` 以 `/api/v1/` 开头）。

**不做**：不做完整下载、不做多源拼接、不缓存音频、不新增配置条目（除 `itunes.base-url`）。

---

### M2-C2 试听流代理

**范围**

- `GET .../preview/stream`：Bearer 必需；`Range` 可选；`200`/`206`/`416`；`Content-Range` 正确；`Accept-Ranges: bytes`；`Cache-Control: no-store`；`Content-Disposition: inline`；`X-Preview-Source`；单次上限 2 MiB 超限 502；同用户并发 1 路（第 2 路 429 `PREVIEW_BUSY`）；建连 8 s / 读 20 s 超时 → 504 `PREVIEW_TIMEOUT`；描述符过期 → 410 `PREVIEW_EXPIRED`。
- 实现形态：`PreviewStreamService` 依赖窄接口 `PreviewUpstreamClient`（返回 `status` + headers + `InputStream`），服务端直接 `StreamingResponseBody` 转发；**无临时文件**。

**验收点**

1. S：Range `bytes=0-1023` → 206 且 `Content-Range: bytes 0-1023/total`。
2. S：越界 Range → 416 且 `Content-Range: bytes */total`。
3. S：上游 500 → 502；上游超时 → 504；描述符过期 → 410。
4. S：并发两路 → 第二路 429 `PREVIEW_BUSY`；第一路结束后可再次请求。
5. S：响应头断言 `no-store`、`inline`、`X-Preview-Source`；响应中无第三方 URL。
6. S：断言无临时文件（复制 `java.io.tmpdir` 前后对比），代码检索无写文件调用。
7. R：真实 iTunes 流完整读取 30 s 片段（记录字节数与结束状态）。

**不做**：不做转码、不做分片缓存、不做签名 URL、不做 CORS 放开。

---

### M2-C3 桌面端播放与释放

**范围**

- `electron/preview.ts`（新）：`PreviewController`
  - `describe()`：调后端 `.../preview`，缓存描述符到内存（含 `expiresAt`）。
  - `streamUrl()`：返回 `app://musicbridge-preview/{candidateId}`，**不返回后端 URL 或令牌**。
  - `stop()`：`AbortController.abort()` + 清理引用计数。
- `electron/main.ts`：注册 `protocol.handle('musicbridge-preview', ...)`（Electron 33 支持），`net.fetch` 注入 `Authorization` 与 `Range`，透传 `status`/`content-type`/`content-range`/`accept-ranges`，`body` 原样回传；不写缓存。
- `electron/preload.ts`：新增 `enrichCandidate`、`describePreview`、`getPreviewStreamUrl`、`stopPreview`、`getCover`（或封面复用 `api:request` 能力，按最小改动取舍）。
- `src/panel/PanelApp.tsx`：试听条（播放/停止、来源、30 秒提示、`reason` 文案），不使用第三方 URL。
- **释放时机（R6）**：开始采集前、面板隐藏（`electron/panel.ts` 的 `onHide` 回调）、切换候选/歌曲、窗口销毁、播放错误 → 一律 `stop()`。

**验收点**

1. U（`tests/preview.test.cjs` 新增）：描述符解析、过期自动重取一次、`stop()` 幂等、`streamUrl` 不含 token/第三方域名。
2. E：真实播放 30 s，记录 `currentTime` 增长与 `ended` 事件。
3. E：播放中触发采集 → 立即暂停并释放；隐藏面板 → 同上；切换候选 → 旧流断开、新流可播。
4. E：DevTools 中检索不到 Bearer 与第三方 URL；`window.musicbridge` 暴露的方法不含令牌参数。
5. E：播放前后 `userData` 与系统临时目录无新增音频文件。

**不做**：不做播放列表、不做进度持久化、不做后台继续播放。

---

### M2-D1 面板结果卡

**范围**

- `src/panel/PanelApp.tsx` + `panel.css`：结果卡展示歌名/艺人/专辑/发行年/封面/来源；`matchStatus=UNMATCHED` 显式显示"未匹配（仅识别结果，未核实）"；补全加载态不阻塞识别结果展示（先渲染识别结果，异步回填）。
- `reason` → 中文文案映射（契约 §4.2 五项），不展示 `detail`。
- 无封面 → 占位；无试听 → "去平台听"不可用时的空态说明（M6 前只显示"暂无试听"）。
- 不改 `src/components/*` 工作台既有功能；不重构 `App.tsx`（不在 M2 范围）。

**验收点**

1. E：真实识别结果 + 补全成功 → 卡片含封面、发行年、来源。
2. E：补全失败/无匹配 → 基础识别信息仍显示，状态明确，不伪造。
3. E：`reason` 五类文案互不混淆（用 stub 响应逐条触发）。
4. 类型与构建：`npm run typecheck`、`npm run build` 通过。

---

### M2-D2 生命周期接入与端到端验收

**范围**

- `electron/main.ts` 装配段：创建 `PreviewController`，并在 `capture:start` 之前与 `PanelController` 的 `onHide` 中调用 `preview.stop()`（**新增行，不改采集状态机**）。
- 端到端脚本（人工执行，按 `M2_TEST_PLAN.md` §6 执行）与证据归档到 `evidence/m2/`。
- 更新验收记录：真实调用次数、状态码、字节数、失败原因。

**验收点**

1. E：完整链路 呼出 → 采集 → 真实识别 → 补全 → 封面 → 试听 → 隐藏面板（全部释放）。
2. E：四种失败（断网、iTunes 无试听、无封面、补全无匹配）文案与降级正确。
3. E：`evidence/m2/` 含日志、截图、真实请求记录（无令牌、无个人绝对路径）。
4. 门禁：见 §七。

---

## 六、依赖与实施顺序

```
M2-A1 ──▶ M2-A2 ──▶ M2-A3 ──┬─▶ M2-B1 ──▶ M2-B2
                            ├─▶ M2-C1 ──▶ M2-C2 ──▶ M2-C3
                            └─▶ M2-D1 ──▶ M2-D2
```

- A2 是纯逻辑，可在 A1 未完成前用 fixture 先写（测试先行），但**不得**在 A1 未通过前宣称补全可用。
- B2/C3/D1 都需要 B1/C1 的响应字段，禁止先用假数据"看起来能用"。
- D2 最后执行，且必须在真实 Provider 下完成，不允许 Mock 结果冒充（Mock 仅 local/test 可注册，`ProviderRegistry.guardMockProviders`）。

---

## 七、出口门禁（每批都必须满足）

| 门禁 | 判定 |
| --- | --- |
| 后端测试 | `.\mvnw.cmd -B test` 全过，数量 **只增不减**（基线 285 项 / 0 失败 / 31 跳过，2026-12-21 实测） |
| MySQL 集成 | `MB_RUN_MYSQL_IT=true` 时相关用例通过（涉及"零写入"断言时必开） |
| 桌面端 | `npm run typecheck && npm test` 通过（基线 24 项，只增不减） |
| 构建 | `npm run build` 通过 |
| 迁移 | `db/migration` 文件数不变（M2 零迁移） |
| 数据边界 | `musicbridge` 旧库只读；验收库为 `musicbridge_mvp`；不写 `music_resource`（R3） |
| 安全 | 无令牌/密钥进入 Renderer、日志、响应体；`git diff` 无敏感信息与个人绝对路径 |
| 证据 | 每次真实外部调用有记录（时间、URL、状态码、字节数、结果） |

---

## 八、拟新增/修改文件清单（实施时以实际为准）

### 后端

| 类型 | 路径 |
| --- | --- |
| 新增 | `provider/musicbrainz/MusicBrainzApiClient.java`、`RestClientMusicBrainzApiClient.java`、`MusicBrainzMetadataProvider.java` |
| 新增 | `provider/itunes/ItunesApiClient.java`、`RestClientItunesApiClient.java`、`ItunesMetadataProvider.java`、`ItunesPreviewProvider.java` |
| 新增 | `provider/preview/PreviewProvider.java`、`PreviewQuery.java`、`PreviewDescriptor.java` |
| 新增 | `metadata/fusion/MetadataFusionService.java`、`FusionRequest.java`、`FusionResult.java` |
| 新增 | `recognition/CandidateEnrichService.java`、`CandidateMediaService.java`（试听/封面共用） |
| 新增 | `preview/PreviewService.java`、`PreviewStreamService.java`、`PreviewUpstreamClient.java` |
| 新增 | `web/recognitions/CandidateEnrichController.java`、`CandidateCoverController.java`、`CandidatePreviewController.java` 及响应 DTO |
| 修改 | `provider/ProviderCapability.java`（+`PREVIEW`）、`web/ApiExceptionHandler.java`（+错误码映射）、`src/main/resources/application.yml`（`itunes.base-url`） |
| 新增 | `src/test/resources/fixtures/*.json`（脱敏响应样本） |

### 桌面端

| 类型 | 路径 |
| --- | --- |
| 新增 | `electron/preview.ts`、`tests/preview.test.cjs` |
| 修改 | `electron/main.ts`（协议注册与装配）、`electron/preload.ts`（IPC 暴露）、`src/panel/PanelApp.tsx`、`src/panel/panel.css`、`src/types.ts` |
| 不改 | `electron/capture/*`、`electron/clips.ts`、`electron/recognition-policy.ts`（M1 已完成） |

---

## 九、风险与待确认项

| # | 事项 | 影响 | 处置 |
| --- | --- | --- | --- |
| D1 | `cached` 字段与 Provider 缓存的关系（R7） | 语义歧义 | 按 R7 实现；如用户要求独立 TTL，需另加响应级缓存并写清两层过期 |
| D2 | 是否允许在 `electron/main.ts` 装配段新增试听停止调用 | 触及 M1 文件 | 只新增接线、不改采集逻辑；若要求零改动，需改用面板 UI 层拦截（覆盖不到快捷键隐藏与撤销授权） |
| D3 | iTunes 默认是否启用 | 条款未核实 | 仓库默认 `false`；开发/验收用 `ITUNES_ENABLED=true` 环境变量显式开启；上线前人工核对条款 |
| D4 | 封面冲突时的取舍（iTunes vs CAA 画质/正确性） | 展示可信度 | 按 R2 以 iTunes 优先；CAA 仅在 MB 标记存在且可达时作为次选，记录 `X-Cover-Source` |
| D5 | `music_resource` 是否延后落库（R3） | 数据可用性 | M2 不写；确认入库后另批评估 |
| 风险 | MB search 503 | 补全偶发失败 | 重试 ≤2 次 + 1 s/3 s 退避；单候选 ≤3 次外部请求；禁止批量 |
| 风险 | 中文覆盖弱、Pseudo-Release 译名差异 | 专辑名可能为日文/罗马字 | 保留高优先级源原值 + `conflicts[]`，不自动翻译 |
| 风险 | 面板串行补全延迟（MB 1 req/s） | 呼出后 1–3 s 等待 | 先渲染识别结果、异步回填；不做阻塞式 loading |
| 风险 | 试听仅 30 s 且非完整曲目 | 用户误解可下载 | `downloadAllowed=false`、文案"30 秒试听片段"、不提供任何下载入口 |

> 本文件不修改 `M2_API_CONTRACT.md`、`M2_IMPLEMENTATION_PLAN.md`、`MVP_IMPLEMENTATION_PLAN.md` 的任何既有结论；R1–R8 为**待确认修订点**。
