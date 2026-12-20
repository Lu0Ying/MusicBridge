# 真实调用前检查报告（Phase 1.8）

> 基线：`0e11ab5`（Phase 1.7 AudD 适配器完成）
> 范围：只做验证与最小修正，不重写适配器；**未调用真实 AudD、未注册、未付费、未使用真实 API Key**。
> 本批新增 4 项验证测试与 2 处文档修正，无功能行为变更。

## 0. 结论摘要

| # | 检查项 | 结论 | 状态 |
| --- | --- | --- | --- |
| 1 | `AUDD_API_KEY` 缺失不参与选路 | 静态检查缺 `api-key`，选择阶段跳过并停用；无其他 Provider 时任务以 `PROVIDER_UNAVAILABLE` 终态失败 | 已验证 |
| 2 | AudD 优先于 ACRCloud | 数值越小越先选；AudD `100` < ACRCloud `110`；用 `application.yml` 真实绑定值实测顺序为 `audd, acrcloud` | 已验证 |
| 3 | 只接收 `RAW_AUDIO` | 能力声明仅 `RAW_AUDIO`；指纹请求不满足能力匹配，不会调用 AudD | 已验证 |
| 4 | 调用前预算保护 | 单任务总外部调用 5、切换 2、单 Provider 最多 4 次物理调用、熔断 3 次/60 秒；全部由同一预算计数器叠加约束 | 已验证 |
| 5 | 超时/失败不破坏任务状态 | Provider 超时 → 任务 `FAILED/provider_unavailable`；任务总时限 → `FAILED/TIMEOUT`；均落终态 | 已验证 |
| 6 | 成本未知保持 `NULL` | `costPerUnit` 未配置 → 估算 `null` → `provider_call_log.estimated_cost=NULL` | 已验证 |
| 7 | Mock 禁止进入正式曲库 | 非 local/test profile 启用 `mock-*` 直接启动失败；正式环境 Mock 不参与选路 | 已验证（配置层） |
| 8 | 旧库《晴天》不被修改 | 快照 `created_at=updated_at=2026-12-09 11:02:02`，本批无任何写库路径 | 已验证（快照比对） |

完整测试：`Tests run: 247, Failures: 0, Errors: 0, Skipped: 0`，`BUILD SUCCESS`。

## 1. `AUDD_API_KEY` 缺失时不参与选路

**结论**：已验证。AudD 的 `checkConfig()` 在 `api-key` 为空时返回缺失项；`ProviderManager.selectCandidates()` 在静态配置检查阶段跳过该 Provider，并写入运行时停用状态。未配置 Token 时不会发起任何 HTTP 调用。

**证据**：
- `AuddRecognitionProviderTest.missingTokenFailsConfigCheckAndRejectsCall`：`checkConfig().ready()==false`、缺失项含 `api-key`、直接调用抛 `CONFIG_ERROR` 且上传次数为 0。
- `AuddProviderRoutingTest.missingApiKeyDisablesAuddAndFallsBackToMock`：AudD 启用但 Token 为空时，请求路由到 Mock，上传次数 0，`runtimeState.isDisabled("audd")==true`。
- `RecognitionWorker` 在任务执行前调用 `hasAvailableRecognitionProvider()`，其复用 `selectCandidates()`（含 `checkConfig`）；若没有可用 Provider，任务以 `FAILED/PROVIDER_UNAVAILABLE` 落终态。
- `RecognitionWorkerTest.noProviderAtExecutionTimeFailsTaskNotHttp`：执行时无可用 Provider，任务失败而不抛 HTTP 异常。

**剩余风险**：真实环境若只配置 AudD 且忘记 Token，用户侧只会得到任务失败，不会在提交时立即提示“未配置 Token”；这属于可接受的失败可见性差异，非安全风险。

## 2. AudD 与 ACRCloud 的优先级

**结论**：已验证。注册表按 `priority` 升序排序（数值越小越先），Phase 1.7 已将 ACRCloud 从 `90` 调整为 `110`，AudD 为 `100`。

**证据**：
- `ProviderConfigurationBindingTest.shippedConfigKeepsAuddAheadOfAcrcloudWhenBothEnabled`：直接绑定仓库 `application.yml`，断言 `audd=100`、`acrcloud=110`，并用真实绑定值构造注册表，实测启用顺序 `[audd, acrcloud]`。
- `AuddProviderRoutingTest.lowerPriorityNumberIsSelectedFirstSoAcrcloud90WouldBeatAudd100`：手工构造 100/90 时 ACRCloud 抢先，证明“90 会赢”的机制确实存在。
- `AuddProviderRoutingTest.auddWithPriority100BeatsAcrcloudAfterConfigFix`：100/110 时 AudD 被选中，ACRCloud 调用次数 0。

**剩余风险**：ACRCloud 目前没有实现类；优先级只影响已注册 Provider。未来接入 ACRCloud 时必须保留 `110`，否则会重新出现抢先。

## 3. 输入类型：只接收 `RAW_AUDIO`

**结论**：已验证。AudD 能力集合为 `{RAW_AUDIO}`；`ProviderManager` 先按 `task.providerFilter()` 过滤能力与输入类型，再进入选路，因此 `AUDIO_FINGERPRINT` 请求不会触达 AudD；即使直接调用适配器也会抛 `UNSUPPORTED_INPUT` 且不发起 HTTP。

**证据**：
- `AuddRecognitionProviderTest.declaresRawAudioOnlyCapability`：`supports(AUDIO_FINGERPRINT)==false`、`maxAudioDurationSeconds()==12`。
- `AuddRecognitionProviderTest.rejectsFingerprintRequestWithoutCallingHttp`：直接调用抛 `UNSUPPORTED_INPUT`，上传次数 0。
- `AuddProviderRoutingTest.fingerprintIsNeverRoutedToAudd`：指纹请求由 Mock 处理，AudD 上传次数 0。
- `ProviderManagerRoutingTest.rawAudioFailureDoesNotFallBackToFingerprintOnlyProvider`：原始音频失败不会降级到只支持指纹的 Provider。

**剩余风险**：无。Chromaprint 指纹与 AudD 接口不兼容是产品事实，已在能力层硬隔离。

## 4. 调用前预算保护与叠加关系

**结论**：已验证。所有限制共用一个 `CallBudget`，每次**物理外部调用**（含重试）都会消耗 1 次总预算；切换只在跨 Provider 时消耗切换预算。

| 层级 | 配置键 | 默认值 | 作用 |
| --- | --- | --- | --- |
| 单任务总外部调用 | `musicbridge.providers.policy.max-external-calls-per-task` | `5` | 重试 + 切换合计的硬上限；耗尽抛 `ProviderBudgetExhaustedException` |
| 单任务切换次数 | `...policy.max-switches-per-task` | `2` | 最多跨 3 个 Provider |
| 单 Provider 重试 | `...entries.audd.max-retries` 与 `...policy.max-retries` | `3` / `3` | 取较小值；临时故障最多“首次 + 3 次重试”= 4 次物理调用 |
| 429 重试 | 固定规则 | 额外 1 次 | 遵守 `Retry-After`，超过 10 秒阈值才允许切换 |
| 熔断 | `...policy.circuit-failure-threshold` / `circuit-open-ms` | `3` / `60000` | 连续 3 次 Provider 级失败后打开 60 秒；半开放行 1 次 |
| 本地限流 | `...entries.audd.requests-per-second` / `burst-capacity` | `5` / `5` | 超限直接返回 `RATE_LIMITED`，不发起调用 |
| 任务总时限 | `musicbridge.recognition.task-timeout-ms` | `60000` | 超时取消 Future，任务落 `FAILED/TIMEOUT` |

**叠加示例**：AudD 连续 503 时最多 4 次调用（消耗 4/5 预算），随后若还有候选且切换预算未耗尽，最多再调用 1 次；总计不会超过 5 次外部调用、2 次切换。熔断按 Provider 级失败计数（重试耗尽后记 1 次），不会因单次重试快速触发。

**证据**：
- `ProviderManagerRoutingTest.totalExternalCallBudgetCapsRetries`：预算 2、重试 3 时只发生 2 次调用并抛预算异常。
- `ProviderManagerRoutingTest.retriesTemporaryFailureOnePlusThreeTimesAtMost`：最多 4 次调用。
- `ProviderManagerRoutingTest.stopsSwitchingWhenBudgetIsExhausted`：切换预算 0 时不调用第二个 Provider。
- `ProviderManagerRoutingTest.opensCircuitAfterConsecutiveFailuresAndSkipsProvider`：3 次失败后熔断打开，第 4 次跳过。
- `ProviderManagerRoutingTest.rateLimitedRetriesOnceAndSwitchesWhenRetryAfterExceedsThreshold` / `rateLimitedDoesNotSwitchWhenRetryAfterIsShort`：429 重试一次与切换阈值。
- `RecognitionWorkerTest.budgetExhaustionBecomesBudgetExceeded`：预算耗尽映射为 `BUDGET_EXCEEDED`。
- `RecognitionWorkerTest.defaultBudgetMatchesContractFiveAndTwo` 与 `budgetComesFromProviderPolicyConfiguration`：确认任务预算默认 5/2 且来自配置而非硬编码。

**剩余风险**：预算按进程内 `RequestContext` 计数，多实例部署时每个实例各自计数，没有全局配额；真实接入后若需要跨实例日配额，需要额外实现。

## 5. 超时或失败不破坏任务状态

**结论**：已验证。Provider 超时在当前层被归一为 `TEMPORARY_UNAVAILABLE`，任务映射为 `FAILED/PROVIDER_UNAVAILABLE`；任务整体超时映射为 `FAILED/TIMEOUT`；任何异常都被 `ProviderManager` 捕获，不会穿透 HTTP 接口，也不会停留在 `PENDING`/`RUNNING`。

**证据**：
- 新增 `RecognitionWorkerTest.providerTimeoutMapsToTerminalProviderUnavailableAndDoesNotEscape`：模拟 Provider 超时，任务终态 `FAILED/PROVIDER_UNAVAILABLE`，错误文案只含归一码。
- `RecognitionWorkerTest.taskTimeoutProducesTimeoutTerminalState`：任务级 50ms 时限触发 `FAILED/TIMEOUT`。
- `RecognitionWorkerTest.providerFailureMapsToTaskErrorAndDoesNotEscape`：429 → `FAILED/PROVIDER_RATE_LIMITED`。
- `AuddProviderRoutingTest.timeoutFallsBackToNextProviderAndLogsTimeout`：超时后降级到下一 Provider，并写 `TIMEOUT` 调用日志。

**剩余风险**：当前线程超时依赖 `Future.cancel(true)`；底层 HTTP 读超时固定 30 秒，若把 Provider 超时调得远小于 30 秒，被取消的线程可能继续占用连接直到读超时，但结果会被丢弃，不影响任务终态。

## 6. 成本未知保持 `NULL`

**结论**：已验证。`ProviderSetting.costPerUnit` 缺省为 `null`，`DefaultCostEstimator` 在单价或 Provider 条目缺失时返回 `null`；调用日志列 `estimated_cost` 可空，未知即写 `NULL`，不使用 `0` 伪装免费。

**证据**：
- `AuddProviderRoutingTest.unknownCostIsRecordedAsNull`：成功调用后 `estimated_cost` 为 `null`。
- `ProviderConfigurationBindingTest.shippedConfigExpressesKnownCostAndDefaultsToUnknown`：AudD 显式 `0.005`；新建 `ProviderSetting` 单价为 `null`。
- `ProviderCallLogMySqlTest` 覆盖可空成本的真实 MySQL 落库。

**剩余风险**：ACRCloud 当前显式配置 `cost-per-unit: 0`，这只是占位；在核实价格前，它的成本会显示为 0 而非 NULL。

## 7. Mock 不进入正式曲库

**结论**：配置层已验证。`ProviderRegistry` 仅允许 `local`/`test` profile 启用 `mock-*`；`prod`、`remote`、空 profile 或 local+remote 混合都会启动失败。因此正式环境不会产生 Mock 候选，也就无法被确认进正式曲库。

**证据**：`ProviderRegistryGuardTest` 7 项，覆盖 remote/prod/空 profile/混合 profile 拒绝与 local/test 放行。

**剩余风险**：
- 本地/演示环境允许 Mock 候选被确认进**演示库**，这是演示设计，不是正式曲库。
- 若有人把演示库数据手工迁移到正式库，当前没有行级来源过滤。正式接入前应把“Mock 来源不可确认入库”作为独立需求评估。

## 8. 旧库《晴天》未被修改

**结论**：已验证（快照比对）。本批未执行任何写库操作，也未运行会写入历史库 `musicbridge` 的脚本。

**证据**（2026-12-20 查询 `musicbridge`）：

| 表 | 关键值 |
| --- | --- |
| `recording` | `id=44c57fd8-edf0-4f0f-913c-f80abe1f144f`、`title=晴天`、`duration_ms=269000`、`source_provider=LOCAL`、`created_at=updated_at=2026-12-09 11:02:02.735` |
| `user_library` | `user_id=local-user`、`recording_id=44c57fd8-...`、`added_at=2026-12-09 11:02:02.695`、`source=RECOGNITION` |
| `work` | `id=9123c615-...`、`title=晴天`、`created_at=updated_at=2026-12-09 11:02:02.721` |

同批查询：演示库 `musicbridge_phase15.user_library` 行数 `0`，`flyway_schema_history` 最高版本 `6`。

复现命令：

```powershell
$env:MYSQL_PWD='<本地口令>'
mysql -uroot -e "SELECT id,title,duration_ms,source_provider,created_at,updated_at FROM musicbridge.recording WHERE id='44c57fd8-edf0-4f0f-913c-f80abe1f144f'\G"
mysql -uroot -e "SELECT user_id,recording_id,added_at,source FROM musicbridge.user_library WHERE recording_id='44c57fd8-edf0-4f0f-913c-f80abe1f144f'\G"
mysql -uroot -e "SELECT COUNT(*) FROM musicbridge_phase15.user_library;"
```

**剩余风险**：快照只能证明“当前未被改动”；无法从数据库推断历史任意时刻是否被其它进程写过。本批与 Phase 1.7 均没有指向历史库的写路径或脚本。

## 9. 独立演示环境（`musicbridge_phase15` / 18085）启用条件核对

| 条件 | 现状 | 结论 |
| --- | --- | --- |
| profile | `MB_PROFILE=local` 加载 `application-local.yml`，启用 `mock-recognition` | 自洽；Mock 仅 local/test 合法 |
| 真实 Provider 开关 | `audd.enabled=false`、`acrcloud.enabled=false` | 默认不产生真实计费 |
| 优先级 | AudD `100` < ACRCloud `110` < Mock `999` | 启用 AudD 后先走 AudD |
| Token 来源 | `api-key: ${AUDD_API_KEY:}`，只从环境变量读取 | 不写入仓库 |
| Token 缺失 | `checkConfig` 缺 `api-key`，AudD 被跳过 | 不会误调用 |
| Mock 干扰 | local profile 默认保留 Mock，AudD `NO_MATCH` 会回落到 Mock | **不自洽点**：真实联调必须显式 `MUSICBRIDGE_PROVIDERS_ENTRIES_MOCK_RECOGNITION_ENABLED=false` |

**证据**：
- `ProviderConfigurationBindingTest.localDemoProfileEnablesMockAndKeepsRealProvidersDisabled`：local profile 下 Mock 启用、AudD/ACRCloud 关闭，且 AudD 优先级低于 Mock。
- 新增 `AuddProviderRoutingTest.demoProfileMockFallbackWouldMaskRealNoMatch`：AudD 返回无匹配后，Mock 结果被当作成功返回（`providerId=mock-recognition`），证明该风险真实存在。

已把前置条件与禁用 Mock 的要求补入 [DEMO_ENV.md](DEMO_ENV.md) 第 6 节。

## 10. 音频请求格式与 12 秒限制

**结论**：已验证（请求编码层）。

- multipart 字段：`api_token`（表单字段）、`file`（带文件名与 MIME）、`return=timecode,apple_music,spotify,deezer`；端点 `https://api.audd.io/`。
- `MockRestServiceServer` 实测请求为 `multipart/form-data`，包含 `name="api_token"`、`name="file"` 与 Token 字段；不发起真实网络请求。
- 时长：RAW 请求不带 `audioDuration` 时使用片段元数据；超过 12 秒显式抛 `UNSUPPORTED_INPUT`，不静默截断、不调用 HTTP；恰好 12 秒放行。
- 12 秒以内且元数据未知的片段仍会整段上传，由 AudD 侧只分析前 12 秒；这是接口既定行为，不是本地截断。

**证据**：`RestClientAuddApiClientTest.sendsMultipartWithTokenAndParsesRetryAfter`、`returnsServerErrorWithoutThrowing`；`AuddRecognitionProviderTest.rejectsClipLongerThanTwelveSecondsExplicitly`、`acceptsClipExactlyTwelveSeconds`。

**剩余风险**：未验证 AudD 对 mp3/wav/m4a 的实际接受度与码率要求；需真实调用才能确认。

## 11. 错误恢复与重复计费

**结论**：已验证（本地行为）。

- 可恢复错误：`TEMPORARY_UNAVAILABLE`（5xx/网络/超时）按指数退避重试，最多 3 次；`RATE_LIMITED` 只重试 1 次并遵守 `Retry-After`；`AUTH_INVALID`/`CONFIG_ERROR` 不重试、不切换，直接停用。
- 可切换错误：`TEMPORARY_UNAVAILABLE`、`NO_MATCH`、`UNSUPPORTED_INPUT`、`QUOTA_EXCEEDED`、非账号级 `PERMISSION_DENIED`、以及 `Retry-After > 10s` 的 429；切换受 2 次预算限制。
- **重复计费**：每次物理尝试都会调用外部接口并写一行 `provider_call_log`（含 `retry_count`、`estimated_cost`），因此重试会重复计费；但单任务总预算 5 次封顶，不会无限重试。

**证据**：新增 `AuddProviderRoutingTest.retriesProduceOneBilledLogRowPerPhysicalAttempt`：连续 503 + 3 次重试 → 4 次上传、4 行日志（`retry_count=0..3`）、每行成本 `0.005`。

**剩余风险**：AudD 是否对失败调用计费尚未核实；若不计费，本地 `estimated_cost` 会高估。需真实账单对照。

## 12. 已验证 / 未验证清单

### 已验证（无需真实密钥）

- Token 缺失不选路、优先级顺序、输入类型隔离、预算叠加、超时/失败终态、成本 NULL、Mock 启动守卫、旧库快照、演示环境配置绑定、multipart 编码、12 秒拒绝、重试计费行。

### 未验证（必须真实密钥或真实账单）

| 项 | 需要的条件 |
| --- | --- |
| 真实成功识别与字段完整度 | 有效 Token + 真实音频 |
| 真实“无匹配”返回形态 | 有效 Token + 无版权样本 |
| 鉴权失败的真实状态码/错误体 | 无效 Token |
| 429 的真实触发与 `Retry-After` 格式 | 达到试用频率上限 |
| 网络超时/连接重置的真实表现 | 弱网或代理环境 |
| 实际计费口径（失败是否计费、按次还是按秒） | AudD 账单或控制台用量 |
| 中文流行曲识别率与曲库覆盖 | 真实样本集 |
| 音频格式/码率接受度 | 真实文件上传 |
| ACRCloud 价格与额度 | 其官网或销售确认 |

## 13. 复现命令

```powershell
# 完整测试（含真实 MySQL 集成）
$env:MB_RUN_MYSQL_IT='true'
$env:MYSQL_TEST_URL='jdbc:mysql://127.0.0.1:3306/musicbridge_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC'
$env:MYSQL_TEST_USER='root'
$env:MYSQL_TEST_PASSWORD='<本地口令>'
.\mvnw.cmd -B clean test

# 本批新增/修改的验证测试
.\mvnw.cmd -B test "-Dtest=ProviderConfigurationBindingTest,AuddProviderRoutingTest,RecognitionWorkerTest" -DfailIfNoTests=false
```

## 14. 本批变更

- 测试：`ProviderConfigurationBindingTest` 新增 local profile 绑定用例；`AuddProviderRoutingTest` 新增重试计费与演示环境 Mock 回落用例；`RecognitionWorkerTest` 新增 Provider 超时终态用例。
- 文档：新增本报告；`DEMO_ENV.md` 修正 Flyway 版本为 V1–V6，并新增“启用真实 Provider 的前置条件”。
- 未修改适配器实现、未修改既有契约、未改动历史库与演示库数据。
