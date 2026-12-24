# MusicBridge 项目进度记录

> 更新日期：2026-12-24
> 当前阶段：M8 已完成（浏览器扩展、桌面端联动、Windows 免安装包与 M1–M7 端到端验收）；最终验收记录见 `research/musicbridge-mvp/M8_ACCEPTANCE.md`

## 一、Phase 0 冻结状态

| 项目 | 状态 | 说明 |
| --- | --- | --- |
| 验收结果 | **61 / 61** | 逐项证据见 [`research/musicbridge-phase1/PHASE0_ACCEPTANCE.md`](research/musicbridge-phase1/PHASE0_ACCEPTANCE.md)；A-02 已于 Phase 1.3 批次二按五条实测通过 |
| 自动化测试 | **271 项全过** | `.\mvnw.cmd -B clean test`（`MB_RUN_MYSQL_IT=true`）：Tests run: 271, Failures: 0, Errors: 0, Skipped: 0 |
| Git 基线 | **`4b7c42e`** | 上一批契约文档冻结（音乐库只读端点最小契约）；本批实现与文档提交见最新 `git log` |
| 分支策略 | **`master`** | 保留 `master`，不改名为 `main`；upstream 为 `origin/master` |
| 远端 | `git@github.com:Lu0Ying/MusicBridge.git` | 已推送，`origin/master` 与本地 `master` 一致（0 领先 / 0 落后） |
| 数据库 | **MySQL 8.4.7** | 测试库 `musicbridge_test`；迁移脚本 `musicbridge-backend/src/main/resources/db/migration` |
| 迁移工具 | **Flyway 11.7.2** | 保留兼容性告警，后续回归（见下） |

### 冻结口径

- Phase 0 范围内不再新增业务端点与业务逻辑；如需变更，先重新打开验收清单并说明理由。
- Phase 0 交付的是工程骨架与质量基线，不包含 `/clips`、`/recognitions` 等 Phase 1 业务端点；其中 `/clips` 已在 Phase 1.2 实现（见二·补充），`/recognitions` 及其确认端点已在 Phase 1.3 批次一/二实现。
- 密码与密钥只走环境变量或未跟踪的本地配置，仓库内不保存真实凭据。

### 已知遗留与非缺陷说明

1. **未完成验收项：无**：A-02 已于 Phase 1.3 批次二按五条实测通过，Phase 0 验收 61/61。`provider_call_log` 持久化已完成（V6）：每次真实外部调用写一行，含 `task_id`/`outcome`/`call_count`，成本未知写 NULL；缓存命中与熔断跳过不落库，写失败只告警。真实 Provider 仍未接入（不注册、不付费、不使用真实 Key）；AudD 适配器已在 Phase 1.7 完成并通过假 HTTP 测试，但默认 `enabled=false`、未验证真实服务，接入前置条件、字段映射、配置项与验收清单见 [`research/musicbridge-phase1/PROVIDER_INTEGRATION_PLAN.md`](research/musicbridge-phase1/PROVIDER_INTEGRATION_PLAN.md)。
2. **Flyway 兼容性告警**：Flyway 11.7.2 对 MySQL 8.4.7 提示
   `Flyway upgrade recommended: MySQL 8.4 is newer than this version of Flyway and support has not been tested.`
   决策为保持 11.7.2、不升级、不通过降低日志级别掩盖告警；迁移、约束与升级前后数据对比均已实测通过，保留后续回归事项（升级 Flyway 时复跑完整迁移与集成测试）。
3. **`TempFragmentService` 已接入上传端点**：Phase 0 时它只是预留能力；Phase 1.2 已在 `ClipService` 中接入（`beginUpload`/`completeUpload`、撤销与过期清理），不再属于遗留项。
4. **jaudiotagger 日志打印绝对路径（已解决）**：第三方库曾以 INFO 打印片段文件绝对路径；已在 `application.yml` 设 `logging.level.org.jaudiotagger: WARN`。实测上传一条 WAV 片段后，日志无任何 `org.jaudiotagger` 行、无片段绝对路径（探测失败仍以 WARN/ERROR 报出）。

## 二、Phase 1 推进顺序与边界

原则：先打通“本机桌面端 ↔ 本机后端”的最小闭环，再补文件导入与片段管理，最后完成识曲闭环；第一版坚持**文件导入优先**，**系统音频采集留到 Phase 4**。

### Phase 1.1 Electron 最小桌面端

目标：形成一个可启动、可通信、可观测的最小桌面壳。

- Electron 工程骨架与开发/打包脚本
- 主窗口与基础页面（导入入口、识曲结果区、状态区）
- 与本机 Spring Boot 的通信：API Base URL 可配置（本地默认值 + 用户可改）
- 后端启停与健康检查（启动探测、失败提示、重试入口）
- 边界：不实现业务端点；不做音频采集；不做安装包签名与自动更新

### Phase 1.2 文件导入与片段管理

目标：完成“选文件 → 生成本地临时片段 → 授权校验 → 可上传/可清理”的链路。

- 文件选择与本地校验（类型、大小、可读性）
- 临时片段管理：创建、查询、过期与清理
- `/clips` 端点（新建片段、查询状态）——已实现
- 授权与临时文件生命周期衔接：上传前校验有效授权，撤销后停止新上传并清理片段
- **接入 `TempFragmentService`**：把已有清理能力挂到真实上传端点，覆盖在途上传与用户隔离——已接入
- 边界：不接真实识别 Provider；不做分片断点续传；不做云端存储
- 收口状态：契约与实现对齐；A-03/A-05 已按实测证据通过；A-02、A-04 均待 Phase 1.3（随四层实体端点与 `/recognitions` 一并补齐）

### Phase 1.3 识曲闭环

目标：完成“提交识别 → 结果展示 → 用户确认入库”的闭环。

- **契约状态：已冻结并实现**。全文见 [`research/musicbridge-phase1/RECOGNITIONS_CONTRACT.md`](research/musicbridge-phase1/RECOGNITIONS_CONTRACT.md)（冻结日期 2026-12-01，批次二实现后状态已更新）。
- 契约冻结范围：`POST /api/v1/recognitions`（异步创建）、`GET /api/v1/recognitions/{recognitionId}`（轮询）、`POST /api/v1/recognitions/{recognitionId}/confirm`（确认入库，本阶段后段与 A-02 同批实现）。
- 实现批次一（**已完成**）：任务端点（六状态机、进程内队列 worker=2/队列 100/单用户活跃 2、幂等三口径、60 s 总时限、每日清理与 24 h 保留）、`RECOGNIZED` 事件、V5 迁移（`recognition_task`/`recognition_candidate`）、Mock 隔离守卫（仅 local/test 允许启用 mock-*，优先级 999）与预算改读 `musicbridge.providers.policy.*`。
- 已知限制：指纹原文只在进程内暂存，进程重启后 `PENDING` 指纹任务置 `CANCELLED`，**不支持跨重启恢复**；`remote` 无真实 Provider 时提交返回 `503 PROVIDER_UNAVAILABLE`。
- 实现批次二（**已完成**）：`POST /api/v1/recognitions/{recognitionId}/confirm`（`SUCCEEDED` 校验、候选归属、跨用户 404、非成功态 409、幂等重复确认）、四层实体写入口（Work 占位 + Recording + `external_ref` + `user_library`）、`CONFIRMED`/`ADDED_TO_LIBRARY` 事件；只读端点 `GET /api/v1/library/recordings`（userId 只取自认证上下文、分页上限 100、按入库时间倒序、四层关联、缺失层为 `null` 不伪造，不加搜索/筛选/排序表达式/删除/编辑）。A-02 五条实测通过。
- 演示/联调环境（**已建立**）：独立库 `musicbridge_phase15`、端口 `18085`，与历史库 `musicbridge` 物理隔离且初始曲库为空；启动与环境重置方式见 [`research/musicbridge-phase1/DEMO_ENV.md`](research/musicbridge-phase1/DEMO_ENV.md)。历史 `local-user` 数据（含 `44c57fd8-edf0-4f0f-913c-f80abe1f144f`）原样保留，未做任何写操作。
- 确认幂等实测：同一候选连续确认 3 次均返回 200、`recordingId` 与 `confirmedAt` 一致；`recording`/`user_library` 各 1 行，`CONFIRMED`/`ADDED_TO_LIBRARY` 事件各 1 条。
- `provider_call_log` 持久化（V6，已实现）：成功/无匹配/失败/超时四类结果、任务 ID、耗时、调用次数与失败原因落表；`estimated_cost` 未知时为 NULL；每行对应一次真实外部调用，`SUM(call_count)` 与任务 `external_calls` 同口径；写入失败仅告警。运行期实测 Mock 成功路径写入 1 行（`task_id` 与任务一致）；失败/超时/切换路径由可注入假 Provider 测试覆盖。
- 真实 Provider 接入方案（**纯文档，未接入**）：AudD 主选、ACRCloud 备选；含前置条件与密钥规则、请求/响应字段映射、错误码与任务级错误码映射、超时重试建议、配置项清单、接入后验收清单（成功/无匹配/鉴权/429/超时/切换/成本/共存路由/密钥安全）与风险未知。全文见 [`research/musicbridge-phase1/PROVIDER_INTEGRATION_PLAN.md`](research/musicbridge-phase1/PROVIDER_INTEGRATION_PLAN.md)。
- Mock Provider 契约验证（与 Phase 0 的契约测试对齐）
- 结果展示（候选曲目、匹配信息、错误与重试提示）
- 状态区分：`RECOGNIZED`（已识别，本阶段写入）、`CONFIRMED`（用户已确认）、`ADDED_TO_LIBRARY`（已入库）
- 边界：不接真实 Provider；不做多 Provider 真实降级验证；不做系统音频采集；不提供用户取消端点

### Phase 1.7 AudD Provider 接入准备

目标：在不注册、不付费、不使用真实 API Key 的前提下，把 AudD 适配器、配置语义与验收证据准备好。

- **实现（默认停用）**：新增 `com.musicbridge.provider.audd` 包——`AuddRecognitionProvider`（只声明 `RAW_AUDIO`；超过 12 秒显式拒绝而非静默截断；401/402/403/429/400/404/5xx/无效 JSON/网络异常统一归一为 `ProviderErrorCode`，不穿透 HTTP 接口）、`RestClientAuddApiClient`（multipart 上传 `api_token`+`file`+`return`，不重试、不写日志、不含密钥）、`FileSystemAuddClipAudioSource`（按 userId 归属校验、只读 `STORED` 片段）。选路、预算、重试、切换、熔断与调用日志全部复用 `ProviderManager`，未新建 Router。
- **三个已知问题的实测结论**：① 优先级数值越小越先选，修复前 `acrcloud=90` 会抢在 `audd=100` 之前（测试 `lowerPriorityNumberIsSelectedFirstSoAcrcloud90WouldBeatAudd100`），已把 ACRCloud 调整为 110，并用 application.yml 真实绑定测试确认同开时 AudD 在前。② 成本语义：`ProviderSetting.costPerUnit` 缺省改为 `null` 表示未知，落库 `estimated_cost=NULL`；显式 `0` 才表示免费，AudD 沿用调研结论 `0.005`。③ 输入类型：`AUDIO_FINGERPRINT` 不满足能力匹配，不会路由到 AudD（测试 `fingerprintIsNeverRoutedToAudd`）。
- **安全边界**：`audd.enabled=false`；未配置 `AUDD_API_KEY` 时静态检查缺 `api-key` 并停用；测试全部注入假 HTTP 响应与假音频源，**未发生任何真实 AudD 调用**。
- **测试**：新增 27 项（适配器 15、选路/成本/日志 8、HTTP multipart 2、配置绑定 2），覆盖成功解析、无匹配、认证失败、429、超时切换、服务端错误、无效响应、输入类型、未配置 Token、成本 NULL、日志写失败降级、优先级顺序；HTTP 客户端用 `MockRestServiceServer` 验证 multipart 编码与 `Retry-After` 解析，不发真实请求。
- **仍需真实环境才能完成**：真实 Token 下的成功/无匹配/鉴权/限流/超时验收、真实曲库与中文流行曲识别率、实际计费口径与条款边界；见接入方案文档第 4、5 节。

### Phase 1.8 真实 AudD 联调前检查

目标：不调用真实 AudD、不注册、不付费，用可复现测试与数据快照确认接入前置条件。报告见 [`research/musicbridge-phase1/REAL_CALL_PRECHECK_REPORT.md`](research/musicbridge-phase1/REAL_CALL_PRECHECK_REPORT.md)。

- **八项结论全部有证据**：Token 缺失不选路、AudD(100) 先于 ACRCloud(110)、仅 `RAW_AUDIO`、预算叠加（单任务 5 次调用 / 2 次切换 / 单 Provider 最多 4 次尝试 / 熔断 3 次 60 秒）、超时落终态（`provider_unavailable` 或 `TIMEOUT`）、成本未知写 NULL、Mock 启动守卫、旧库《晴天》快照未变。
- **发现并记录一个不自洽点**：local/演示环境默认启用 Mock，AudD 无匹配会回落到 Mock，污染真实联调证据；联调前必须设置 `MUSICBRIDGE_PROVIDERS_ENTRIES_MOCK_RECOGNITION_ENABLED=false`。已由测试 `demoProfileMockFallbackWouldMaskRealNoMatch` 复现，并补入 `DEMO_ENV.md` 第 6 节。
- **重复计费口径**：每次物理尝试各写一行 `provider_call_log`（含 `retry_count`、`estimated_cost`），重试会重复计费，但受单任务 5 次总预算封顶；新增测试实测 4 次上传对应 4 行日志。
- **本批变更**：新增 4 项验证测试（local profile 绑定、重试计费、演示环境 Mock 回落、Provider 超时终态）；修正 `DEMO_ENV.md` Flyway 版本为 V1–V6 并补充启用真实 Provider 的前置条件；未改适配器实现与既有契约。
- **仍未验证（依赖真实密钥/账单）**：真实成功与无匹配形态、真实鉴权/429/超时表现、失败是否计费与计费口径、中文曲库覆盖、音频格式接受度。

### Phase 1.9 AudD 真实联调准备

目标：在不注册、不购买、不发起真实请求、不索取真实 Key 的前提下，确认“是否已具备真实联调条件”，并把真实响应验证整理成可执行清单。报告见 [`research/musicbridge-phase1/AUDD_LIVE_INTEGRATION_READINESS.md`](research/musicbridge-phase1/AUDD_LIVE_INTEGRATION_READINESS.md)。

- **Mock 隔离**：唯一启用入口是 `application-local.yml` 与同名环境变量；联调必须设 `MUSICBRIDGE_PROVIDERS_ENTRIES_MOCK_RECOGNITION_ENABLED=false`。`ProviderManager` 无“无匹配→Mock”隐式回退，Mock 只是 `priority=999` 的普通候选；新增测试 `auddNoMatchWithMockDisabledStaysNoMatchAndInventsNoCandidate` 证明只注册 AudD 时 `NO_MATCH` 保持原样、不伪造候选、只产生 1 行 `NO_MATCH` 调用日志。
- **密钥与请求**：Key 唯一来源 `${AUDD_API_KEY:}`；AudD 包无日志语句、错误文案与管理端 DTO 均不含密钥；只声明并接受 `RAW_AUDIO`（指纹不路由）；超过 12 秒显式 `UNSUPPORTED_INPUT` 拒绝且不截断；重试/切换/退避全部由 `ProviderManager` 单点决策，适配器不自行重试。
- **预算与日志**：单任务 5 次调用 / 2 次切换 / 单 Provider 4 次尝试 / 429 仅额外 1 次 / 熔断 3 次 60 秒，均与配置绑定并有测试锁定；每次物理调用一行 `provider_call_log`（含重试），未知费用写 `NULL`，预算耗尽抛 `BUDGET_EXCEEDED` 且不再发起请求。
- **7 类真实响应清单**：正常识别、无匹配、鉴权失败、额度不足、限流、网络超时、费用对账，逐项写明“需确认真实行为”，并区分官方文档 / 代码推断 / 真实请求验证三种来源；本次真实请求验证为 **0 次**。
- **结论**：代码与配置层面已具备联调条件，前置条件是显式禁用 Mock、设 `AUDD` 启用与真实 Key、使用独立测试额度；真实响应形态、`error_code` 语义与 `0.005` 成本假设仍需授权后实测。
- **遗留风险（已在 Phase 1.10 修复）**：后端确认接口当时不校验 Provider 来源，联调环境若保留 Mock，Mock 任务可经 API 确认入库；生产环境因 Mock 无法启动而不受影响。

### Phase 1.10 服务端 Mock 候选入库防护

目标：把“Mock 结果禁止入库”从桌面端 UI 限制下沉为服务端强制约束，使直接调用 API 也无法把 Mock 结果写入正式曲库。

- **拦截位置**：`RecognitionConfirmService.confirm()` 在任务归属/过期/状态校验之后、候选加载与任何写库动作之前判断 `task.providerId()`，以 `mock-` 开头（大小写不敏感）即抛 `RecognitionApiException.mockResultNotConfirmable()`；Controller 与桌面端不重复实现该规则。
- **状态码选择**：403 + 独立错误码 `MOCK_RESULT_NOT_CONFIRMABLE`。不用 400（请求本身合法）、404（任务与候选真实存在，且不应伪装成不存在）、409（不是状态冲突，任务就是 `SUCCEEDED`）；归入 403 与既有 `FORBIDDEN`/`PERMISSION_DENIED` 同族，但用独立错误码区分“越权”与“结果来源不可信”，客户端可据此给出准确提示。
- **拒绝时的副作用**：零写入——不产生 `Work`/`Recording`/`external_ref`/`user_library`，也不写 `CONFIRMED`/`ADDED_TO_LIBRARY` 事件；候选 `recording_id` 保持 `NULL`，任务状态仍为 `SUCCEEDED`，因此重复请求每次都同样被拒（限制不可绕过）。
- **既有语义不变**：跨用户仍 404、已过期仍 404、非 `SUCCEEDED` 仍 409（Mock 判定只在状态合法后生效）；真实 Provider（AudD 等）路径代码未改动。
- **测试**：新增 6 项——服务层 4 项（拒绝且零写入、重复拒绝、大小写前缀、非 SUCCEEDED 仍 409）、接口层 1 项（真实服务经 MockMvc 返回 403 且仓储零交互）、MySQL 集成 1 项（逐表核对前后行数、候选未关联、任务状态不变）。正向路径用 Provider 标识 `audd` 的测试替身任务模拟，**不是真实 Provider 验证**。
- **运行期取证**：以临时库启动真实进程，登录后提交 `AUDIO_FINGERPRINT` 任务由 `mock-recognition` 产出候选，`curl` 确认两次均返回 `403 {"code":"MOCK_RESULT_NOT_CONFIRMABLE"}`，`work/recording/external_ref/user_library` 前后均为 0；把任务 Provider 标识改为非 mock 值后同一候选确认返回 200 并正常写入四层（该步骤同样是测试替身，不代表真实识别）；历史库《晴天》`44c57fd8-…` 的 `updated_at` 保持 `2026-12-09 11:02:02.735` 未变。
- **契约同步**：`RECOGNITIONS_CONTRACT.md` §4.2/§4.3/§11.1 已补入 403 `MOCK_RESULT_NOT_CONFIRMABLE` 规则。

### Phase 2.1 资料落库修正与详情读模型（后端）

目标：确认入库不再丢专辑与发行日期；曲库可读取完整四层；为后续元数据补全提供稳定读模型。本批**不接任何第三方**（MusicBrainz/iTunes/CAA/LRCLIB 均未接入），不发起外部请求。

- **V7 迁移**（`V7__release_placeholder_and_external_ref_trace.sql`）：`release.is_local_placeholder TINYINT(1) NOT NULL DEFAULT 0`；`external_ref` 补 `source_record_id VARCHAR(255) NULL`、`source_license VARCHAR(64) NULL`、`retrieved_at DATETIME(3) NULL`。三列留 NULL 而非 `NOT NULL` 是刻意差异：历史行无法回溯真实来源，补造即为伪造；新写入由代码填值。
- **确认入库修复**：候选携带 `album` 时，新建 Recording 后同时写 1 行 `release`（`is_local_placeholder=1`、`source_provider='LOCAL'`、`source_record_id=`候选 ID、`release_date=`候选发行日期提示、`status/country/medium_format/mb_release_id` 保持 NULL）与 1 行 `release_track`（disc 1 / track 1 / position 0）；无专辑或专辑为空白时不建发行，接口返回 `release: null`。占位发行与外部已核实的正式发行靠 `is_local_placeholder` 显式区分。
- **幂等**：占位发行只在该次调用“新建 Recording”的分支内写入；重复确认（候选已关联 `recordingId`）与复用既有 Recording 均不写 `release`/`release_track`。3 次重复确认后 `work/recording/release/release_track/user_library` 均为 1 行，`recordingId` 与 `confirmedAt` 不变。
- **详情接口**：`GET /api/v1/library/recordings/{recordingId}`，响应复用 `LibraryRecordingItem`（`recording`/`work`/`releaseTrack`/`release`）。`userId` 只取认证上下文；不属于当前用户、不存在、格式非法分别返回 404 `NOT_FOUND` 与 400 `VALIDATION_FAILED`；无关联发行时 `releaseTrack`/`release` 为 `null`，不补造。`release.isLocalPlaceholder` 暴露占位标记（`release` 为 `null` 时不出现），桌面端据此区分占位资料。
- **Mock 防护不变**：`mock-*` 任务确认仍 403 `MOCK_RESULT_NOT_CONFIRMABLE`，且拒绝时 `release`/`release_track` 也零写入（集成测试逐表核对）。
- **测试**：254 → **271**（+17）——确认服务 +3（占位发行字段、无专辑、空白专辑）、详情服务 +3、详情接口 +7（含 `isLocalPlaceholder` 的 true/false/缺失）、MySQL 集成 +3（占位发行四层往返与幂等、无专辑可入库且详情允许 null、非占位发行读为 false）、迁移 +1（已有数据升级到 V7 不掉行、不误标、不补造）。正向确认路径的 Provider 标识为 `audd` 字符串测试替身，**不是真实 Provider 验证**。

### M1 后端配套（2026-12-21，前置批次）

目标：为 M1（呼出 + 采集 + 真实识别）清掉三个后端前置障碍；**不实现试听/下载/歌词**，不改 `/clips`、`/recognitions` 已冻结语义，不接真实 AudD（真实调用仍为 **0 次**）。

- **`mvp` profile**（新增 `musicbridge-backend/src/main/resources/application-mvp.yml`）：显式关闭全部 `mock-*`，并把 AudD 开关交给环境变量 `AUDD_RECOGNITION_ENABLED`（默认 `false`）。Mock 守卫本身未改——`ProviderRegistry#guardMockProviders` 仍只在**全部** active profile 均为 `local`/`test` 时放行，`mvp` 天然不在允许名单，启用即启动失败。
- **AudD 无 Token 不参与选路**：`ProviderRegistry` 启动期新增 `disableProvidersMissingApiKey()`——`audd` 虽 `enabled=true` 但 `checkConfig()` 不 ready（缺 `AUDD_API_KEY`）时直接置为 `disabled` 并打 WARN；`enabledCandidates` 另加 `routable()` 二次过滤。效果：`AUDD_RECOGNITION_ENABLED=true` 且无 Token 时，`POST /recognitions` 不会选中 AudD，也不会发起任何真实请求（提交阶段无可用 Provider → 503 `PROVIDER_UNAVAILABLE`）。
- **采集授权 scope `CAPTURE_LOOPBACK`（零迁移）**：`upload_consent.scope` 在 V1 即为 `VARCHAR(32)`、无枚举/CHECK，因此**新增迁移不必要**，本批未改任何迁移文件。应用层新增 `com.musicbridge.security.UploadScope`（`RAW_AUDIO` / `CAPTURE_LOOPBACK` 白名单），`ConsentService` 的 `@Pattern` 与三处消费校验（`ClipService`、`RecognitionTaskService`、`RecognitionWorker`）统一改为该白名单；`CAPTURE_LOOPBACK` 仅用于标记"系统音频回环采集"来源，语义与 `RAW_AUDIO` 等价。
- **识别失败用户可见文案**：新增 `TaskErrorMessages`（任务级 11 个 code → 中文提示），`RecognitionTaskResponse.Error` 的 `message` 改为映射结果，`code` 与 `retryable` 语义不变；未知 code 回退任务表原始 `error_message`。`NO_MATCH` 仍为状态不是错误（`error=null`）。完整映射表见 [`research/musicbridge-phase1/RECOGNITIONS_CONTRACT.md`](research/musicbridge-phase1/RECOGNITIONS_CONTRACT.md) §11.2。
- **测试**：271 → **285**（+14）——`mvp` Mock 守卫 +2、`mvp` 属性绑定 +2、AudD 有 Token 可路由 +1、`CAPTURE_LOOPBACK` 授权创建 +1 / 片段 +2 / 任务 +1、任务级错误中文文案接口 +1、文案映射单元 +4。

### M2 契约审核与可用性验证（2026-12-21，仅文档，**未写业务代码**）

- 交付：[`research/musicbridge-mvp/M2_API_CONTRACT.md`](research/musicbridge-mvp/M2_API_CONTRACT.md)（enrich / preview / preview-stream / cover 四端点契约、字段缺失与降级、融合与试听仲裁规则、错误码）与 [`research/musicbridge-mvp/M2_IMPLEMENTATION_PLAN.md`](research/musicbridge-mvp/M2_IMPLEMENTATION_PLAN.md)（真实可用性证据、传输方案、M1 遗留核查、分批验收、风险）。
- 真实请求结论（L1，本机 2026-12-21）：MusicBrainz 直查可用但**频繁 503 需重试**；**CAA 图片因 archive.org 不可达而取不到**（CAA 站点本身 200，重定向后超时）；iTunes `country=TW` 元数据+30 s 试听可用、`country=CN` 返回 0；**Deezer 本机完全不可达**。
- 条款：MusicBrainz 1 req/s + UA 已遵守；**iTunes Promo Content 条款原文未核实**（`affiliate.itunes.apple.com` DNS 不可达）→ `itunes` 保持默认 disabled，试听能力标 `TERMS_UNVERIFIED`，上线前须人工核对。
- 设计结论：复用 `MetadataProvider`/`MetadataRecord`/`ProviderManager.lookupMetadata` 与 `music_resource`（该表当前无 Java 读写方），需新增 `ProviderCapability.PREVIEW`；**无需数据库迁移**。
- M1 遗留核查：桌面端采集授权仍用 `scope=RAW_AUDIO`（未用 `CAPTURE_LOOPBACK`），且轮询窗口 20 s < 后端 60 s 任务时限、`state='DONE'` 早于识别终态——两项均落在桌面端，本批只给结论与补丁方案，未改桌面端代码。



- 系统音频采集与实时识别
- 真实音乐识别 Provider 接入与配额/降级策略实测
- 歌词、翻译、外部标识等扩展能力的产品化

### M8 浏览器扩展、桌面端联动、免安装打包与端到端验收（2026-12-24）

- **交付**：`musicbridge-extension/`（TypeScript + MV3，Chrome/Edge 构建 + Firefox 兼容构建）、桌面端网页上下文与扩展配对/服务状态、V12 `web_context`、`packaging/` 与 `scripts/package-release.mjs`、`scripts/m8-e2e.cjs`、`scripts/verify-extension-chromium.cjs`。
- **最终 Windows 免安装包**：`release/MusicBridge-0.1.0-win32-x64.zip`（173,240,952 字节，SHA-256 `39bedd6cac8e71942c7766f5dfd32d2ddfea9ed695c01494eb1a5d475ec95b2d`），154 个文件。
- **验收结果**：后端 619 项测试全过（含 MySQL 8.4.4 集成与 V1–V12 空库/升级迁移）；桌面 100 项测试全过；扩展 5 项测试全过，Chromium 真实加载/消息/Service Worker 休眠恢复/跨真实后端发送通过；流程 A–E 自动化（本地受控桩 + 真实后端/MySQL/桌面下载模块）通过，另跑真实 LRCLIB 与真实 iTunes 部分流程；真实 AudD/Internet Archive 下载/真实模型因环境或密钥未验证，均已在验收记录中如实标注。
- **说明**：修复运行期 Spring Bean 多构造器歧义（`HttpDownloadRemoteClient`、`ProcessArgosTranslateClient`、`RestClientImageFetcher`）与 `CorsConfig` 扩展路径优先注册问题；完整报告见 [`research/musicbridge-mvp/M8_ACCEPTANCE.md`](research/musicbridge-mvp/M8_ACCEPTANCE.md)。

## 二·补充、Phase 1.2 技术约定

- **监听地址与端口**：后端默认 `127.0.0.1:18080`，只绑定回环地址（`server.address=127.0.0.1`，不允许任意网卡）；端口可用 `MB_SERVER_PORT` 覆盖，默认值固定 18080。桌面端 API Base URL 默认为 `http://127.0.0.1:18080`，OpenAPI `servers` 与实际监听地址一致。
- **健康检查**：`GET /health` 为进程级存活探测，`GET /ready` 为业务就绪探测（新增于 Phase 1.2 第二批）。两者均免认证（白名单与 `/v3/api-docs` 同一机制），仅回环来源可访问，非回环返回 403。`/health` 响应仅 `{"status":"UP","timestamp":"..."}`；`/ready` 以轻量查询检查 MySQL 可用性，探测上限 2 秒，成功 `200 {"status":"UP"}`、不可用或超时 `503 {"status":"DOWN"}`，响应不含连接串、主机名、异常堆栈或驱动版本。桌面端先查 `/health` 再查 `/ready`；`/v3/api-docs` 职责不变。
- **认证**：复用 Phase 0 的 `POST /api/v1/auth/login`（Bearer 令牌，默认 7 天有效），桌面端由主进程持令牌并用 Electron `safeStorage` 持久化，Renderer 不接触长期令牌；接口契约提案详见 Phase 1.2 首批交付汇报。
- **`/clips` 实现**：已冻结并实现（V4 `clip` 表、`POST /api/v1/clips`、`GET /api/v1/clips/{clipId}`、`ClipService`、`ClipCleanupScheduler`，实现提交 `480267c`）。时长探测采用方案 B `net.jthink:jaudiotagger:3.0.1`（LGPL，封装在 `AudioMetadataProbe`，业务层不直接依赖；声明见 `musicbridge-backend/THIRD-PARTY-NOTICES.md`）。服务端实测时长为权威值，客户端 `durationMs` 偏差 > 2 秒返回 400；已知限制：该库读取容器/元数据时长，不等于完整解码验证，OGG 仅验证 Vorbis。全文见 [`research/musicbridge-phase1/CLIPS_CONTRACT.md`](research/musicbridge-phase1/CLIPS_CONTRACT.md)。
- **MIME 别名边界（已决）**：契约与 `AudioFormat` 的五格式白名单逐条一致；实现额外接受“空 Content-Type”与 `application/octet-stream`（视为客户端未声明，跳过 MIME 判定），契约已记录该归一化规则。`audio/mp3`、`audio/m4a`、`audio/x-mpeg` 等非标准别名**刻意不放行**（415），属兼容性边界而非遗漏，已写入 `CLIPS_CONTRACT.md`。

## 二·补充、MVP 阶段状态与已决策（2026-12-21）

**基准文档**：[`research/musicbridge-mvp/MVP_IMPLEMENTATION_PLAN.md`](research/musicbridge-mvp/MVP_IMPLEMENTATION_PLAN.md)。M1–M8 为唯一执行基准，取代校准报告 C1–C6 的排期与验收口径；`research/musicbridge-calibration/` 保留为定位决策与技术调研依据。

### 阶段状态

| 阶段 | 状态 | 说明 |
| --- | --- | --- |
| 规划（校准 + MVP） | 已完成 | 校准提交 `ad5579e`、MVP 规划提交 `93ec493`，本次同步决策 |
| M1 呼出 + 采集 + 真实识别 | 已完成（真实 AudD 待授权验证） | 提交历史已实现；真实 AudD 调用仍需 Token 授权，详见 M8 验收记录 |
| M2 元数据 + 封面 + 试听 | 已完成（试听默认关闭） | 资料/封面/商店入口已实现；试听保持合规默认关闭 |
| M3 曲库 / 歌单 / 历史 / 设置 | 已完成 | 见提交 `28ee4df` |
| M4 歌词 | 已完成 | 见提交 `ea84348` |
| M5 翻译 + 音译 | 已完成 | 见提交 `e0fa29b` |
| M6 合法下载 | 已完成（Jamendo 待 Client ID） | 见提交 `662eced`；Internet Archive 可用 |
| M7 歌词生成 + 错误透明化 | 已完成 | 见提交 `a493984`；生成默认关闭 |
| M8 浏览器扩展 + 免安装包 + 端到端 | 已完成 | 见 [`research/musicbridge-mvp/M8_ACCEPTANCE.md`](research/musicbridge-mvp/M8_ACCEPTANCE.md) 与 `evidence/m8/` |

**MVP 全程不改已冻结契约**（`/clips`、`/recognitions`、`/api/v1/library/recordings*`），新增能力一律走新增端点；第一版不需要数据库迁移。

### 已决策（2026-12-21）

| # | 决策 | 关键约束 |
| --- | --- | --- |
| 1 | **AudD Token：申请** | 真实识别为 M1 硬性要求，禁止 Mock 冒充完成；Token 走本地安全配置（环境变量或未跟踪本地文件），不入 Git、不写日志；接入后先实测额度、成功率与中文歌曲识别表现 |
| 2 | **Jamendo Client ID：申请** | 用于 CC 授权资源；每首资源记录许可证、来源与下载权限；不得宣传为商业流行歌下载；无合法来源时显示"暂无合法下载来源"，但允许收藏歌曲信息 |
| 3 | **翻译：Argos 离线优先，DeepL 可选** | Argos 为默认 Provider；DeepL 仅用户主动配置后启用；核心歌词功能不依赖付费 API；译文记录来源、目标语言与处理状态 |
| 4 | **歌词生成：接受，仅草稿且默认关闭** | LRCLIB 与用户导入优先；无歌词时由用户主动触发；结果标记 AI 草稿、不得伪装原始歌词；默认关闭、不自动覆盖；需用户确认后才保存为正式歌词 |
| 5 | **打包：Windows 免安装压缩包优先** | 解压即运行，不要求代码签名；重点验证 Electron、Java 后端、音频采集组件与运行依赖完整打包；稳定后再评估签名安装包 |

### 阻塞与未验证项

- **阻塞**：AudD Token 尚未接入 → M1 不得标记为完整通过，MVP 不得宣称可用。
- **软阻塞**：Jamendo `client_id` 未到位 → M6 仅 Internet Archive 可用。
- **未验证（不阻塞推进）**：Deezer preview 条款与地区可用性；AudD 实际额度与中文识别率；MusicBrainz 中文覆盖；LRCLIB 中文覆盖；Argos 翻译质量；歌词生成质量；扩展捕获后标签页静音；sidecar 打包完整性。
- **事实边界不变**：真实 AudD 调用仍为 **0 次**；演示库 `musicbridge_phase15` 的「晴天」「稻香」为 SQL 测试夹具；Phase 2.1"确认 → 占位发行"无端到端证据；`musicbridge` 旧库只读。

## 三、验证与提交约定

- 每次阶段交付前执行完整测试：`.\mvnw.cmd -B clean test`（需要数据库集成时设置 `MB_RUN_MYSQL_IT=true` 与 `MYSQL_TEST_*`）。
- 验收以实测证据为准，不以“代码存在”打勾。
- 本地提交后再按授权流程推送；禁止强制推送与跳过 hooks。

## 四、相关文档

- 验收清单：[`research/musicbridge-phase1/PHASE0_ACCEPTANCE.md`](research/musicbridge-phase1/PHASE0_ACCEPTANCE.md)
- `/clips` 契约：[`research/musicbridge-phase1/CLIPS_CONTRACT.md`](research/musicbridge-phase1/CLIPS_CONTRACT.md)
- `/recognitions` 契约：[`research/musicbridge-phase1/RECOGNITIONS_CONTRACT.md`](research/musicbridge-phase1/RECOGNITIONS_CONTRACT.md)
- 演示/联调环境：[`research/musicbridge-phase1/DEMO_ENV.md`](research/musicbridge-phase1/DEMO_ENV.md)
- 真实调用前检查报告：[`research/musicbridge-phase1/REAL_CALL_PRECHECK_REPORT.md`](research/musicbridge-phase1/REAL_CALL_PRECHECK_REPORT.md)
- 真实联调准备报告：[`research/musicbridge-phase1/AUDD_LIVE_INTEGRATION_READINESS.md`](research/musicbridge-phase1/AUDD_LIVE_INTEGRATION_READINESS.md)
- 真实 Provider 接入方案：[`research/musicbridge-phase1/PROVIDER_INTEGRATION_PLAN.md`](research/musicbridge-phase1/PROVIDER_INTEGRATION_PLAN.md)
- 调研报告：[`research/musicbridge-phase1/MusicBridge-第一阶段调研报告.md`](research/musicbridge-phase1/MusicBridge-第一阶段调研报告.md)
- **MVP 实施规划（当前执行基准）**：[`research/musicbridge-mvp/MVP_IMPLEMENTATION_PLAN.md`](research/musicbridge-mvp/MVP_IMPLEMENTATION_PLAN.md)
- 产品方向校准：[`research/musicbridge-calibration/PRODUCT_RECALIBRATION_AND_ROADMAP.md`](research/musicbridge-calibration/PRODUCT_RECALIBRATION_AND_ROADMAP.md)
- 第三方 API 能力调研：[`research/musicbridge-calibration/API_CAPABILITY_SURVEY.md`](research/musicbridge-calibration/API_CAPABILITY_SURVEY.md)
- 视频音频采集方案：[`research/musicbridge-calibration/AUDIO_CAPTURE_SURVEY.md`](research/musicbridge-calibration/AUDIO_CAPTURE_SURVEY.md)
- 后端工程：[`musicbridge-backend/`](musicbridge-backend/)
