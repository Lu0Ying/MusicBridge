# 真实 Provider 接入方案（AudD 主选 / ACRCloud 备选）

> 状态：**纯方案文档，未注册账号、未付费、未使用任何真实 API Key；仓库内无 AudD/ACRCloud adapter 实现。**
> 本文不修改已冻结契约，也不把 Mock 结果当作真实接入证据。
>
> 证据标注：
> - 【调研结论】来自 [`MusicBridge-第一阶段调研报告.md`](MusicBridge-第一阶段调研报告.md)，已核实；
> - 【官方文档】来自服务商官方文档，接入前需按最新版复核；
> - 【现状】来自当前仓库代码与配置；
> - 【待实测】必须用真实账号与样本验证后才能确认。

## 1. 接入前置条件

### 1.1 AudD（主选）

| 项 | 结论 | 证据 |
| --- | --- | --- |
| 账号 | 注册 AudD 账号并创建 API token；Indie 档无需企业资质 | 【官方文档】 |
| 密钥 | `api_token`，只放服务端环境变量 `AUDD_API_KEY` | 配置项已存在：`musicbridge.providers.entries.audd.api-key: ${AUDD_API_KEY:}`【现状】 |
| 计费档位 | Free trial：300 次 / 14 天；test token：10 次 / 天；Indie：$5/月含 1,000 次，超出 $5/1,000 | 【调研结论】 |
| 其他档位 | Startup $450/月/100,000 次；Pro $850/月/200,000 次；Enterprise 按每 12 秒音频计 1 次 | 【调研结论】 |
| 流监控 | $45/路/月，输入必须是**可访问的音频流 URL**，不等同桌面 WASAPI Loopback 采集 | 【调研结论】 |
| 输入限制 | 标准接口只分析**前 12 秒**；支持文件上传或可访问 URL | 【调研结论】 |
| 容量提示 | 免费试用与 test token 只适合联调，不能作为容量规划依据 | 【调研结论】 |
| 音频外发 | 必须在上传前校验 `UploadConsent`；请求只携带 `consentId`，由后端换取片段；撤销授权后停止外发 | 【调研结论】 |

### 1.2 ACRCloud（备选）

| 项 | 结论 | 证据 |
| --- | --- | --- |
| 账号/资质 | 需开通账号；是否要求企业资质**未核实** | 【未验】 |
| 密钥 | `access_key` + `access_secret` + `host`，HMAC 签名；密钥只放服务端 | 【官方文档】 |
| 输入限制 | 音频文件或已提取指纹；建议样本短于 15 秒、单样本 < 5 MB | 【官方文档】 |
| 计费/额度 | **未取得官方额度原文，不作数字结论**；接入前必须重新确认 | 【未验】 |
| 指纹兼容性 | ACRCloud 指纹接口使用其自有算法；桌面端现有 Chromaprint 指纹不能直接复用 | 【官方文档】+【待实测】 |
| 实测状态 | 未开通、未上传样本；准确率与中文覆盖未实测 | 【未验】 |

### 1.3 密钥与凭据规则

- 只允许通过环境变量注入，仓库中只保留 `${...}` 占位，不写真实值。
- 后端独占密钥；桌面端、日志、错误响应、`provider_call_log` 均不得出现密钥或签名原文。
- 缺失密钥时 `checkConfig()` 必须返回缺失项，`ProviderManager` 将 Provider 标记为 `CONFIG_ERROR` 并停用，不发起任何调度。
- 日志排查要求：`grep` 源码与运行时日志不得命中 `AUDD_API_KEY`/`ACRCLOUD_ACCESS_SECRET` 的值；`ProviderAdminController` 只允许展示“已配置/缺失”，不回显内容。
- **本批不申请任何真实密钥**；以下环境变量名仅为接入时的约定。

| 环境变量 | 用途 | 是否已存在 |
| --- | --- | --- |
| `AUDD_API_KEY` | AudD `api_token` | 已存在【现状】 |
| `ACRCLOUD_ACCESS_KEY` | ACRCloud access key | 已存在【现状】 |
| `ACRCLOUD_ACCESS_SECRET` | ACRCloud access secret | **不存在，接入时新增** |
| `ACRCLOUD_HOST` | ACRCloud 区域 host | 已存在（映射到 `base-url`）【现状】 |

## 2. 接口适配清单

### 2.1 现有契约与职责边界

`RecognitionProvider.recognize(RecognitionRequest, RequestContext)` 只负责：请求字段映射、HTTP 调用、响应归一化、把异常翻译为 `ProviderErrorCode`。
选择、预算、重试、切换、熔断、成本统计与 `provider_call_log` 写入均由 `ProviderManager` 负责，adapter 不得自行重试或另建计数。【现状】

| 现有能力 | 说明 |
| --- | --- |
| `capabilities().inputTypes()` | 声明支持的输入类型；不支持的类型不会被调用 |
| `capabilities().returnsIsrc()` | 是否稳定返回 ISRC |
| `capabilities().supportsLanguageHint()` | 是否支持语言提示 |
| `capabilities().supportsStreamUrl()` | 是否支持可访问音频流 URL（不代表本机采集） |
| `maxAudioDurationSeconds()` | 默认 12 秒，AudD 标准接口按此实现 |

### 2.2 输入类型支持矩阵

| Provider | RAW_AUDIO | AUDIO_FINGERPRINT | 说明 |
| --- | --- | --- | --- |
| AudD | 支持 | **不支持** | 标准接口只接受音频文件/URL；`supports(AUDIO_FINGERPRINT)` 必须为 `false`，避免先失败再切换【调研结论】 |
| ACRCloud | 支持 | 仅其自有指纹 | Chromaprint 指纹不能直接送 ACRCloud；未验证前 `AUDIO_FINGERPRINT` 按不支持处理【待实测】 |
| AcoustID | 不支持 | 支持 Chromaprint | 现有指纹链路补充，不属于本批接入范围 |
| Mock | 按配置 | 按配置 | 仅 local/test，禁止作为真实接入证据【现状】 |

时长处理建议：
- 应用层片段接收上限 12 秒、产品层约 10 秒；adapter 仅上传前 12 秒，不拼接、不升采样。【调研结论】
- 若未来放开更长片段，adapter 必须显式截断到前 12 秒并记录告警，不得让服务商静默截断导致预期偏差。【待实测】

### 2.3 请求字段映射（AudD）

| 现有字段 | AudD 请求 | 说明 |
| --- | --- | --- |
| `inputType=RAW_AUDIO` | `POST https://api.audd.io/`，`multipart/form-data` | 使用后端已保存片段，不接受客户端路径【现状】 |
| `clipId` | `file` 字段（后端读取片段后上传） | 不得把 `clipId` 当公网 URL |
| `consentId` | 不发送 | 由 `RecognitionWorker` 在调用前校验授权【现状】 |
| `languageHint` | 不发送 | AudD 标准接口未声明该参数，不假设支持【官方文档】 |
| `fingerprint` | 不适用 | AudD 不支持 Chromaprint |
| `audioDuration` | 仅用于 adapter 侧 12 秒校验 | 不作为请求参数 |
| — | `api_token` | 从 `AUDD_API_KEY` 注入，禁止落日志 |
| — | `return` | 可选，按需请求 `timecode,apple_music,spotify,deezer`；以官方文档为准【官方文档】 |

计费单位：一次识别请求 = 1 个 `requestUnits`，对应 1 个 12 秒计费单位；`provider_call_log.call_count` 仍为 1，与任务 `external_calls` 同口径。【现状+调研结论】

### 2.4 响应字段映射（AudD）

| AudD 响应字段 | `RecognitionCandidate` | 规则 |
| --- | --- | --- |
| `status=success` 且 `result=null` | 无候选 | 归一化为 `ProviderErrorCode.NO_MATCH`，不是错误 |
| `result.artist` | `artists=[artist]` | 缺失时为空列表，不伪造 |
| `result.title` | `title` | 必填；为空按无匹配处理 |
| `result.album` | `album` | 可空 |
| `result.release_date` | `candidateReleaseHint` | 仅当可解析为 `LocalDate`；它只是提示，不是权威发行日期【现状】 |
| `result.timecode` | 不进入业务字段 | 可放受控调试信息；普通日志与数据库不落原文 |
| `result.song_link` | 不进入业务字段 | 第三方 URL 可能含追踪参数，默认丢弃 |
| `result.apple_music.id` | `externalIds["ITUNES_ID"]` | 仅在确认服务白名单内可用于 `external_ref` |
| `result.spotify.id` | `externalIds["SPOTIFY_ID"]` | 同上 |
| `result.deezer.id` | `externalIds["DEEZER_ID"]`（可选） | 不在确认服务白名单，仅保留在候选，不写 `external_ref` |
| 响应的 `duration` | `duration` | AudD 标准响应未提供曲目时长时写 `null`，不得估算【待实测】 |
| 响应置信度 | `confidence` | AudD 标准接口未提供数值分数时写 `null`，不得编造【待实测】 |
| ISRC | `externalIds["ISRC"]` | 只有确认响应实际返回时才映射；否则 `returnsIsrc=false`【待实测】 |

成功识别后仍走现有链路：任务 `SUCCEEDED` → 用户确认 → Work 占位/Recording/`external_ref`/`user_library`。adapter 不得直接写库。【现状】

### 2.5 错误码映射

Provider 归一化错误码见 `ProviderErrorCode`（8 类）【现状】；任务级错误码见 `RECOGNITIONS_CONTRACT.md` §6【现状】。

| 场景 | ProviderErrorCode | 任务级 errorCode | 重试 | 切换 | 停用/熔断 |
| --- | --- | --- | --- | --- | --- |
| HTTP 401、token 失效、签名错误 | `AUTH_INVALID` | `PROVIDER_AUTH_INVALID` | 否 | 否 | 停用 Provider |
| HTTP 403 功能级权限 | `PERMISSION_DENIED` | `PROVIDER_PERMISSION_DENIED` | 否 | 预算允许时切换 | 功能级可冷却 |
| HTTP 403 账号级封禁 | `PERMISSION_DENIED` | `PROVIDER_PERMISSION_DENIED` | 否 | 否 | 停用 Provider |
| HTTP 429 | `RATE_LIMITED` | `PROVIDER_RATE_LIMITED` | 按 `Retry-After` 重试一次 | 等待超过 10 s 时切换 | 不熔断 |
| 配额/额度用尽 | `QUOTA_EXCEEDED` | `PROVIDER_QUOTA_EXCEEDED` | 否 | 预算允许时切换 | 配额冷却 1 h |
| 5xx、DNS、连接失败 | `TEMPORARY_UNAVAILABLE` | `PROVIDER_UNAVAILABLE` | 指数退避 | 是 | 连续 3 次失败熔断 |
| 调用超时 | `TEMPORARY_UNAVAILABLE` | `PROVIDER_UNAVAILABLE`（任务总时限耗尽时为 `TIMEOUT`） | 是 | 是 | 计入熔断 |
| 400/415、格式或输入不支持 | `UNSUPPORTED_INPUT` | `PROVIDER_UNAVAILABLE` 或任务 `FAILED` | 否 | 是 | 不熔断 |
| 200 且 `result=null` | `NO_MATCH` | 任务状态 `NO_MATCH`（`error=null`） | 否 | 预算允许时切换 | 不熔断、不停用 |
| 200 且 `status=error` | 按官方错误码表分类 | 对应 `PROVIDER_*` | 视分类 | 视分类 | 视分类 |

补充：
- AudD 在 HTTP 200 下的 `status=error` 具体错误码表**未在调研报告中核实**，接入时必须按官方文档逐项映射并保留 `providerErrorCode` 原值；未知码按 `TEMPORARY_UNAVAILABLE` 保守处理并告警。【待实测】
- `NO_MATCH` 不是故障，不触发熔断、不停用 Provider；负缓存窗口沿用契约 10 分钟。【现状】

### 2.6 超时与重试建议

| 项 | 现状 | 建议值 | 理由 |
| --- | --- | --- | --- |
| `audd.timeout-ms` | 30000 | 8000–10000 | 单任务总时限 60 s，单 Provider 占 30 s 会挤压重试与切换 |
| `audd.max-retries` | 未单独配置（继承全局 3） | 1 | 重试会产生真实费用，且预算仅 5 次 |
| 全局 `policy.max-external-calls-per-task` | 5 | 保持 | 契约冻结 |
| 全局 `policy.max-switches-per-task` | 2 | 保持 | 契约冻结 |
| 429 重试 | 按 `Retry-After` 重试一次 | `Retry-After ≤ 10 s` 时原地重试，否则切换 | 避免长时间占用任务总时限 |
| AUTH/CONFIG/QUOTA/NO_MATCH/UNSUPPORTED | 不重试 | 保持 | 重试无意义且可能扩大影响 |

以上仅为接入建议；本批不修改配置与代码。

## 3. 配置项清单

### 3.1 识别 Provider 配置

| 配置键 | 默认值 | 取值范围 | 说明 |
| --- | --- | --- | --- |
| `musicbridge.providers.entries.audd.enabled` | `false` | `true/false` | 真实调用总开关；默认关闭 |
| `...audd.priority` | `100` | 整数，越小越优先 | 与 Mock 999 共存时真实 Provider 优先 |
| `...audd.timeout-ms` | `30000` | 1000–60000 | 建议接入时降到 8000–10000 |
| `...audd.max-retries` | 未配置 → 全局 3 | 0–3 | 建议显式设 1 |
| `...audd.requests-per-second` | `5` | >0 | 按账号实际限流调整；当前值未经官方核实【待实测】 |
| `...audd.burst-capacity` | `5` | ≥1 | 同上 |
| `...audd.cost-per-unit` | `0.005` | ≥0 | 美元/次（一次 12 秒）；对应 Indie 档 $5/1,000 |
| `...audd.api-key` | `${AUDD_API_KEY:}` | — | 只从环境变量注入 |
| `...acrcloud.enabled` | `false` | `true/false` | 备选开关 |
| `...acrcloud.priority` | `110` | 整数 | Phase 1.7 已从 90 调整为 110，确保两者同时启用时 AudD 先于 ACRCloud |
| `...acrcloud.timeout-ms` | 未配置 → 15000 | 1000–60000 | 接入时显式配置 |
| `...acrcloud.cost-per-unit` | `0` | ≥0 | 价格未核实；填 0 会显示为“已知 0”，接入前必须确认后填写 |
| `...acrcloud.api-key` | `${ACRCLOUD_ACCESS_KEY:}` | — | 只从环境变量注入 |
| `...acrcloud.base-url` | `${ACRCLOUD_HOST:}` | — | 区域 host |
| ACRCloud secret | **无对应配置项** | — | 需在接入批次为 `ProviderSetting` 新增 secret 字段或独立配置；本批不实现 |

### 3.2 全局策略（保持契约冻结值）

| 配置键 | 默认值 | 说明 |
| --- | --- | --- |
| `musicbridge.providers.policy.max-external-calls-per-task` | 5 | 单任务外部调用上限 |
| `musicbridge.providers.policy.max-switches-per-task` | 2 | 单任务切换上限 |
| `musicbridge.providers.policy.max-retries` | 3 | 单 Provider 重试上限 |
| `musicbridge.providers.policy.retry-base-ms` | 200 | 指数退避基数 |
| `musicbridge.providers.policy.circuit-failure-threshold` | 3 | 熔断阈值 |
| `musicbridge.providers.policy.circuit-open-ms` | 60000 | 熔断打开时长 |
| `musicbridge.providers.policy.retry-after-switch-threshold-ms` | 10000 | 429 等待超过该值则切换 |
| `musicbridge.providers.policy.default-retry-after-ms` | 60000 | 未返回 `Retry-After` 时的默认等待 |
| `musicbridge.providers.probe-enabled` | false | 主动探测默认关闭，避免产生计费 |

### 3.3 不改代码的切换与停用

- **启用 AudD**：设置 `AUDD_API_KEY`，把 `audd.enabled` 改为 `true`，重启后端。当前配置不支持热刷新。【现状】
- **停用 AudD**：`audd.enabled=false` 并重启；或移除密钥后重启，`checkConfig()` 会以 `CONFIG_ERROR` 停用。
- **主备切换**：只调整 `priority`（越小越优先）并重启；AudD 主选时建议 `audd=100`、`acrcloud=110`。
- **Mock 与真实共存**：
  - local/test：Mock 保留（优先级 999），真实 Provider 优先；无密钥时 Mock 兜底。
  - remote/生产：必须确认 Mock 守卫生效（仅 local/test 允许启用 mock-*），不得把 Mock 结果当真实识别。
- **按输入类型分流**：`AUDIO_FINGERPRINT` 只会路由到声明支持该类型的 Provider；AudD 声明不支持，因此不会收到指纹请求。
- **回滚**：把 `enabled` 改回 `false` 并重启即可，无数据库迁移与数据副作用。

## 4. 验收清单（接入后逐条勾选）

> 每条都必须以真实账号、真实样本、真实数据库记录为证据；Mock 结果不计入。

### A. 前置与安全

- [ ] A1 账号与套餐确认：AudD 档位、额度、单价与官方页面一致；ACRCloud 额度/价格已取得官方原文
- [ ] A2 密钥仅存在于服务端环境变量，`git grep`、构建产物与日志均无明文
- [ ] A3 `GET /api/v1/admin/providers` 只显示配置状态，不回显密钥
- [ ] A4 `provider_call_log` 不含音频、指纹原文、Key、签名或完整第三方响应
- [ ] A5 未启用真实 Provider 时，remote 提交仍返回 `503 PROVIDER_UNAVAILABLE`（回归）

### B. 功能正确性

- [ ] B1 真实调用成功：RAW_AUDIO 10 秒样本（中文流行、英文各一）返回 `SUCCEEDED` 与候选
- [ ] B2 字段映射正确：`title/artists/album/releaseHint/externalIds` 与响应一致；缺失字段为 `null`/空，不伪造
- [ ] B3 无匹配：静音/噪声样本返回任务 `NO_MATCH`，`error=null`，不产生候选
- [ ] B4 12 秒限制：超过 12 秒的输入被截断或拒绝，行为符合文档且无静默偏差
- [ ] B5 确认链路：真实候选可确认入库，四层写入与 `CONFIRMED`/`ADDED_TO_LIBRARY` 事件正常

### C. 错误与降级

- [ ] C1 鉴权失败：错误 token → 任务 `FAILED(PROVIDER_AUTH_INVALID)`，Provider 停用，不重试、不切换
- [ ] C2 403：区分功能级与账号级；功能级可切换，账号级停用
- [ ] C3 429：返回 `PROVIDER_RATE_LIMITED`；`Retry-After ≤ 10 s` 重试一次，超过则切换
- [ ] C4 超时：调用超时 → 任务失败或切换，`provider_call_log.outcome=TIMEOUT`，熔断计数增加
- [ ] C5 Provider 切换：AudD 临时失败后切到 ACRCloud/AcoustID 成功；任务成功且切换次数 ≤2
- [ ] C6 预算：连续失败达到 5 次外部调用或 2 次切换后停止，任务 `FAILED(BUDGET_EXCEEDED)`
- [ ] C7 总时限：任务超过 60 s 终止为 `FAILED(TIMEOUT)`，不遗留 `RUNNING`

### D. 观测与成本

- [ ] D1 每次真实调用恰好一行 `provider_call_log`；`SUM(call_count)` 等于任务 `external_calls`
- [ ] D2 四类结果均出现并正确：`SUCCESS`/`NO_MATCH`/`FAILURE`/`TIMEOUT`
- [ ] D3 成本：已知单价按 `requestUnits × 单价` 落库；未知单价为 `NULL`，无估算值
- [ ] D4 切换行包含 `from_provider`/`to_provider`/`switch_reason`
- [ ] D5 写日志失败注入后，识曲任务仍正常完成，只有 `WARN`

### E. 路由与回归

- [ ] E1 Mock 与真实 Provider 共存时，local 优先真实、无密钥回落 Mock；remote 不启用 Mock
- [ ] E2 `AUDIO_FINGERPRINT` 不会路由到 AudD；只进入声明支持的 Provider
- [ ] E3 冻结契约未变：端点、状态机、错误码、幂等、四层写入均无变化
- [ ] E4 完整 `mvnw -B clean test`（`MB_RUN_MYSQL_IT=true`）全过，既有 216 项无回归
- [ ] E5 成本与调用次数可由 `provider_call_log` 与任务 `external_calls` 对账一致

## 5. 风险与未知

| 风险/未知 | 当前结论 | 性质 | 处理建议 |
| --- | --- | --- | --- |
| 中文流行曲覆盖率 | 调研仅验证 AudD 单样本识别成功，未做中文批量评测 | 【调研结论】+【待实测】 | 用同一批中文/英文/翻唱/现场样本对比 Top1 与延迟 |
| ACRCloud 准确率 | 未开通、未实测 | 【未验】 | 与 AudD 同样本对照后再决定备选优先级 |
| 12 秒截断 | 标准接口只分析前 12 秒 | 【调研结论】 | 只用于用户主动短片段识别；连续监听需另立项 |
| 计费口径 | AudD Indie $5/1,000；重试同样计费 | 【调研结论】 | 单 Provider 重试设 1；任务预算 5 次 |
| 试用额度 | 300 次/14 天、test token 10 次/天 | 【调研结论】 | 只用于联调，不作为容量依据 |
| ACRCloud 价格/额度 | 未取得官方原文，禁止引用数字 | 【未验】 | 接入前取得官方报价与条款原文 |
| AudD 错误码表 | `status=error` 的具体码未核实 | 【待实测】 | 接入时逐项建映射，保留 `providerErrorCode` |
| 指纹兼容 | AudD 不支持；ACRCloud 指纹为自有算法，Chromaprint 不能直接复用 | 【官方文档】+【待实测】 | 第一版只对 ACRCloud 开放 RAW_AUDIO；指纹走 AcoustID 补充 |
| ISRC/时长/置信度 | AudD 标准响应是否稳定提供未验证 | 【待实测】 | 缺失时写 `null`，不得推断 |
| 限流阈值 | 当前 `5 rps` 为配置假设，未经官方核实 | 【现状】+【待实测】 | 按账号实际额度调整，保留 429 退避 |
| 法务与条款 | 上传音频涉及用户授权、隐私与第三方条款；歌词/元数据再分发边界需评审 | 【风险】 | 上线前完成授权提示、隐私说明与条款评审 |
| Mock 误用 | Mock 可能被误当作真实识别证据 | 【现状】 | remote 禁用 mock-*，验收证据必须来自真实 Provider |
| 成本字段模型 | `ProviderSetting.costPerUnit` 缺省为 `null`（Phase 1.7 已改），落库 `estimated_cost=NULL`；显式 `0` 才表示免费 | 【现状】 | 接入前为各 Provider 显式填写单价 |

## 6. 明确不做

- 不注册账号、不购买套餐、不申请或使用任何真实 API Key。
- 不编写 AudD/ACRCloud adapter，不修改现有 Provider 代码与已冻结契约。
- 不接入连续流监控，不替换桌面采集方案。
- 不以 Mock 运行结果作为真实接入或识别准确率证据。
