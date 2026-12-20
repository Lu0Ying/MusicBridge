# AudD 真实联调准备报告（Phase 1.9）

> 基线：`0fcf5a0`（Phase 1.8 真实调用前检查完成）
> 范围：只做联调前准备与核对，**未注册、未购买、未发起任何真实 AudD 请求、未使用任何真实 API Key**，本阶段消耗 AudD 额度为 0。
> 代码变更：仅新增 1 项后端验证测试，未改动任何生产代码、配置项与既有契约。
> 验证结果：后端 `Tests run: 248, Failures: 0, Errors: 0, Skipped: 0` / `BUILD SUCCESS`；桌面端 `npm test` 7 项通过、`npm run typecheck` 通过、`npm run build` 成功。

## 0. 结论摘要

| # | 检查项 | 结论 | 证据来源 |
| --- | --- | --- | --- |
| A1 | 联调必须显式设置 `MUSICBRIDGE_PROVIDERS_ENTRIES_MOCK_RECOGNITION_ENABLED=false` | 成立。`local` profile 默认启用 `mock-recognition`，属 Spring 松散绑定可覆盖项 | 配置 + 绑定测试 |
| A2 | AudD 返回 `NO_MATCH` 时不回落 Mock 冒充成功 | 成立。无“空结果 → Mock”隐式路径；Mock 若仍启用只是候选之一（`priority=999`），显式禁用后不在候选集 | 代码推断 + 新增测试 |
| A3 | Mock 禁用后系统仍能正确处理无匹配 | 成立。`NO_MATCH` 是任务终态且非错误，不产生候选、不报 HTTP 异常 | 代码 + 既有测试 |
| A4 | Mock 候选仍不能入库 | 成立。UI 层禁用确认；Phase 1.10 起服务端在 `RecognitionConfirmService` 拒绝 `mock-*` 任务（403 `MOCK_RESULT_NOT_CONFIRMABLE`），生产环境 Mock 亦无法启动 | 代码 + 桌面端/后端测试 + 真实 curl 实测 |
| A5 | 其他隐式 Mock 回退路径 | 未发现。除 local 配置与注册表守卫外无 Mock 分支 | 代码检索 |
| B1 | Key 只从环境变量读取、不硬编码 | 成立。唯一来源 `${AUDD_API_KEY:}` | 配置 + 代码 |
| B2 | Key 不出现在日志/异常/前端/提交记录 | 成立。AudD 包无日志语句、错误文案不含密钥、管理端 DTO 不回显 | 代码检索 + git 历史 |
| B3 | 只接收 `RAW_AUDIO`，指纹不得路由到 AudD | 成立。能力声明仅 `RAW_AUDIO`，指纹请求不满足能力匹配 | 代码 + 2 项测试 |
| B4 | >12 秒必须明确拒绝、不得截断 | 成立（适配器层）。超限抛 `UNSUPPORTED_INPUT`，不做截断上传 | 代码 + 2 项测试 |
| B5 | 超时/重试/切换符合预算配置、无无限重试 | 成立。重试计数递增且受 `max-retries` 与 `canRetry` 双重约束，每次物理调用再受总预算约束 | 代码 + 测试 |
| C1 | 单任务 ≤5 次外部调用、≤2 次切换 | 成立。默认值 `5` / `2`，可由配置覆盖且被测试锁定 | 配置 + 测试 |
| C2 | 单 Provider ≤4 次尝试、429 最多重试 1 次 | 成立。`min(setting.maxRetries, policy.maxRetries)=3` → 首次 + 3 次重试 | 代码 + 测试 |
| C3 | 熔断 3 次/60 秒 | 成立。阈值 3、打开 60 秒、半开放行 1 | 配置 + 测试 |
| C4 | 每次物理调用一行日志 | 成立。成功/无匹配/超时/失败/限流拒绝均写行，重试各写一行 | 代码 + 测试 |
| C5 | 未知费用写 `NULL` | 成立。`cost-per-unit` 未配置 → `null` → `estimated_cost=NULL` | 代码 + 测试 |
| C6 | 预算耗尽后不再发起外部请求 | 成立。循环入口即扣预算，耗尽抛 `ProviderBudgetExhaustedException` | 代码 + 测试 |
| D | 7 类真实响应验证清单 | 已整理，见第 4 节；本次“真实请求验证”列全部为 0 次 | 本报告 |

**总体判断：代码与配置层面已具备真实联调条件；但真实响应形态、错误码语义与计费口径仍必须获得授权后实测，不能凭现有证据视为已验证。**

## 1. 检查项 A：Mock 隔离

### A1 联调必须显式禁用 Mock

`application-local.yml` 为演示与本地开发启用了 `mock-recognition`（`enabled: true`），因此只要使用 `MB_PROFILE=local`，Mock 就是可被选路的候选。联调启动前必须显式覆盖：

```powershell
$env:MUSICBRIDGE_PROVIDERS_ENTRIES_MOCK_RECOGNITION_ENABLED='false'
$env:MUSICBRIDGE_PROVIDERS_ENTRIES_AUDD_ENABLED='true'
$env:AUDD_API_KEY='<由 AudD 控制台提供，只写环境变量，勿提交、勿粘贴到聊天>'
```

- 覆盖机制：`enabled` 是 `ProviderSetting` 的普通属性，环境变量按 Spring 松散绑定生效；`ProviderConfigurationBindingTest.localDemoProfileEnablesMockAndKeepsRealProvidersDisabled` 与 Phase 1.8 的 local profile 绑定测试都直接加载真实 `application-local.yml`，证明该键确实来自该文件、可被同名环境变量覆盖。
- 若忘记禁用：AudD 返回无匹配后会继续尝试 Mock（`priority=999` 排在最后），Mock 会返回候选，使“真实无匹配”被伪装成“识别成功”。该行为已被 Phase 1.8 测试 `AuddProviderRoutingTest.demoProfileMockFallbackWouldMaskRealNoMatch` 复现。
- `application-remote.yml` 中 5 个 `mock-*` 均为显式 `enabled: false`；`ProviderRegistry` 守卫保证非 local/test profile 启用 `mock-*` 直接启动失败（`ProviderRegistryGuardTest` 7 项）。

### A2 AudD 返回 NO_MATCH 时不得回落 Mock 冒充成功

**结论**：不存在“AudD 无匹配 → 自动用 Mock 结果冒充成功”的分支。

证据链（[ProviderManager.java](file:///c:/Users/联想电脑/Desktop/SOA/项目/musicbridge-backend/src/main/java/com/musicbridge/provider/manager/ProviderManager.java#L242-L277)）：

1. 单 Provider 返回空结果时，`attempt()` 生成 `ProviderException.noMatch`，调用日志记为 `NO_MATCH`（非失败、非成功）。
2. `executeSingle()` 记录 `lastEmptyResult` 后进入 `shouldSwitch()`；`NO_MATCH` 属于可切换错误，于是尝试**下一个候选 Provider**。
3. Mock 若被启用，它只是候选列表中的普通一员（`priority=999`，排在 AudD 之后），与“回落冒充”不同——它是显式配置的候选，而不是无匹配处理器；禁用后它根本不在候选集内。
4. 所有候选都无结果时，循环结束并 `throw lastError`（`NO_MATCH`），不会构造任何候选。

**新增验证**：[AuddProviderRoutingTest.java](file:///c:/Users/联想电脑/Desktop/SOA/项目/musicbridge-backend/src/test/java/com/musicbridge/provider/audd/AuddProviderRoutingTest.java) 新增 `auddNoMatchWithMockDisabledStaysNoMatchAndInventsNoCandidate`：注册表只含 AudD（等价于 Mock 被显式禁用），AudD 返回 `{"status":"success","result":null}`，断言

- 抛出 `ProviderException` 且 `errorCode()==NO_MATCH`；
- 只有 1 次物理上传；
- `provider_call_log` 中 audd 行为 `NO_MATCH`；
- 不产生任何候选。

### A3 Mock 禁用后系统仍能正确处理无匹配

- 任务级：`RecognitionWorker` 把 `NO_MATCH` 映射为任务终态 `NO_MATCH`，属正常结果而非错误，不返回 HTTP 错误码（`RecognitionWorkerTest.noMatchIsTerminalButNotAnError`）。
- 接口级：提交端点只做能力预检；`hasAvailableRecognitionProvider(RAW_AUDIO)` 复用 `selectCandidates()`（含 `checkConfig` 与熔断判断），Mock 关闭且 AudD 已启用时仍返回可用，任务能正常执行并落到 `NO_MATCH`。
- 缓存：无匹配写入负缓存（`cacheNegative`），避免同一片段重复消耗真实额度。

### A4 Mock 候选入库限制

- 桌面端：`musicbridge-desktop/electron/recognition-policy.ts` 的 `isMockProvider()` 以 `mock-` 前缀判定，`App.tsx` 对 Mock 候选禁用确认按钮并提示「Mock 结果禁止入库」；`tests/recognition-policy.test.cjs` 第 5 项「Mock 候选禁止确认入库」为运行时证据。
- 后端（Phase 1.10 已修复）：[RecognitionConfirmService.java](file:///c:/Users/联想电脑/Desktop/SOA/项目/musicbridge-backend/src/main/java/com/musicbridge/recognition/RecognitionConfirmService.java#L68-L76) 在任务归属/过期/状态校验之后、任何写库动作之前，对 `task.providerId()` 以 `mock-` 开头（大小写不敏感）的任务返回 403 `MOCK_RESULT_NOT_CONFIRMABLE`；因此直接调用 API 也无法把 Mock 结果写入正式曲库。
- 保留既有语义：跨用户仍 404、非 `SUCCEEDED` 仍 409（Mock 判定只在状态合法后才生效）。
- 证据：`RecognitionConfirmServiceTest` 4 项、`RecognitionApiTest.confirmMockProviderTaskReturns403AndWritesNothing`、`LibraryConfirmMySqlTest.mockProviderTaskIsRejectedAndWritesNoRowInAnyTable`；另有一次真实进程 + curl 实测（见 Phase 1.10 报告）。

### A5 其他隐式 Mock 回退路径排查

| 排查对象 | 结论 |
| --- | --- |
| `ProviderRegistry` | 仅 local/test 放行 `mock-*`，其余 profile 启动失败；无默认注入 |
| `ProviderManager` | 无 Mock 特判；只按 `enabled`/`priority`/能力/熔断/冷却选路 |
| `RecognitionWorker` | 无 Mock 分支；异常映射与 Provider 类型无关 |
| `application.yml` | `mock-*` 未写 `enabled`（默认 `false`），只有 local profile 显式开启 |
| `application-remote.yml` | 5 个 `mock-*` 显式 `enabled: false` |
| 桌面端 | Mock 判定只用于“禁止入库”展示，不参与提交/识别请求构造 |

结论：Mock 的启用入口只有配置文件与同名环境变量两处，无其他隐式回退。

## 2. 检查项 B：AudD 配置与请求

### B1 密钥来源与不落盘

- 唯一配置项：`musicbridge.providers.entries.audd.api-key: ${AUDD_API_KEY:}`（[application.yml](file:///c:/Users/联想电脑/Desktop/SOA/项目/musicbridge-backend/src/main/resources/application.yml#L139-L147)）。仓库内无任何真实密钥值。
- 读取路径：[AuddRecognitionProvider.java](file:///c:/Users/联想电脑/Desktop/SOA/项目/musicbridge-backend/src/main/java/com/musicbridge/provider/audd/AuddRecognitionProvider.java#L95-L98) 只从 `properties.settingFor("audd").getApiKey()` 取值；为空时抛 `CONFIG_ERROR` 且不发起请求；`checkConfig()` 同样只判空。
- 密钥不进入 URL、不进入查询串：`RestClientAuddApiClient` 用 multipart 字段 `api_token` 提交。
- 历史检查：`git log -S 'api-key:'` 仅命中初始提交的占位符；未发现被跟踪的 `.env`/`secret`/`credential` 文件。

### B2 密钥不出现在日志、异常、前端与提交记录

| 面 | 结论 |
| --- | --- |
| 日志 | `AuddRecognitionProvider`、`RestClientAuddApiClient` 内无任何 `log.*` 调用（本阶段重新检索确认） |
| 异常文案 | 统一为 `AudD 返回 HTTP <status>` / `AudD 调用异常` / `缺少 AudD api-key`，不含 token 与响应体 |
| 调用日志 | 只落 provider/能力/结果/耗时/重试次数/估算成本，无请求头与 body |
| 管理端 | `ProviderStatusDTO` 字段为 providerId/capability/enabled/priority/configReady/missingConfigItems/circuitState/runtimeDisabled…，**不含 apiKey** |
| 前端 | 桌面端只持有后端会话令牌，不接触 Provider 密钥；`/v3/api-docs` 无密钥字段 |
| 提交记录 | 本次仅新增测试与文档，无密钥、无账号、无主机地址 |

### B3 只接收 RAW_AUDIO，指纹不路由到 AudD

- 能力声明：`DefaultRecognitionCapabilities(Set.of(RAW_AUDIO), false, false, false)`，`maxAudioDurationSeconds()=12`。
- 入口校验：`inputType != RAW_AUDIO` 直接抛 `UNSUPPORTED_INPUT`，不发起 HTTP 调用。
- 测试：`AuddRecognitionProviderTest.declaresRawAudioOnlyCapability`、`rejectsFingerprintRequestWithoutCallingHttp`；选路层 `AuddProviderRoutingTest.fingerprintIsNeverRoutedToAudd`。

### B4 超过 12 秒显式拒绝、不截断

[AuddRecognitionProvider.java](file:///c:/Users/联想电脑/Desktop/SOA/项目/musicbridge-backend/src/main/java/com/musicbridge/provider/audd/AuddRecognitionProvider.java#L103-L108)：时长优先取 `request.audioDuration()`，回退到片段元数据；`> 12000ms` 抛 `UNSUPPORTED_INPUT`，绝不裁剪后上传；恰好 12 秒放行。测试：`rejectsClipLongerThanTwelveSecondsExplicitly`、`acceptsClipExactlyTwelveSeconds`。

> 说明：这是**我方**的显式拒绝策略；AudD 服务端对超长音频究竟报错还是自行截取 12 秒，属服务端行为，只能由真实请求确认（见第 4 节第 2 项）。

### B5 超时、重试、切换与无限重试

| 约束 | 实现位置 | 取值 |
| --- | --- | --- |
| 单次调用超时 | `ProviderManager.attempt()` 用 `callExecutor.call(Duration.ofMillis(setting.getTimeoutMs()))` | `audd.timeout-ms=30000` |
| 传输层超时 | `RestClientAuddApiClient.defaultBuilder()` | connect 5s / read 30s |
| 单 Provider 最大重试 | `min(setting.maxRetries, policy.maxRetries)` | 3（即最多 4 次物理调用） |
| 429 重试 | `canRetry`：`RATE_LIMITED → retry == 0` | 最多额外 1 次 |
| 其他错误 | `canRetry` 返回 false | 不重试，只走切换 |
| 退避 | `backoff()`：429 遵守 `Retry-After`（无值用 60000ms）并加 ≤30% 抖动；5xx/超时指数退避（基数 200ms，上限按 `retry<5` 封顶） | — |
| 切换 | `shouldSwitch()`：`CONFIG_ERROR/AUTH_INVALID` 不切；`PERMISSION_DENIED` 仅非账号级可切；`RATE_LIMITED` 需 `Retry-After > 10000ms`；其余可切 | 阈值 `retry-after-switch-threshold-ms=10000` |
| 无限重试 | 无。`retry` 单调递增且每次循环入口 `ctx.budget().tryConsumeCall()`，预算耗尽立即抛 `ProviderBudgetExhaustedException` | — |

适配器自身不重试（`AuddRecognitionProvider` 捕获 `RuntimeException` 仅做归一），重试决策只存在于 `ProviderManager`，因此不会出现“两层重试相乘”导致的意外放大。

## 3. 检查项 C：预算与调用日志

| 约束 | 配置值 | 代码位置 | 验证测试 |
| --- | --- | --- | --- |
| 单任务外部调用 ≤5 | `max-external-calls-per-task: 5` | `CallBudget.tryConsumeCall()`，在每次物理调用前扣减 | `ProviderManagerRoutingTest.totalExternalCallBudgetCapsRetries`、`RecognitionWorkerTest.defaultBudgetMatchesContractFiveAndTwo` |
| 单任务切换 ≤2 | `max-switches-per-task: 2` | `executeSingle()` 切换前 `tryConsumeSwitch()` | `stopsSwitchingWhenBudgetIsExhausted` |
| 单 Provider ≤4 次尝试 | `max-retries: 3` | `attempt()` 的 `retry < maxRetries` | `retriesTemporaryFailureOnePlusThreeTimesAtMost` |
| 429 最多重试 1 次 | — | `canRetry`: `retry == 0` | `rateLimitedRetriesOnceAndSwitchesWhenRetryAfterExceedsThreshold`、`rateLimitedDoesNotSwitchWhenRetryAfterIsShort` |
| 熔断 3 次 / 60 秒 | `circuit-failure-threshold: 3`、`circuit-open-ms: 60000`、`half-open-permits: 1` | `CircuitBreaker` + `handleFailure()` | `opensCircuitAfterConsecutiveFailuresAndSkipsProvider` |
| 每次物理调用一行日志 | — | `attempt()` 中成功/无匹配/超时/失败/本地限流拒绝五个分支都调用 `recordCallLog(...)` | `rawAudioRoutesToAuddAndWritesCallLog`、`retriesProduceOneBilledLogRowPerPhysicalAttempt`（4 次上传 = 4 行） |
| 日志写入失败不影响识别 | — | 记录器内部降级 | `providerCallLogFailureDoesNotBreakRecognition` |
| 未知费用 `NULL` | `cost-per-unit` 缺省为 `null` | `CostEstimator.estimate()` → `estimated_cost=NULL` | `unknownCostIsRecordedAsNull`、`shippedConfigExpressesKnownCostAndDefaultsToUnknown` |
| 预算耗尽后不再发起请求 | — | 循环入口扣预算，耗尽抛异常 → 任务 `BUDGET_EXCEEDED` | `budgetExhaustionBecomesBudgetExceeded`、`budgetComesFromProviderPolicyConfiguration` |
| 成本已知值 | `audd.cost-per-unit: 0.005` | 每次调用按 `requestUnits`（识别为 1）估算 | 配置绑定测试 |

补充口径：
- 预算计数是**跨 Provider 共享**的：AudD 用掉 4 次，则剩余候选最多再用 1 次。
- 重试与切换会重复产生调用日志与重复计费，但都被单任务 5 次总预算封顶；这一点在 Phase 1.8 已有实测（4 行日志）。
- 任务总时限 `task-timeout-ms: 60000` 与 Provider 超时 30 秒/单次叠加，最坏情况下由总时限兜底，任务落 `FAILED/TIMEOUT`。

## 4. 检查项 D：真实响应验证清单（7 类）

来源标注说明：
- **官方文档**：本次**未重新核对** AudD 官方文档，表格中不据此下结论；
- **代码推断**：来自当前适配器与 `ProviderManager` 的实现与单元测试（使用模拟 HTTP 响应）；
- **真实请求验证**：本次 **0 次**，全部待授权后执行。

| # | 场景 | 触发方式 | 需在真实调用中确认什么 | 当前证据来源 | 本次真实验证 |
| --- | --- | --- | --- | --- | --- |
| 1 | 正常识别 | 一段 5–12 秒、可识别的流行曲片段 | 响应是否含 `status=success` 与 `result.title`；`artists` 为数组还是单值 `artist`；`duration` 单位是否秒；`apple_music/spotify/deezer.id`、`isrc` 是否按 `return` 参数返回；候选标题/歌手是否可直接入库 | 代码推断（`parse()` 兼容数组与单值、时间单位按秒、ID 走 `externalIds()`）+ 模拟响应测试 | 待执行 |
| 2 | 无匹配 | 噪声/静音/无版权曲目片段 | `result` 是否为 `null` 或空对象；是否可能返回 `status=success` + 空标题；`NO_MATCH` 是否仍计费 | 代码推断（`result=null` → 空结果；空标题亦按无匹配）+ 新增测试 | 待执行 |
| 3 | 鉴权失败 | 使用无效/已撤销 token | HTTP 状态是否为 401 而非 200+`status=error`；错误体是否含可用于区分的 `error_code`；失败是否计费 | 代码推断（401→`AUTH_INVALID`，停用 Provider，不切换不重试） | 待执行 |
| 4 | 额度不足 | 用尽免费额度或余额不足 | 返回 402、403 还是 200+`error_code`；`error_code` 具体取值；额度类错误是否允许切换 Provider | 代码推断（402→`QUOTA_EXCEEDED` 冷却 1 小时；403→`PERMISSION_DENIED` 按账号级停用；`status=error` 一律 `TEMPORARY_UNAVAILABLE`）。**无 402/403 映射单元测试** | 待执行 |
| 5 | 限流 | 短时间高频调用触发 429 | 是否返回 `Retry-After`、单位是秒还是 HTTP-date；429 是否计费；恢复窗口多长 | 代码推断（`Retry-After` 仅解析秒数，非法值回落 60000ms；仅额外重试 1 次；`Retry-After>10s` 才切换）+ 模拟 429 测试 | 待执行 |
| 6 | 网络超时 | 弱网/丢包，或在服务端慢响应时压测 | 30 秒 read timeout 与 60 秒任务时限的实际关系；超时是否计费；超时后切到下一个 Provider 是否可行（当前无其他真实识别 Provider） | 代码推断（连接 5s/读 30s；超时→`TEMPORARY_UNAVAILABLE`，最多 4 次后切换；无候选则任务 `provider_unavailable`）+ 模拟超时测试 | 待执行 |
| 7 | 费用对账 | 一组受控调用后比对账单 | 单次调用实际计价单位（按次/按秒/按时长档）；`0.005` 假设是否成立；失败与无匹配是否计费；`provider_call_log` 行数与 `estimated_cost` 合计能否与 AudD 控制台用量对齐 | 代码推断（每次物理调用 1 行、`estimated_cost=cost-per-unit×units`）。**`0.005` 为调研假设值，未与真实账单核对** | 待执行 |

执行建议（授权后）：
1. 先做第 2、3 项（无匹配、鉴权失败），这两项最容易在低额度下确认“失败是否计费”。
2. 再做第 1 项，固定使用 5–12 秒片段，记录 `provider_call_log` 的 `latency_ms`、`outcome`、`estimated_cost`。
3. 第 4、5 项需谨慎：额度耗尽或触发限流可能影响账号后续可用性，建议在独立测试账号上进行。
4. 第 6 项用本机限速/断网模拟，不主动对 AudD 压测。
5. 第 7 项以“调用次数 × 单价”与账单日终对账，差异记入本文件后续更新。

## 5. 是否已具备真实联调条件

**结论：具备（代码与配置层面），但需满足 4 个前置条件并获得授权。**

| 前置条件 | 现状 | 说明 |
| --- | --- | --- |
| 1. 显式禁用 Mock | 需人工设置环境变量 | `MUSICBRIDGE_PROVIDERS_ENTRIES_MOCK_RECOGNITION_ENABLED=false`；否则无匹配会被 Mock 覆盖 |
| 2. 启用 AudD | 需人工设置 | `MUSICBRIDGE_PROVIDERS_ENTRIES_AUDD_ENABLED=true`（仓库默认 `false`） |
| 3. 注入真实 Key | 需人工设置 | `AUDD_API_KEY` 只写环境变量；缺失时 AudD 自动退出选路，任务以 `provider_unavailable` 失败 |
| 4. 独立测试账号/额度 | 未创建、未购买 | 本阶段按要求未注册、未购买 |

不满足任一条件时的行为都是“安全失败”：不会发起真实请求（条件 3 缺失）、不会污染证据（条件 1 缺失时只是证据无效，不会伪造成功），也不会破坏既有接口契约。

## 6. 本阶段实际执行

| 项 | 命令 | 结果 |
| --- | --- | --- |
| 后端完整测试 | `.\mvnw.cmd -B clean test`（`MB_RUN_MYSQL_IT=true`、`MYSQL_TEST_*` 指向 `musicbridge_test`） | `Tests run: 248, Failures: 0, Errors: 0, Skipped: 0`，`BUILD SUCCESS` |
| 桌面端测试 | `npm test` | 7 项通过（含 Mock 候选禁止入库） |
| 桌面端类型检查 | `npm run typecheck` | 通过，无错误 |
| 桌面端构建 | `npm run build` | 成功，vite 产物生成 |
| 敏感信息检查 | `git diff` / `git grep` / `git log -S` | 无密钥、无账号、无主机地址、无调试残留 |
| 真实 AudD 调用 | — | **0 次**（未注册、未购买、未使用真实 Key） |

本批代码变更：`AuddProviderRoutingTest` 新增 1 项测试（无匹配不伪造候选），其余为文档更新。

## 7. 尚未验证的风险

| # | 风险 | 影响 | 当前缓解 |
| --- | --- | --- | --- |
| 1 | 真实成功响应字段与实现假设不完全一致（如 `artists` 结构、`duration` 单位、ID 字段名） | 候选标题/歌手/时长解析为空或错位，可能被判为无匹配 | 解析对缺失字段容错、空标题按无匹配；仍需真实响应核对 |
| 2 | 402/403/400/404 等状态映射只有代码、无单元测试 | 真实错误体与预期不符时错误归类可能不准 | 均归入可切换或可停用类别，不穿透 HTTP 契约 |
| 3 | `status=error` 的 `error_code` 表未核实，统一按 `TEMPORARY_UNAVAILABLE` 处理 | 额度类错误可能被当作临时故障重试，浪费额度（受 5 次封顶） | 预算封顶 + 熔断；真实联调时需记录 `providerErrorCode` 后校正映射 |
| 4 | `cost-per-unit=0.005` 为调研假设，未与真实账单核对 | `estimated_cost` 合计与账单不一致，对账失败 | 未知费用写 `NULL` 而非猜值；对账差异需实测后回填 |
| 5 | 12 秒限制是客户端策略，服务端真实行为未知 | 若服务端自行截断，我方“拒绝”策略可能过于严格；若服务端拒绝，需确认错误码 | 显式拒绝而非静默截断，行为可解释 |
| 6 | 30 秒读超时与 60 秒任务时限的叠加在真实网络下未压测 | 弱网下可能出现“单次超时耗尽预算”导致任务失败 | 预算 + 任务时限兜底，失败可见 |
| 7 | ~~后端确认接口不校验 Provider 来源~~ | 已在 Phase 1.10 修复：`mock-*` 任务确认返回 403，且拒绝时不产生任何曲库写入与事件 | 服务层拦截 + 单测/接口/MySQL 测试 + curl 实测 |
| 8 | 无第二个真实识别 Provider | AudD 失败后无可切换目标，降级链实际只有 Mock 或空 | 已由配置表达（ACRCloud 未实现）；联调时需预期“失败即任务失败” |

## 8. 下一步（需用户明确授权）

1. 用户自行在 AudD 控制台注册并获取测试 Key，**只通过环境变量注入**，不粘贴到对话或提交到仓库。
2. 按第 4 节清单逐项执行真实调用，记录每次的 `provider_call_log` 行（`outcome`、`latency_ms`、`retry_count`、`estimated_cost`、`provider_error_code`）。
3. 用控制台用量/账单核对第 7 项，差异回填本文件。
4. 依据真实结果校正错误码映射与成本假设（如需改代码，单独作为一批提交）。

> 本阶段到此为止：**未消耗 AudD 额度**，等待用户明确授权后才进入真实 API 调用阶段。
