# `/recognitions` 接口契约（冻结版 · Phase 1.3）

> 状态：**已实现（批次一 `b4181be`：提交/查询/异步执行/`RECOGNIZED` 事件；批次二：确认端点、四层实体写入、音乐库只读端点；A-02 五条已实测通过）**
> 冻结日期：2026-12-01
> 适用范围：Phase 1.3 识曲闭环（识别任务提交、轮询查询、结果确认入库）
> 基线：`MusicBridge-第一阶段调研报告.md` §8.2、§8.3、§8.5、§8.7、§8.10；现有 `RecognitionProvider` / `RecognitionRequest` / `RecognitionCandidate` / `RecognitionResult` / `ProviderManager` / `ProviderErrorCode`
> 体例参照：[`CLIPS_CONTRACT.md`](CLIPS_CONTRACT.md)
> 实现批次：批次一（`b4181be`）完成 V5 迁移、任务端点、异步 Worker、`RECOGNIZED` 事件与 Mock 隔离/预算配置收口；批次二完成确认端点、四层实体写入口与 `GET /api/v1/library/recordings` 只读端点。真实 Provider 接入与 `provider_call_log` 持久化仍单列，不在本阶段范围。

## 一、范围与端点总览

| 方法 | 路径 | 认证 | 成功码 | 归属 | 说明 |
| --- | --- | --- | --- | --- | --- |
| POST | `/api/v1/recognitions` | Bearer | 202（新建）/ 200（幂等复用） | 本阶段首批 | 创建异步识别任务，只引用 `clipId` 或指纹，不接收音频二进制 |
| GET | `/api/v1/recognitions/{recognitionId}` | Bearer | 200 | 本阶段首批 | 轮询任务状态与候选结果 |
| POST | `/api/v1/recognitions/{recognitionId}/confirm` | Bearer | 200 | 本阶段后段（与 A-02 四层实体端点同批，已实现） | 用户确认某候选，转入 Recording / 音乐库 |

设计取舍：确认端点**放在本阶段后段**，不放 Phase 1.4。理由：

1. Phase 0 验收 A-02（四层实体 OpenAPI）与 A-04（`/recognitions`）都标注「待 Phase 1.3」，且 A-02 的补齐理由写明"随 Track 入库与识曲结果确认端点一并补齐"；把确认端点推到 Phase 1.4 会让 A-02 继续悬空。
2. 确认动作是"识别成功 → `CONFIRMED` → `ADDED_TO_LIBRARY`"三段事件语义的落点（报告 §8.3 调用时序第 4 步），缺少它本阶段只能验证"识别"，不能验证"闭环"。
3. 但它依赖 `Work`/`Recording`/`Release`/`ReleaseTrack` 的写入口与 `user_library` 幂等写入，因此与 A-02 绑定为同一实现批次，排在本阶段任务端点之后，而不是单独一个新阶段。

`/recognitions` 不承担片段生命周期：不读音频字节、不删片段、不续期。片段过期按 `/clips` 契约处理。

## 二、POST `/api/v1/recognitions`

`Content-Type: application/json`

### 2.1 请求字段

| 字段 | 类型 | 必填 | 规则 |
| --- | --- | --- | --- |
| `inputType` | enum `RAW_AUDIO \| AUDIO_FINGERPRINT` | 是 | 缺失或非枚举值 → 400 `INVALID_INPUT` |
| `clipId` | string(UUID) | 仅 `RAW_AUDIO` | 必须是当前用户、未过期、`status=STORED` 的片段；跨用户/不存在/已过期统一 404 |
| `consentId` | string(UUID) | 仅 `RAW_AUDIO` | 必须与 `clip.consent_id` 一致，且本人、未撤销、未过期、`scope` 为 `RAW_AUDIO` 或 `CAPTURE_LOOPBACK`；否则 403（不存在或跨用户 404） |
| `fingerprint` | string | 仅 `AUDIO_FINGERPRINT` | Chromaprint 压缩指纹，Base64/Base64URL 字符集，长度 16–8192；不落库原文 |
| `audioDurationSeconds` | integer | 仅 `AUDIO_FINGERPRINT` | `1 ≤ value ≤ 300` |
| `languageHint` | string | 否 | ≤ 16 字符；仅当所选 Provider `supportsLanguageHint()` 为真时透传，否则忽略 |

按 `inputType` 校验，规则与报告 §8.2 一致：

| `inputType` | 必填 | 禁止携带 |
| --- | --- | --- |
| `RAW_AUDIO` | `clipId`、`consentId` | `fingerprint`、`audioDurationSeconds` |
| `AUDIO_FINGERPRINT` | `fingerprint`、`audioDurationSeconds` | `clipId`、`consentId` |

- 携带禁止字段 → 400 `INVALID_INPUT`（不做"忽略多余字段"的宽容处理，避免客户端误以为走了另一条路径）。
- `userId` 只来自认证上下文（`AuthContext`）；请求体、查询参数里的 `userId` 一律忽略。
- `recognitionId` 由服务端生成 UUID v4；路径参数非 UUID → 400 `VALIDATION_FAILED`。

### 2.2 同步校验顺序

1. 认证：缺失/无效令牌 → 401 `UNAUTHENTICATED`。
2. 字段与 `inputType` 组合校验 → 400 `INVALID_INPUT` / `VALIDATION_FAILED`。
3. `clipId` 归属与可用性 → 404 `NOT_FOUND`（跨用户、不存在、已过期、已清理不可区分）。
4. `consentId` 归属与一致性 → 404 / 403（见 2.1）。
5. 能力预检：`ProviderRegistry.enabledCandidates(RECOGNITION)` 中至少有一个 Provider 的 `supports(inputType)` 为真；否则 **503 `PROVIDER_UNAVAILABLE`**（"当前配置无可用识曲 Provider"），不创建任务、不进入队列。
   - 边界：**仅当确实不存在任何符合当前 `inputType`、能力要求与配置条件（启用、未停用/冷却、熔断非 OPEN、静态配置完整）的可用 Provider 时**才返回 503。
   - 已选中 Provider 后在异步执行中调用失败，一律记为任务级错误码（`PROVIDER_*`/`BUDGET_EXCEEDED`/`TIMEOUT` 等），**不得**混成提交阶段的 503。
6. 队列准入：单用户进行中任务数与队列容量（见第六节），超限 → 429。

校验全部通过后落库（`PENDING`）并入队，返回 202。

### 2.3 幂等与去重

`dedupeKey = sha256(inputType + "|" + (clipId 或 fingerprint 的 sha256))`，按用户隔离。

| 已存在任务状态 | 行为 |
| --- | --- |
| `PENDING` / `RUNNING` | 不新建，返回 **200** + 已有 `recognitionId`，`deduplicated=true` |
| `SUCCEEDED` 且 `requestedAt` 在 24 h 内 | 不新建、不再调用 Provider，返回 **200** + 已有任务与候选，`deduplicated=true` |
| `NO_MATCH` 且 `requestedAt` 在 10 min 内 | 不新建，返回 **200** + 已有任务，`deduplicated=true`（沿用负缓存窗口） |
| `NO_MATCH` 超过 10 min、`FAILED`、`CANCELLED` | 允许新建任务（失败不阻塞重试） |
| 超过 24 h 保留期 | 旧任务按过期 404 处理，允许新建 |

- 唯一性靠"活跃标记"实现：`active_marker=1` 仅用于 `PENDING`/`RUNNING`，终态置 `NULL`；唯一键 `(user_id, dedupe_key, active_marker)`（MySQL 唯一索引允许多个 `NULL`）。
- 同一 `clipId` 可被多次识别（新建片段不消耗生命周期），但 24 h 内成功结果直接复用，避免重复计费。
- 不做"强制重新识别"参数；如需绕过缓存，走管理端缓存清理，不在客户端契约中开口子。

### 2.4 202 / 200 响应体（`RecognitionSubmitResponse`）

```json
{
  "recognitionId": "7c9e6679-7425-40de-944b-e07fc1f90ae7",
  "status": "PENDING",
  "inputType": "RAW_AUDIO",
  "deduplicated": false,
  "requestedAt": "2026-12-01T03:30:00Z",
  "expiresAt": "2026-12-02T03:30:00Z",
  "pollAfterMs": 1000,
  "pollUrl": "/api/v1/recognitions/7c9e6679-7425-40de-944b-e07fc1f90ae7"
}
```

- 202 时带 `Location` 与 `Retry-After: 1`。
- 响应**不含** `userId`、`consentId`、指纹原文、片段存储路径、Provider 请求体。

### 2.5 请求示例

```bash
# RAW_AUDIO
curl -X POST http://127.0.0.1:18080/api/v1/recognitions \
  -H "Authorization: Bearer <token>" \
  -H "Content-Type: application/json" \
  -d '{"inputType":"RAW_AUDIO","clipId":"3f1c9b7a-…","consentId":"8d2a5c1e-…"}'

# AUDIO_FINGERPRINT
curl -X POST http://127.0.0.1:18080/api/v1/recognitions \
  -H "Authorization: Bearer <token>" \
  -H "Content-Type: application/json" \
  -d '{"inputType":"AUDIO_FINGERPRINT","fingerprint":"AQAAAA…","audioDurationSeconds":10}'
```

## 三、GET `/api/v1/recognitions/{recognitionId}`

### 3.1 轮询语义

- 端点幂等、只读；任务属于当前用户，否则 404（不泄露存在性）。
- `PENDING` / `RUNNING`：200，响应头 `Retry-After: 1`；桌面端建议 1 s 一次，指数放慢到 3 s，最长轮询到任务超时（60 s）。
- 终态：200，不再返回 `Retry-After`。
- 任务超过保留期（`now ≥ expiresAt`）：404 `NOT_FOUND`，与不存在不可区分。
- 不使用 WebSocket/SSE；本阶段只保证轮询。

### 3.2 响应体（`RecognitionTaskResponse`）

```json
{
  "recognitionId": "7c9e6679-7425-40de-944b-e07fc1f90ae7",
  "status": "SUCCEEDED",
  "inputType": "AUDIO_FINGERPRINT",
  "clipId": null,
  "requestedAt": "2026-12-01T03:30:00Z",
  "startedAt": "2026-12-01T03:30:01Z",
  "finishedAt": "2026-12-01T03:30:03Z",
  "expiresAt": "2026-12-02T03:30:00Z",
  "providerId": "mock-recognition",
  "cacheHit": false,
  "stale": false,
  "externalCalls": 1,
  "switches": 0,
  "candidates": [
    {
      "candidateId": "b1d9c1e2-…",
      "title": "晴天",
      "artists": ["周杰伦"],
      "album": "叶惠美",
      "durationMs": 269000,
      "candidateReleaseHint": "2003-07-31",
      "confidence": 0.92,
      "externalIds": {"MBID": "mock-mbid-0001", "ISRC": "MOCK-ISRC-0001"},
      "recordingId": null
    }
  ],
  "error": null
}
```

| 字段 | 说明 |
| --- | --- |
| `status` | 见第五节状态机 |
| `clipId` | 仅 `RAW_AUDIO` 返回本人片段 ID；指纹路径为 `null` |
| `providerId` | 最终产出候选的 Provider；无候选/缓存回退时为 `null`（不暴露内部哨兵 `"none"`） |
| `cacheHit` / `stale` | 是否命中 24 h 结果缓存 / 是否为过期缓存回退（报告 §8.6 `stale=true`） |
| `externalCalls` / `switches` | 本任务实际消耗的外部调用与切换次数（用于成本核对） |
| `candidates` | 最多 20 条，按 Provider 返回顺序截断；无阈值的硬过滤，`confidence` 为 `null` 的候选同样返回 |
| `error` | 终态为 `FAILED` 时非空：`{code, message, retryable}`；`NO_MATCH` 时 `error` 为 `null` |
| `recordingId` | 候选已确认并关联到 Recording 后填充；本阶段任务端点返回时为 `null` |

- 候选字段只含 `RecognitionCandidate` 的规范化字段；`debugReference` 不进响应、不进数据库。
- 不返回指纹原文、Provider 原始响应、第三方请求头。

## 四、POST `/api/v1/recognitions/{recognitionId}/confirm`（本阶段后段）

本批只冻结语义，**不实现**。它同时承担"用户确认"与"可选入库"，避免客户端分两步调用产生中间态。

### 4.1 请求

```json
{ "candidateId": "b1d9c1e2-…", "addToLibrary": true }
```

| 字段 | 类型 | 必填 | 规则 |
| --- | --- | --- | --- |
| `candidateId` | string(UUID) | 是 | 必须属于该 `recognitionId`，否则 404 |
| `addToLibrary` | boolean | 否，默认 `false` | 为真时写入 `user_library`（幂等） |

### 4.2 语义

1. 任务归属校验（跨用户 404）；任务必须 `SUCCEEDED`，否则 409 `CONFLICT`。
2. 任务来源 Provider 以 `mock-` 开头时一律 403 `MOCK_RESULT_NOT_CONFIRMABLE`，在任何写库动作之前拒绝（Phase 1.10）：Mock 结果只用于开发/演示，不得写入正式曲库；重复请求同样 403，且不产生 `Work`/`Recording`/`external_ref`/`user_library`/事件。
3. 候选若已有 `recording_id`（外部 MBID/ISRC 命中既有 Recording），直接关联；否则创建 `Work` 占位（`is_local_placeholder=true`、`source_provider=LOCAL`）+ `Recording`，再关联。
4. Phase 2.1 起，**新建** Recording 且候选带 `album` 时追加 1 行 `release`（`is_local_placeholder=1`、`source_provider=LOCAL`、`source_record_id=`候选 ID、`release_date=`候选 `candidateReleaseHint`、`status/country/medium_format/mb_release_id` 保持 `NULL`）+ 1 行 `release_track`（disc 1 / track 1 / position 0，`duration_ms` 取候选时长）。占位发行与外部已核实的正式发行只靠 `is_local_placeholder` 区分；候选无专辑或专辑为空白时不建发行，读取返回 `release: null`。
5. 复用既有 Recording 的分支不追加占位发行，避免把当前候选的专辑名挂到别的来源已建立的录音上；重复确认不重复写 `release`/`release_track`。
6. 两端都有外部 MBID 时**不自动合并**，按报告 §9.2 留给后续"用户确认合并"能力，本端点只创建/关联，不合并。
7. `addToLibrary=true` 时插入 `user_library(user_id, recording_id)`；唯一键冲突视为成功（幂等）。
8. 写事件：`CONFIRMED`（`dedupe_key = "CONFIRMED:" + candidateId`）；`addToLibrary=true` 时再写 `ADDED_TO_LIBRARY`（`dedupe_key = "ADDED_TO_LIBRARY:" + userId + ":" + recordingId`）。
9. 重复调用幂等：返回同一 `recordingId`，200，不重复写事件（靠 `dedupe_key` 唯一键）。

### 4.3 响应

```json
{
  "recognitionId": "7c9e6679-…",
  "candidateId": "b1d9c1e2-…",
  "recordingId": "f2a4…",
  "addedToLibrary": true,
  "confirmedAt": "2026-12-01T03:35:00Z"
}
```

错误：400 `VALIDATION_FAILED` / 401 / 403 `MOCK_RESULT_NOT_CONFIRMABLE` / 404 / 409 `CONFLICT`。

## 五、任务状态机

```text
             ┌──────────── 取消/片段失效/授权撤销（未开始） ───────────┐
             ↓                                                        │
PENDING ──→ RUNNING ──→ SUCCEEDED（≥1 候选，终态）                    │
   │            │                                                     │
   │            ├──→ NO_MATCH（Provider 返回空结果，终态，非错误）     │
   │            ├──→ FAILED（有错误且预算/重试耗尽，终态）             │
   │            └──→ FAILED(TIMEOUT)（超过 60 s 总时限，终态）         │
   └──────────────────────────────────────────────→ CANCELLED（终态） ┘
```

| 状态 | 进入条件 | 终态 | 可重试 | 超时处理 |
| --- | --- | --- | --- | --- |
| `PENDING` | 落库成功、已入队 | 否 | — | 队列等待超过 5 min 未开始 → `CANCELLED`（`QUEUE_TIMEOUT`，实现可选；默认按 60 s 总时限从 `startedAt` 计） |
| `RUNNING` | Worker 取出，完成开始前二次授权校验 | 否 | — | 总时限 60 s；两次尝试之间检查 deadline，超时 → `FAILED(TIMEOUT)` |
| `SUCCEEDED` | 至少 1 条候选 | 是 | 客户端可新建任务重识别（24 h 内复用） | 不适用 |
| `NO_MATCH` | 所有可用 Provider 均返回空结果，或负缓存命中 | 是 | 是（10 min 后可重新提交） | 不适用 |
| `FAILED` | 所有尝试均失败且预算/重试耗尽，或超时、进程重启中断 | 是 | 是（可立即新建任务） | 见 `TIMEOUT` / `INTERRUPTED_RESTART` |
| `CANCELLED` | 未开始前片段过期/删除、授权撤销；或系统停机取消 | 是 | 是（修复原因后新建） | 不适用 |

- 状态只允许沿上图前进，不允许回退；任务行不做物理删除（保留期内保留审计）。
- `NO_MATCH` **不是故障**：不触发熔断、不停用 Provider、不写 `error` 字段；只影响负缓存。
- `CANCELLED` 本阶段只由系统触发，**不提供用户取消端点**（列入已知限制）。

## 六、异步执行策略

### 6.1 队列与并发（实现批次新增配置，下列为建议默认值）

| 配置键 | 默认值 | 说明 |
| --- | --- | --- |
| `musicbridge.recognition.worker-concurrency` | `2` | Worker 线程数；受 Provider 限流约束，不宜过大 |
| `musicbridge.recognition.queue-capacity` | `100` | 进程内有界队列容量 |
| `musicbridge.recognition.max-active-per-user` | `2` | 单用户 `PENDING`+`RUNNING` 上限 |
| `musicbridge.recognition.task-timeout-ms` | `60000` | 单任务总时限（软上限） |
| `musicbridge.recognition.result-retention` | `24h` | 任务与候选保留期，与 `CacheCategory.RECOGNITION` 一致 |
| `musicbridge.recognition.cleanup-cron` | `0 30 3 * * *` | 每日清理过期任务 |

- 入队前先预留队列容量；队列满 → 429 `QUEUE_FULL`（不落库）。
- 单用户活跃任务超限 → 429 `TOO_MANY_ACTIVE_TASKS`。
- 停止服务时拒绝新任务（503 `SERVICE_UNAVAILABLE`），已入队任务在停机窗口内尽量处理完。

### 6.2 超时

- 任务总时限 60 s，从 `started_at` 起算；Provider 单次调用超时沿用 `musicbridge.providers.entries.<id>.timeout-ms`（默认 15 s，`audd` 配置 30 s）。
- 总时限是软上限：已发出的单次调用最多再等到 Provider 超时；两次调用之间检查 deadline，超时立即停止并发起任何新的计费调用。
- 超时结果不确定时**不再重试**、不再切换（报告 §8.5）。

### 6.3 幂等与恢复

- 同一 `dedupeKey` 同时只允许一个活跃任务（见 2.3）。
- 进程重启后：`RUNNING` 任务统一置 `FAILED(INTERRUPTED_RESTART)`，不重新发起外部调用（避免重复计费与重复外发指纹/音频）；`PENDING` 任务在片段与授权仍有效时重新入队，失效则置 `CANCELLED`。
- 仅支持单实例。多实例需要数据库队列或分布式锁，列入已知限制。

### 6.4 结果保留与清理

- `expiresAt = requestedAt + 24h`；到期后任务与候选对客户端表现为 404，由每日清理任务物理删除。
- 清理按条件更新/条件删除，可重入；日志只记 `recognitionId` 与结果，不打印指纹、音频内容、用户标识明文。

## 七、Provider 选路与成本

### 7.1 选路

`RecognitionService` 只做策略编排，选路由现有 `ProviderManager.selectCandidates` 承担（见第十四节冲突 1）：

- 过滤链：`capability=RECOGNITION` → `supports(inputType)` → `enabled` → 运行时停用/冷却 → 熔断 `OPEN` → `checkConfig().ready()`。
- 排序：`priority` 升序（数字越小越优先），成本只作为配置准入，不在运行期动态排序。
- 预检：没有任何符合 `inputType`、能力与配置条件的可用 Provider → 503 `PROVIDER_UNAVAILABLE`（不创建任务）；提交阶段不得因 Provider 调用失败返回 503，该失败属于任务级错误。

### 7.2 降级边界

- 仅允许**同 `inputType` 且能力匹配**的 Provider 之间降级；`RAW_AUDIO` 失败不得交给仅指纹 Provider，反之亦然。现有 `ProviderManager` 的 `providerFilter` 强制 `supports(inputType)`，天然满足。
- 指纹未命中后"是否改用原始音频重试"是**客户端策略**（`FINGERPRINT_FIRST_ASK`），服务端不自动跨输入类型切换；只改顺序，不改契约。
- `NO_MATCH` 不是故障：可切换下一个 Provider（预算允许时），不熔断、不停用。
- 账号级 403 停用整个 Provider；功能级 403 只冷却能力。不可判断时按账号级保守处理。

### 7.3 预算

- 单个 Provider：首次 1 次 + `TEMPORARY_UNAVAILABLE` 最多额外 3 次重试；`RATE_LIMITED` 只额外重试 1 次。
- 单任务全局：外部调用 **≤ 5 次**、切换 **≤ 2 次**，由 `RequestContext.budget()` 计数；耗尽 → `BUDGET_EXCEEDED`，立即停止，不再发起新的计费调用。
- 429 只有 `Retry-After` 超过 10 s 且链上有可用 Provider、预算允许时才切换；无 `Retry-After` 默认冷却 ≥ 60 s。
- 预算耗尽但存在过期缓存时，允许返回 `stale=true` 的旧结果；否则任务 `FAILED(BUDGET_EXCEEDED)`。

### 7.4 缓存

- 结果缓存 24 h，按 `(inputType, clipId|指纹哈希)` 键，不长期存原始音频；`NO_MATCH` 负缓存 10 min（与 2.3 幂等窗口一致，不设第二个取值）。
- 缓存条目不含用户标识与指纹原文；跨用户命中只返回公共候选元数据，不泄露"谁识别过"。

## 八、授权与隔离

### 8.1 `RAW_AUDIO` / `CAPTURE_LOOPBACK`

- 提交时：`clip` 必须属于当前用户且未过期（404）；`consentId` 必须等于 `clip.consent_id`，本人、未撤销、未过期、`scope` 为 `RAW_AUDIO` 或 `CAPTURE_LOOPBACK`（403/404）。
- `CAPTURE_LOOPBACK` 为 M1 新增（2026-12-21），用于**系统音频回环采集**（而非麦克风/文件上传）的授权来源标记；语义与 `RAW_AUDIO` 等价：同样可用于片段上传与 `RAW_AUDIO` 识曲，不引入新的数据流或权限差异。
- 零迁移依据：`upload_consent.scope` 在 V1 即为 `VARCHAR(32)`，无枚举/CHECK 约束；本次只把应用层白名单从单值扩到 `RAW_AUDIO|CAPTURE_LOOPBACK`（`UploadScope`），**未新增或修改任何迁移**。
- 消费校验共三处，均改用统一白名单：片段上传（`ClipService`）、任务提交（`RecognitionTaskService`）、Worker 开始前复校验（`RecognitionWorker`）。
- Worker 开始前**再次校验**（防撤销竞态）；失效 → `CANCELLED(CONSENT_REVOKED)`，不发起任何外部调用。
- 撤销发生在 `RUNNING` 时：不再发起新的重试/切换；已在途的第三方调用无法撤回，允许其结束并按结果落库；任务保留期内可查。
- 片段过期/被清理：提交时 404；已入队未开始时 `CANCELLED(CLIP_EXPIRED)`。

### 8.2 `AUDIO_FINGERPRINT`

- **不要求 `consentId`**（报告 §8.2/§8.3）；但指纹同属用户数据，AcoustID 等查询同样把指纹外发第三方。
- 隐私提示由桌面端在首次使用指纹识别前展示并记录本地状态；服务端无法校验"是否已展示"，因此不设服务端开关，只在任务上记录 `input_type` 用于审计。
- 服务端只存 `fingerprint_sha256`（去重与缓存键），**不落库、不写日志、不回显指纹原文**；日志只允许哈希前缀（报告 §8.9）。

### 8.3 跨用户

- 任务、片段、授权一律按 `userId` 隔离；跨用户统一 404，不泄露存在性。
- `recognitionId` 由服务端生成，客户端不能指定。

## 九、数据模型（已由 V5 迁移落地）

### 9.1 `recognition_task`

| 列 | 类型 | 说明 |
| --- | --- | --- |
| `id` | CHAR(36) ascii_bin | UUID v4 |
| `user_id` | CHAR(36) ascii_bin | 归属用户 |
| `input_type` | VARCHAR(24) | `RAW_AUDIO` / `AUDIO_FINGERPRINT` |
| `clip_id` | CHAR(36) NULL | 仅 `RAW_AUDIO` |
| `consent_id` | CHAR(36) NULL | 仅 `RAW_AUDIO` |
| `fingerprint_sha256` | CHAR(64) NULL | 仅指纹路径；不存原文 |
| `dedupe_key` | CHAR(64) | sha256 去重键 |
| `active_marker` | TINYINT NULL | 活跃=1，终态=NULL |
| `status` | VARCHAR(16) | 六状态，CHECK 约束 |
| `provider_id` | VARCHAR(32) NULL | 最终 Provider，空表示无 |
| `candidate_count` | INT NOT NULL DEFAULT 0 | 候选数 |
| `error_code` | VARCHAR(32) NULL | 任务级错误码 |
| `error_message` | VARCHAR(255) NULL | 已脱敏文案，不含 Provider 原文 |
| `external_calls` / `switches` | INT NOT NULL DEFAULT 0 | 预算消耗 |
| `trace_id` | CHAR(36) NULL | 与 `provider_call_log.trace_id` 串联 |
| `requested_at` / `started_at` / `finished_at` / `expires_at` | DATETIME(3) | 时间线 |

索引与约束：`PRIMARY KEY(id)`、`UNIQUE(user_id, dedupe_key, active_marker)`、`KEY(user_id, requested_at DESC)`、`KEY(status, requested_at)`、`KEY(expires_at)`、`CHECK status IN (...)`。

### 9.2 `recognition_candidate`

| 列 | 类型 | 说明 |
| --- | --- | --- |
| `id` | CHAR(36) | UUID |
| `task_id` | CHAR(36) | FK → `recognition_task.id`，`ON DELETE CASCADE` |
| `seq` | SMALLINT | 返回顺序，`UNIQUE(task_id, seq)` |
| `title` | VARCHAR(512) | 规范化标题 |
| `artists` | JSON | 数组 |
| `album` | VARCHAR(512) NULL | — |
| `duration_ms` | INT NULL | — |
| `candidate_release_hint` | DATE NULL | 仅提示，不是权威发行日期 |
| `confidence` | DECIMAL(4,3) NULL | 0–1，**不设硬阈值、不隐藏低分候选** |
| `external_ids` | JSON | 规范化外部标识，不存原始响应 |
| `recording_id` | CHAR(36) NULL | 确认后关联；`ON DELETE SET NULL` |
| `created_at` | DATETIME(3) | — |

- 候选与 `Recording` 是多对一关系：一个候选可关联到既有 `Recording`，多个候选不得共享同一 `task_id + seq`；未确认时 `recording_id` 为空。
- 不设 `debug_reference` 列；`RecognitionCandidate.debugReference` 只在内存/受控调试存储中使用。

## 十、事件

沿用 `music_event` 表（V1 已含 `event_type` CHECK，无需新迁移）：

| 事件 | 写入时点 | 本阶段 | `dedupe_key` | `recording_id` | `payload` |
| --- | --- | --- | --- | --- | --- |
| `RECOGNIZED` | 任务进入 `SUCCEEDED` | **实现** | `RECOGNIZED:<recognitionId>` | `NULL`（尚未确认） | `{recognitionId, providerId, candidateCount, topCandidate:{title, artists, confidence}}` |
| `CONFIRMED` | 用户确认候选（4.2） | 本阶段后段 | `CONFIRMED:<candidateId>` | 关联的 `recordingId` | `{recognitionId, candidateId}` |
| `ADDED_TO_LIBRARY` | `user_library` 写入成功 | 本阶段后段 | `ADDED_TO_LIBRARY:<userId>:<recordingId>` | `recordingId` | `{recognitionId, candidateId, source:"RECOGNITION"}` |

- `NO_MATCH`、`FAILED`、`CANCELLED` **不写**事件。
- `RECOGNIZED` 的 `recording_id` 为空是可接受的：识别成功 ≠ 曲目已入库；时间线按 `recognitionId` 关联。
- 事件写入失败不影响任务终态（同一事务内尽力而为，失败记日志并允许补写，`dedupe_key` 保证幂等）。

## 十一、错误码

### 11.1 同步 HTTP 错误（提交/查询/确认）

| HTTP | code | 触发条件 | 可重试 |
| --- | --- | --- | --- |
| 400 | `INVALID_INPUT` | 请求本身不合法：`inputType` 缺失/非法；按类型必填字段缺失或携带禁止字段；指纹格式/长度非法；`audioDurationSeconds` 越界 | 否（修正请求后） |
| 400 | `VALIDATION_FAILED` | JSON 无法解析、字段类型错误、`recognitionId`/`candidateId` 非 UUID | 否 |
| 401 | `UNAUTHENTICATED` | 缺失/无效 Bearer 令牌 | 否 |
| 403 | `FORBIDDEN` | `consentId` 撤销/过期/scope 不符；`consentId` 与 `clip.consent_id` 不一致 | 否 |
| 403 | `MOCK_RESULT_NOT_CONFIRMABLE` | 确认时任务来源 Provider 以 `mock-` 开头（Phase 1.10）；拒绝时无任何曲库写入与事件 | 否 |
| 404 | `NOT_FOUND` | `clipId`/`consentId`/`recognitionId`/`candidateId` 不存在、跨用户、已过期、已清理 | 否 |
| 409 | `CONFLICT` | 确认时任务不是 `SUCCEEDED` | 否 |
| 429 | `QUEUE_FULL` | 识别队列已满 | 是（`Retry-After: 2`） |
| 429 | `TOO_MANY_ACTIVE_TASKS` | 单用户 `PENDING`+`RUNNING` 超上限 | 是（等待现有任务结束） |
| 503 | `PROVIDER_UNAVAILABLE` | 提交阶段不存在符合当前 `inputType`、能力与配置条件的可用 Provider；**不创建任务** | 是（稍后重试） |
| 503 | `SERVICE_UNAVAILABLE` | 识别子系统未就绪/停机中 | 是 |

### 11.2 任务级错误（`error.code`，出现在轮询响应中）

| code | 来源 | 含义 | `error.message`（用户可见中文） | 可重试 |
| --- | --- | --- | --- | --- |
| `PROVIDER_UNAVAILABLE` | `TEMPORARY_UNAVAILABLE` 重试/切换耗尽；或任务执行期无可用 Provider | 临时故障/无可用识别服务 | 识别服务暂不可用（可能未配置或已禁用），请稍后重试 | 是 |
| `PROVIDER_RATE_LIMITED` | `RATE_LIMITED` 且无法切换 | 第三方限流 | 识别请求过于频繁，已被限流，请稍后重试 | 是（按 `Retry-After`） |
| `PROVIDER_QUOTA_EXCEEDED` | `QUOTA_EXCEEDED` | 配额用尽 | 识别服务额度已用尽，请稍后重试或更换账号 | 否（等配额重置） |
| `PROVIDER_AUTH_INVALID` | `AUTH_INVALID` | 401/签名错误，Provider 已停用 | 识别服务鉴权失败，请检查 API Key 配置 | 否（修配置） |
| `PROVIDER_PERMISSION_DENIED` | `PERMISSION_DENIED` | 403 且无法切换 | 识别服务拒绝访问，请检查账号权限或订阅状态 | 否 |
| `PROVIDER_CONFIG_ERROR` | `CONFIG_ERROR` | 缺 key/endpoint，Provider 已停用 | 识别服务配置不完整（缺少 API Key 或服务地址），请检查配置 | 否（修配置） |
| `BUDGET_EXCEEDED` | 单任务 5 次外部调用或 2 次切换耗尽 | 预算保护 | 本次识别已超出调用预算，已停止对外请求 | 是（新建任务） |
| `TIMEOUT` | 任务总时限 60 s | 超时 | 识别超时，请重试 | 是 |
| `INTERRUPTED_RESTART` | 进程重启时任务处于 `RUNNING` | 状态不确定，未重放 | 服务重启导致识别中断，请重新提交 | 是 |
| `CONSENT_REVOKED` | 开始前授权失效 | 未发起调用 | 上传授权已失效，请重新授权 | 修正授权后 |
| `CLIP_EXPIRED` | 开始前片段过期/删除 | 未发起调用 | 音频片段已过期或被清理，请重新导入 | 重新上传 |

- `error.code` 一律等于任务表 `error_code` 原值，**不因文案映射而改名**；映射只作用于 `error.message`（`com.musicbridge.web.recognitions.TaskErrorMessages`），未知 code 回退任务表原始 `error_message`，避免丢失诊断信息。
- `error.retryable` 仍按 code 白名单计算（`PROVIDER_UNAVAILABLE`、`PROVIDER_RATE_LIMITED`、`BUDGET_EXCEEDED`、`TIMEOUT`、`INTERRUPTED_RESTART` 为 `true`），与文案改动无关。
- **无匹配不是错误**：`status=NO_MATCH` 时 `error` 为 `null`，客户端按 `status` 展示"未识别到匹配结果"，不要依赖 `error.code`。（列表上方原 `NO_MATCH` 行已按此约定移除，避免客户端误当错误码解析。）
- **提交阶段 503 `PROVIDER_UNAVAILABLE` 与任务级 `PROVIDER_UNAVAILABLE` 不同**：前者发生在 `POST /api/v1/recognitions`，不创建任务、无 `recognitionId`，错误体是 HTTP 层统一结构；后者是任务已创建后执行期失败，通过轮询响应 `error` 对象返回。
- `ProviderErrorCode` → 任务级 code 的映射在 `RecognitionService` 完成，不修改 `ProviderErrorCode` 枚举。
- 任何任务级错误都**不得**让 `ProviderException` 穿透到 HTTP 层（见第十四节冲突 2）。

## 十二、Mock 边界与验收

### 12.1 定位

- `MockRecognitionProvider` 仅用于开发、测试与契约测试（报告 §8.7/§8.8）；**禁止进入生产识曲路径**，禁止用假数据补位。
- Mock 只用于验证双输入路由、失败语义、降级分支与 `supports()` 过滤。
- 生产降级链：付费真实 Provider → 免费真实 Provider → 缓存/本地已有数据 → 人工搜索 → 明确提示无法识别；Mock 不在链上。

### 12.2 如何证明 Mock 未进生产路径（验收方式）

1. **配置断言**：非 `local`/`test` profile 下若任一 `mock-*` 的 `enabled=true`，应用启动失败。现有守卫只识别 `prod`（`ProviderRegistry#guardAgainstMockInProduction`），`remote` profile 不触发，需在实现批次改为"仅 local/test 允许启用"。
2. **契约测试**：单测覆盖 `remote`/默认 profile + `mock-recognition.enabled=true` → 启动抛异常；`local` profile 下不抛。
3. **运行期**：以 `remote` profile 启动，`GET /api/v1/admin/providers` 中 `mock-recognition.enabled=false`；`POST /api/v1/recognitions` 返回 503 `PROVIDER_UNAVAILABLE`（无可用能力），不会产生 Mock 候选。
4. **调用日志核查**：非 local/test 环境执行 `SELECT COUNT(*) FROM provider_call_log WHERE provider LIKE 'mock-%'` 必须为 0（证据保留 SQL 与结果）。
5. **响应核查**：生产环境的识别响应 `providerId` 不得出现 `mock-*`；契约测试环境允许，但调用日志需能按 `provider` 前缀区分。

## 十三、已知限制

1. **真实 Provider 未接入**：`audd`/`acoustid`/`acrcloud` 只有配置占位，无 adapter 实现；`remote` 环境下两种 `inputType` 都会因"无可用能力"返回 503 `PROVIDER_UNAVAILABLE`。本阶段只能以 Mock 验证契约与状态机。
2. **单实例进程内队列**：不支持多实例；重启时 `RUNNING` 任务判定为 `INTERRUPTED_RESTART`，不自动重放。
3. **无用户取消端点**：`CANCELLED` 仅由片段/授权失效或停机触发。
4. **无推送**：只有轮询；桌面端需自行控制轮询节奏。
5. **指纹由桌面端计算**：服务端不校验 Chromaprint 语义，只校验格式/长度；伪造指纹只会得到 `NO_MATCH`。
6. **`confidence` 口径不一**：不同 Provider 的分数不可直接比较，仅存储与展示，不设自动入库阈值。
7. **结果保留 24 h**：与识别缓存一致；超期 404，客户端应重新识别。
8. **不自动跨输入类型降级**：指纹未命中后改用原始音频必须由用户/客户端决定。
9. **确认入库依赖 A-02**：四层实体写入口与确认端点已在批次二同批交付，A-02 因此按五条实测通过；本项不再是未交付理由。
10. **OGG/Opus 继承 `/clips` 限制**：识曲片段同样受上传侧格式约束。
11. **指纹原文只在进程内暂存**：`AUDIO_FINGERPRINT` 原文（或除指纹哈希外的任何形式）不入库，提交后仅存在进程内 `taskId → fingerprint` 映射中。进程重启后该映射丢失，恢复流程把仍为 `PENDING` 的指纹任务置 `CANCELLED`（`INTERRUPTED_RESTART`）。因此**指纹任务不支持跨重启恢复**，客户端必须重新提交；不得对外宣称指纹任务可恢复。

## 十四、与既有实现的冲突与建议

> 按约束，本批**不改代码**，只列冲突与建议。

1. **无 `RecognitionRouter` 类**：`provider/recognition/` 下只有接口与 DTO，选路实际由 `ProviderManager.selectCandidates` 完成。建议不新增重复选路类；把 `ProviderManager` 明确为唯一选路点，`RecognitionService` 只做策略编排。若必须保留报告名称，实现为只读 `RecognitionRoutePlanner`（不计数、不调用）。
2. **`NO_MATCH` 会以 404 穿透 HTTP**：`ProviderManager` 在无候选时抛 `ProviderException(NO_MATCH)`，`ApiExceptionHandler` 将其映射为 404。异步契约要求 `NO_MATCH` 是 200 任务状态。建议 `RecognitionService` 捕获并转为任务状态；不修改全局映射（会影响其他能力）。
3. **`UNSUPPORTED_INPUT` 与 `INVALID_INPUT` 命名不一致**：全局映射返回 400 + code `UNSUPPORTED_INPUT`；契约要求输入/能力不匹配统一为 `INVALID_INPUT`。建议新增 `InvalidInputException` 并映射为 `INVALID_INPUT`，实现批次处理。
4. **`BUDGET_EXHAUSTED` 与 `BUDGET_EXCEEDED` 命名不一致**：`ApiExceptionHandler` 产出 `BUDGET_EXHAUSTED`，契约要求 `BUDGET_EXCEEDED`。建议在识别链路内统一为 `BUDGET_EXCEEDED`，避免影响全局异常处理与既有测试。
5. **预算配置未生效**：`musicbridge.providers.policy.max-external-calls-per-task=5` / `max-switches-per-task=2` 可配置，但 `RequestContext.create` 固定使用常量 5/2。建议实现批次用 `RequestContext.withBudget(userId, policy...)` 覆盖。
6. **`RecognitionRequest` 字段约束偏松**：`clipId`/`consentId` 为 `String`，`audioDuration` 为 `Duration`；契约要求 UUID 与秒。建议在 `RecognitionService` 做边界校验与转换，不改 record。
7. **授权 scope 三处不一致**：`ConsentService` 只允许 `RAW_AUDIO`；`CLIPS_CONTRACT.md` 第六节表格列出 `AUDIO_FINGERPRINT`；调研报告 §8.2 用 `RECOGNITION_UPLOAD` 举例。建议本阶段指纹路径不建授权记录，仅在 `CLIPS_CONTRACT.md` 表中注明"预留，当前 API 不接受"，不改代码。（2026-12-21 M1 更新：应用层白名单已统一为 `UploadScope` 的 `RAW_AUDIO|CAPTURE_LOOPBACK`，`AUDIO_FINGERPRINT` 仍不接受。）
8. **Mock 优先级过低**：`mock-*` 的 `priority=30`，低于 `audd=100`；若本地同时启用 Mock 与真实 Provider，Mock 会被优先选中。建议 Mock 优先级调至 `999` 或仅在 `local`/`test` 注册。
9. **Mock 生产守卫只认 `prod`**：`ProviderRegistry` 只检查 `activeProfiles` 是否含 `prod`；`application-remote.yml` 使用 `remote` profile，显式启用 Mock 时不会启动失败。建议改为"仅 local/test 允许启用 mock-*"。
10. **调用日志无 Mock 标记**：`provider_call_log` 无 `is_mock` 列（报告 §8.9 要求契约测试打 `mock=true`）。建议以 `provider LIKE 'mock-%'` 过滤，暂不改表。
11. **空结果 Provider 哨兵**：`RecognitionResult.providerId` 在无结果/缓存回退时为 `"none"`。建议响应层映射为 `null`，不对外暴露内部哨兵。
12. **`music_event` 已有三事件 CHECK 但无事件服务**：V1 表结构已就绪，本阶段只需实现 `RECOGNIZED` 写入，不需要新迁移；`recording_id` 可空满足"识别成功但未确认"。

## 十五、待用户确认问题（2026-12-01 已全部确认）

> 确认结论：第 1–10 条均按本契约执行；其中第 7 条修订为提交阶段无可用 Provider 返回 503 `PROVIDER_UNAVAILABLE`。其余 9 条按原建议冻结。

1. **确认端点归属**：建议放在本阶段后段（与 A-02 同批），不放 Phase 1.4；理由是 A-02 的验收结论依赖该端点。是否认可？
2. **指纹路径是否需要授权记录**：建议沿用报告"不需要 `consentId`"，仅要求桌面端展示隐私提示、服务端只存哈希；是否需要在后续阶段为 `AUDIO_FINGERPRINT` 增加独立 scope？
3. **`CANCELLED` 是否保留**：本阶段无用户取消端点，状态仅系统触发；是否接受？
4. **结果保留期 24 h**：与现有 `CacheCategory.RECOGNITION` 一致；是否按 7 天（报告给出 24 h–7 天区间）？
5. **幂等口径**：`SUCCEEDED` 24 h 内复用、`NO_MATCH` 10 min 内复用、`FAILED` 立即可重提；是否认可？
6. **队列参数**：worker=2、队列=100、单用户活跃=2、总时限 60 s；是否按此实现？
7. **能力缺失返回 503（已修订）**：`remote` 环境无真实 Provider 时返回 **503 `PROVIDER_UNAVAILABLE`**，不是 400；仅"确实不存在任何符合条件的可用 Provider"才在提交阶段返回 503，已选中 Provider 后的调用失败只记任务级错误。`INVALID_INPUT` 仅保留给请求本身不合法。
8. **任务级错误码命名**：`PROVIDER_UNAVAILABLE` / `PROVIDER_RATE_LIMITED` / `PROVIDER_QUOTA_EXCEEDED` / `PROVIDER_AUTH_INVALID` / `PROVIDER_PERMISSION_DENIED` / `PROVIDER_CONFIG_ERROR` / `BUDGET_EXCEEDED` / `TIMEOUT` / `INTERRUPTED_RESTART`；是否按此冻结？
9. **Mock 守卫改造**：把"仅 local/test 允许启用 mock-*"与 Mock 优先级调整放进实现批次，是否需要单独的验收项？
10. **确认端点的四层实体写入**：候选项创建 `Work` 占位 + `Recording` 时，`source_provider=LOCAL`、`source_record_id` 使用候选外部 ID 还是空？建议为空并写 `external_ref`，避免把第三方 ID 当本地主键。

## 十六、检查清单（供逐项确认）

- [ ] 端点与成功码：`POST /recognitions` 202/200，`GET /recognitions/{id}` 200，`POST /recognitions/{id}/confirm` 200（后段）。
- [ ] `inputType` 双模式字段矩阵与禁止字段规则已确认。
- [ ] 六状态机、终态、可重试与超时处理已确认。
- [ ] 幂等键、活跃唯一约束、终态复用窗口已确认。
- [ ] 队列/并发/超时/保留期参数已确认。
- [ ] 选路顺序、降级边界、预算 1+3 与整体 ≤5 已确认。
- [ ] `RAW_AUDIO` 片段+授权校验顺序与撤销处理已确认。
- [ ] `AUDIO_FINGERPRINT` 不要求授权、隐私提示与哈希存储已确认。
- [ ] 任务/候选表结构与 `confidence` 不设阈值已确认。
- [ ] 三事件写入时点、本阶段实现范围与 `recording_id` 可空已确认。
- [ ] HTTP 错误码与任务级错误码映射已确认。
- [ ] Mock 生产隔离的五条验收方式已确认。
- [ ] 已知限制与第十四节冲突清单已确认。
- [ ] 第十五节 10 个问题已逐条给出结论。

## 十七、音乐库只读端点（批次二冻结，2026-12-01）

> 决策：确认入库解决写路径，桌面端还需要读取曲库；本端点作为真实读取能力实现，不用于"凑 OpenAPI schema"。范围严格限定为只读最小集，**不新增搜索、筛选、排序表达式、删除、编辑等任何契约外接口**。

### 17.1 端点

```http
GET /api/v1/library/recordings?page=0&size=20
Authorization: Bearer <token>
```

- `userId` 只取自认证上下文，**任何请求参数都不得指定用户**。
- 仅返回该用户 `user_library` 中的 `Recording`；按 `user_library.added_at DESC, id DESC` 稳定排序。
- `page`：从 0 开始，缺省 0；`size`：缺省 20，允许 1–100；越界或非整数返回 400 `VALIDATION_FAILED`。
- 空曲库返回 `200` + 空 `items`，不是 404。

### 17.2 响应（四层结构）

```json
{
  "items": [
    {
      "addedAt": "2026-12-01T12:00:00Z",
      "favorite": false,
      "source": "RECOGNITION",
      "recording": { "recordingId": "…", "title": "…", "artists": ["…"], "durationMs": 216000, "versionType": "ORIGINAL", "externalIds": {"MBID": "…"} },
      "work": { "workId": "…", "title": "…", "language": null, "localPlaceholder": true },
      "releaseTrack": null,
      "release": null
    }
  ],
  "page": 0,
  "size": 20,
  "totalElements": 1,
  "totalPages": 1
}
```

- `recording`、`work` 必填；`releaseTrack`、`release` 允许为 `null`。
- 关联按数据实际存在返回：`recording → release_track → release` 任一环缺失时对应字段为 `null`，**不得为凑齐四层伪造关联**。
- 同一 Recording 关联多条 `release_track` 时，按 `disc_number, track_number, id` 升序取第一条并返回其所属 `release`；契约保证结果确定，不返回多条。
- `externalIds` 来自 `external_ref`（`entity_type='RECORDING'`），键为 `id_type`；无记录时为空对象。
- `release.isLocalPlaceholder` 来自 `release.is_local_placeholder`：`true` 表示本地占位发行（仅由识别候选专辑名推导，未经外部核实），`false` 表示非占位；`release` 为 `null` 时该字段不出现。

### 17.3 OpenAPI

- 生成 `Work`、`Recording`、`ReleaseTrack`、`Release` 四个独立 schema，关联关系通过 `$ref` 体现：`LibraryRecordingItem.recording → Recording`、`.work → Work`、`.releaseTrack → ReleaseTrack`、`.release → Release`。
- 不得把四层字段拍平进单一 schema 替代关联。

### 17.4 A-02 验收（五条全要）

1. `/v3/api-docs` 实际包含四层 schema 且关联关系正确；
2. 有数据时接口返回完整四层关联结构；
3. 空曲库返回空分页结果；
4. 两个用户之间数据严格隔离（跨用户不可见，userId 只来自认证上下文）；
5. 自动化测试 + 真实 MySQL 集成测试通过。

### 17.5 单条详情（Phase 2.1 新增）

```http
GET /api/v1/library/recordings/{recordingId}
Authorization: Bearer <token>
```

- 响应体与 17.2 的单个 item 完全一致（复用 `LibraryRecordingItem`），不新增字段、不拍平四层。
- `userId` 只取自认证上下文；请求参数中的任何用户标识一律忽略。
- 不属于当前用户、Recording 不存在、已删除：统一 `404 NOT_FOUND`（不区分，避免泄露资源是否存在）。
- `recordingId` 非 UUID：`400 VALIDATION_FAILED`（与 `/recognitions/{id}` 一致，查询前拦截）。
- `releaseTrack`/`release` 按实际关联返回，缺失为 `null`，**不补造**；`externalIds` 无记录时为空对象；`release.isLocalPlaceholder` 口径同 17.2。
- 认证缺失/无效：`401`。
