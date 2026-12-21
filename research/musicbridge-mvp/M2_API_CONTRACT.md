# M2 API 契约 v1（审核确认版 · 2026-12-21）

> 状态：**设计定稿，未实现**。本文件只定义契约，不含代码变更。
> 基线：`origin/master` @ `70d9767`（含 M1 后端配套 `2c947fa`、桌面端采集批次 `70d9767`）。
> 对桌面端 WorkBuddy 提交的 v0 提案做审核后给出，**取代 v0**。
> 上游依据：[`MVP_IMPLEMENTATION_PLAN.md`](MVP_IMPLEMENTATION_PLAN.md) M2、[`../musicbridge-calibration/API_CAPABILITY_SURVEY.md`](../musicbridge-calibration/API_CAPABILITY_SURVEY.md)。
> 真实可用性证据见 [`M2_IMPLEMENTATION_PLAN.md`](M2_IMPLEMENTATION_PLAN.md#二真实可用性验证2026-12-21)。

## 一、边界（收窄后）

**做**：歌曲元数据补全、专辑封面、试听资源查询与播放、悬浮面板所需数据。
**不做**：收藏、历史、下载、歌词、歌单、推荐、Provider 管理后台、为未定需求建表。

核心链路：`看视频 → 呼出面板 → 采集 → 识别 → 元数据补全 → 试听 → （收藏/下载，后续批次）`。本契约只覆盖"识别之后、试听为止"的数据面。

## 二、端点总览（三个，无新增资源族）

| 方法 | 路径 | 用途 | 认证 | 成功码 |
| --- | --- | --- | --- | --- |
| POST | `/api/v1/recognitions/{recognitionId}/candidates/{candidateId}/enrich` | 元数据补全（含封面引用） | Bearer | 200 |
| GET | `/api/v1/recognitions/{recognitionId}/candidates/{candidateId}/preview` | 试听能力描述符（不返回第三方 URL） | Bearer | 200 |
| GET | `/api/v1/recognitions/{recognitionId}/candidates/{candidateId}/preview/stream` | 试听音频流（支持 Range） | Bearer | 200 / 206 |
| GET | `/api/v1/recognitions/{recognitionId}/candidates/{candidateId}/cover?size=250\|500` | 封面二进制（后端代理） | Bearer | 200 / 404 |

**为什么挂在候选下而不新造 `/songs/{id}`**：候选是识别任务的行（`recognition_candidate.task_id`），确认入库后才产出 `recording`。M2 阶段用户还没确认，若先造 `/songs/{id}` 就等于提前引入"歌曲资源"概念，与"轻量背景音乐助手、不是音乐管理平台"的定位冲突，也会和后续曲库管理需求纠缠。挂在候选下还能天然复用"任务归属即权限"的校验。

**为什么不新增 `/metadata/search`**：面板只需要"给这一个候选补全"，不需要通用搜索页。开放搜索会引出分页、排序、多源对比等无人使用的复杂度。

## 三、`POST .../enrich`

### 3.1 请求

`Content-Type: application/json`，body 可为空或 `{}`。

**v1 不提供 `refresh` 参数**：过期自动重查，避免客户端拿到"强制刷新"开关后制造上游压力（MusicBrainz 强制 1 req/s，实测 search 端点在过载时会连续 503）。

### 3.2 同步校验顺序

1. 认证 → 401 `UNAUTHENTICATED`
2. 路径参数非 UUID → 400 `VALIDATION_FAILED`
3. 任务不存在 / 跨用户 → 404 `NOT_FOUND`（不泄露存在性）
4. 任务状态非 `SUCCEEDED` → 409 `CONFLICT`，`code=TASK_NOT_SUCCEEDED`
5. 候选不属于该任务、或不属于当前用户 → 404 `NOT_FOUND`
6. 无任何可参与补全的元数据 Provider（未启用/配置缺失）→ 503 `METADATA_UNAVAILABLE`

> 注意区分：**503 是"没有可用数据源"**；**200 + `matchStatus=UNMATCHED` 是"源可用但没匹配上"**。两者不得混用。

### 3.3 响应 200

```json
{
  "recognitionId": "7c9e6679-7425-40de-944b-e07fc1f90ae7",
  "candidateId": "b1d9c1e2-0d5b-4a1e-9a55-1f0c2e7b3a11",
  "matchStatus": "MATCHED",
  "confidence": 0.95,
  "metadata": {
    "title": "晴天",
    "artists": ["周杰倫"],
    "album": "葉惠美",
    "releaseDate": "2003-07-31",
    "durationMs": 269746,
    "isrc": null,
    "recordingMbid": "729c6839-a400-41aa-aeb1-dfe657dc8be2",
    "releaseMbid": "faf326c3-22aa-4f5f-baf7-121d37a9fa66",
    "storePageUrl": "https://music.apple.com/tw/album/晴天/535824731?i=535824738&uo=4"
  },
  "cover": {
    "available": false,
    "url": null,
    "size": 500,
    "source": "MUSICBRAINZ",
    "reason": "COVER_UPSTREAM_UNREACHABLE"
  },
  "provenance": {
    "title": "MUSICBRAINZ",
    "artists": "MUSICBRAINZ",
    "album": "MUSICBRAINZ",
    "releaseDate": "MUSICBRAINZ",
    "durationMs": "RECOGNITION_CANDIDATE"
  },
  "conflicts": [
    {
      "field": "album",
      "chosen": "葉惠美",
      "rejected": "叶惠美",
      "source": "ITUNES",
      "reason": "SOURCE_PRIORITY"
    }
  ],
  "cached": false,
  "generatedAt": "2026-12-21T04:40:12Z"
}
```

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `matchStatus` | enum `MATCHED \| PARTIAL \| UNMATCHED` | 见 6.1 判定规则 |
| `confidence` | number \| null | 0.95（标识符命中）/ 0.75（辅助字段命中）/ null（未匹配） |
| `metadata` | object | 子字段**全部允许 null**，缺失不补造 |
| `metadata.releaseDate` | date \| null | 取最早发行日期；多发行冲突时见 6.2 |
| `metadata.storePageUrl` | string \| null | 该曲目的 Apple 商店页直链（iTunes `trackViewUrl`，仅 https）；取不到即 `null`，**不得拼搜索页冒充**。字段恒出现，来源写入 `provenance.storePageUrl` |
| `cover` | object | 无封面时 `available=false`，`url` 恒为 `null` |
| `provenance` | object | 字段级来源，值域 `MUSICBRAINZ \| ITUNES \| RECOGNITION_CANDIDATE` |
| `conflicts` | array | 只在真的出现多源不同值时出现；无冲突返回 `[]` |
| `cached` | boolean | 命中后端进程内 10 分钟 TTL 缓存 |

**`cover.url` 恒为本机相对路径**（如 `/api/v1/recognitions/.../cover?size=500`），**后端不下发 CAA / Apple 的第三方 URL**。原因：第三方 URL 一旦下发，Renderer 必然直连，泄露 Referer、绕过 Range 治理、无法保证条款。

**唯一例外是 `metadata.storePageUrl`**：Apple Promo Content 条件要求展示"对应的 Apple 商店页面"，该链接必须由 iTunes `trackViewUrl` 原样给出，后端不得拼装或猜测。约束：① 只允许 `https`，其他形式一律置 `null`；② 客户端只允许在主进程用系统浏览器打开，且必须校验域名为 `music.apple.com`/`itunes.apple.com`，**不得交给 Renderer 直接导航、不得 `<img>`/`<audio>` 加载**；③ 该链接不参与封面/试听，缺失时客户端回退到搜索页，并把 `STORE_PAGE_LINK_MISSING` 视为未满足条件。

### 3.4 错误

| HTTP | code | 场景 |
| --- | --- | --- |
| 400 | `VALIDATION_FAILED` | 路径参数非 UUID |
| 401 | `UNAUTHENTICATED` | 无/失效令牌 |
| 404 | `NOT_FOUND` | 任务或候选不存在、跨用户 |
| 409 | `CONFLICT` + `TASK_NOT_SUCCEEDED` | 任务仍 `PENDING`/`RUNNING`/`FAILED`/`NO_MATCH` |
| 503 | `METADATA_UNAVAILABLE` | 无可用元数据 Provider，或全部失败；响应带 `retryable` |
| 429 | `RATE_LIMITED` | 本机补全触发频率过高（同一候选 30 s 内重复请求且上游已 503） |

## 四、`GET .../preview`

### 4.1 响应 200（可用）

```json
{
  "available": true,
  "source": "ITUNES",
  "region": "TW",
  "durationSeconds": 30,
  "mimeType": "audio/mp4",
  "streamUrl": "/api/v1/recognitions/7c9e6679-.../candidates/b1d9c1e2-.../preview/stream",
  "expiresAt": "2026-12-21T04:55:12Z",
  "license": "STREAMING_PREVIEW_ONLY",
  "downloadAllowed": false,
  "reason": null
}
```

### 4.2 响应 200（不可用，不是错误）

```json
{
  "available": false,
  "source": null,
  "region": null,
  "durationSeconds": null,
  "mimeType": null,
  "streamUrl": null,
  "expiresAt": null,
  "license": null,
  "downloadAllowed": false,
  "reason": "PROVIDER_UNREACHABLE",
  "detail": "DEEZER_CONNECT_TIMEOUT;ITUNES_NO_PREVIEW"
}
```

`reason` 枚举（桌面端据此出中文文案，不要解析 `detail`）：

| reason | 中文提示 | 可重试 |
| --- | --- | --- |
| `NO_PREVIEW_FOUND` | 该歌曲暂无试听片段 | 否 |
| `REGION_NOT_SUPPORTED` | 当前地区暂不支持该歌曲试听 | 否 |
| `PROVIDER_UNREACHABLE` | 试听服务暂时连不上，请稍后重试 | 是 |
| `UPSTREAM_LIMITED` | 试听请求过于频繁，请稍后重试 | 是（带 `retryAfterSeconds`） |
| `TERMS_UNVERIFIED` | 该来源的使用条款尚未核实，暂不提供试听 | 否 |

### 4.3 硬约束

- **`streamUrl` 只有本机相对路径**，不含任何第三方域名。
- **`downloadAllowed` 恒为 `false`**，且响应中**不提供**任何完整音轨地址、文件大小直链、`Content-Disposition: attachment`。
- 试听是 30 s 片段，**不等于完整下载地址**；契约层面不提供"下载"字段，后续下载能力（CC/公有领域源）将是独立端点与独立许可字段。
- `expiresAt` 为描述符有效期（15 分钟），过期后流接口返回 410。

## 五、`GET .../preview/stream`

### 5.1 请求/响应

- 必须 `Authorization: Bearer`；`Range` 可选。
- 200：`Content-Type` 取自白名单（`audio/mp4`、`audio/mpeg`），`Accept-Ranges: bytes`，`Content-Length` 为上游长度。
- 206：`Content-Range: bytes start-end/total`。
- 416：`Content-Range: bytes */total`。
- 响应头固定：`Cache-Control: no-store`、`Content-Disposition: inline`、`X-Preview-Source: ITUNES|DEEZER`。
- 服务端**只做流式转发**：不落盘、不缓存分片、不转码；单次响应上限 2 MiB，超出直接 502（防被当下载通道）。

### 5.2 错误

| HTTP | code | 场景 |
| --- | --- | --- |
| 401 | `UNAUTHENTICATED` | 无令牌 |
| 404 | `NOT_FOUND` | 候选/任务不存在或跨用户 |
| 409 | `CONFLICT` + `PREVIEW_NOT_AVAILABLE` | 该候选没有可用试听 |
| 410 | `PREVIEW_EXPIRED` | 描述符过期，需重新 `GET .../preview` |
| 429 | `PREVIEW_BUSY` | 同一用户已有 1 路试听流在传输 |
| 502 | `PREVIEW_UPSTREAM_FAILED` | 上游 4xx/5xx 或响应体超限 |
| 504 | `PREVIEW_TIMEOUT` | 上游超时（默认 8 s 建连 + 20 s 读） |

### 5.3 本机访问边界

- `mvp` profile 已把 `server.address` 固定为 `127.0.0.1`（`application-mvp.yml`），流接口不额外暴露 CORS。
- 不做签名 URL：签名 URL 一旦泄露就等于绕过 Bearer，而本机单用户场景没有收益。

## 六、元数据融合规则（SOA 自主增量，非第三方响应拼接）

### 6.1 匹配分级与 `matchStatus`

| 级别 | 条件 | `matchStatus` | `confidence` |
| --- | --- | --- | --- |
| S1 标识符 | 候选带 `MBID`（`externalIds.MBID`）→ MusicBrainz 直查命中；或 ISRC 直查命中 | `MATCHED` | 0.95 |
| S2 辅助字段 | 无标识符：标题规范化相等（去空格/全半角/大小写）且艺人有交集且 \|时长差\| ≤ 5 s | `PARTIAL` | 0.75 |
| S3 未匹配 | 以上都不成立 | `UNMATCHED` | null |

- `UNMATCHED` 时 `metadata` **回填候选原值**，`provenance` 全为 `RECOGNITION_CANDIDATE`，`cover.available=false`，且**不写 `music_resource`**。UI 必须显示"未匹配"，不得把候选原值伪装成已核实资料。
- 实测反例（必须由 S2 的艺人校验挡住）：MusicBrainz 检索 `晴天` 的 top hit 是**陈松伶**的同名歌（score=100），不是周杰伦。仅按标题取第一条会给出错误艺人。

### 6.2 字段级优先级与空值策略

| 字段 | 优先级 | 空值策略 | 冲突仲裁 |
| --- | --- | --- | --- |
| `title` | MusicBrainz > iTunes > 候选 | 非空值不被空值覆盖 | 保留高优先级源，记 `conflicts[]` |
| `artists` | MusicBrainz > iTunes > 候选 | 同上 | 集合不同 → 取高优先级源全集，记冲突 |
| `album` | MusicBrainz `release.title` > iTunes `collectionName` > 候选 `album` | 同上 | 繁简/译名差异（`葉惠美` vs `叶惠美`）保留高优先级源；不使用候选值覆盖 |
| `releaseDate` | MusicBrainz 最早 `release.date` > iTunes `releaseDate` | 同上 | 多发行日期冲突 → 取最早，记冲突 |
| `durationMs` | 候选（识别时实测）> MusicBrainz `length` > iTunes `trackTimeMillis` | 同上 | 候选时长优先，因为它是本次实际采集片段的上下文 |
| `isrc` | 仅 MusicBrainz | 缺失即 null | 不做推算 |
| `recordingMbid` / `releaseMbid` | 仅 MusicBrainz | 缺失即 null | 不伪造标识符 |
| `storePageUrl` | 仅 iTunes（`trackViewUrl`） | 缺失即 null | 不做推算；iTunes 来源未参与融合时（被判为另一首歌）也置 null |

规则约束（保持可测试、不做规则引擎）：单源优先、非空优先、冲突必记录、未匹配必标记。字段来源写入响应 `provenance`，**本阶段不落库**（见第八节迁移结论）。

### 6.3 查询顺序（每一步都有预算，最多 3 次外部请求）

1. 候选 `externalIds.MBID` 存在 → MusicBrainz 直查 recording（1 次）
2. 否则候选带 `isrc` → MusicBrainz `isrc:` 检索（1 次）。**MB 未收录该 ISRC 时结果为空，不在同一请求里回退标题检索**：本地限流 1 req/s 不允许紧邻二次请求，且模糊命中会覆盖 iTunes 已核实的专辑/发行日期（实测见 `evidence/m2/mb-isrc-search.json` 与 `mb-search.json`）
3. 无 MBID 且无 ISRC → MusicBrainz 检索 `recording + artist`（1 次），命中后校验艺人
4. 仍无 → iTunes `search`（1 次），地区顺序 `TW → HK → US`
5. 仍无 → `UNMATCHED`

- MusicBrainz 遵循 1 req/s（`application.yml` 已配 `requests-per-second: 1`、`burst-capacity: 1`），且必须带可识别 UA。
- 实测 MusicBrainz search 端点会返回 503（`X-RateLimit-Zone: search`），实现必须**最多重试 2 次、指数退避 1 s/3 s**，不得在面板请求里做串行批量补全。

## 七、试听仲裁规则

1. 已有未过期 `music_resource` 试听引用（`resource_type='PREVIEW'` 且 `retrieved_at` 在 15 min 内）→ 直接复用。
2. Deezer 在 `ProviderRegistry` 中启用且可达 → 优先（无鉴权、30 s，元数据也较全）。
3. 否则 iTunes `previewUrl`（地区依 `TW → HK → US`，记录实际 `region`）。
4. 都不可用 → `available=false` + 明确 `reason`，**不返回静默空对象**。

仲裁只看四件事：可用性（真实可达）、授权（条款是否允许代理与流式）、服务限制（地区/频率/时长）、来源优先级。不做加权打分，不做多源拼接（同一首歌不同源的 30 s 片段起止点不同，拼接会产出不连续音频）。

**不得把试听当下载**：`license=STREAMING_PREVIEW_ONLY`、`downloadAllowed=false`、流接口上限 2 MiB、`no-store`、不落盘。

## 八、Provider 能力枚举与复用结论

| 问题 | 结论 |
| --- | --- |
| 候选能否直接关联识别任务 | 能。`recognition_candidate.task_id` 外键已存在（V5），`RecognitionCandidateRecord` 已含 `taskId`、`externalIds`、`title/artists/album/durationMs`，无需新表 |
| 能否复用 Metadata Provider 抽象 | 能，且**必须**复用：`MetadataProvider#lookup(MetadataQuery, RequestContext)`、`MetadataRecord`（已含 `coverUrls`）、`ProviderManager.lookupMetadata(...)` 均已在位。但真实适配器**尚不存在**——当前只有 `MockMetadataProvider` 实现该接口，`musicbrainz`/`itunes` 只是配置条目 |
| 是否新增 `ProviderCapability.PREVIEW` | **需要新增**。理由：试听源选择要走既有统一治理（启用/优先级/冷却/预算/`provider_call_log`）。不加枚举值就只能绕过 Registry 直连，等于放弃治理。核查：全仓 12 处 `ProviderCapability` 引用均为返回/传参，无 exhaustive `switch`，新增枚举值零破坏 |
| 能否复用 `music_resource` | 能。表已含 `provider`、`resource_type`、`external_id`、`url`、`region`、`quality`、`source_provider`、`source_record_id`、`source_license`、`retrieved_at`，足以表达封面与试听引用（封面 `resource_type='COVER'`，试听 `'PREVIEW'`）。注意：该表当前**没有任何 Java 读写方**，需新增 repository，但**无 DDL** |
| 是否需要迁移 | **不需要**。元数据 provenance 只在响应内返回、不落库；封面/试听引用用既有 `music_resource` 承载；候选与任务关系已在 V5 建立。只有将来要做"字段级溯源持久化"或"收藏/历史"时才需要新表，均不在 M2 |

## 九、桌面端对齐点（需要 WorkBuddy 确认）

1. **Renderer 不持 Token、不直连第三方**：试听音频由主进程通过自定义协议转发（建议 `app://musicbridge-preview/{candidateId}` + `protocol.handle`），主进程注入 Bearer 与 `Range`，Renderer 只拿到 `app://` URL 交给 `<audio>`。
2. **面板数据全部来自 `enrich` + `preview`**，不要解析第三方响应、不要缓存元数据到本地配置。
3. **`matchStatus=UNMATCHED` 必须显式展示"未匹配"**，不得回退成"看起来已核实"的资料卡。
4. **封面失败用本地占位图**：后端返回 404 `COVER_NOT_FOUND`，占位图由桌面端渲染，不做后端图片生成/缓存服务。
5. **试听失败文案按 `reason` 映射**（见 4.2 表），不要展示 `detail` 原文。
6. **需要新增的 IPC**：`enrich:candidate`、`preview:describe`、`preview:stream-url`（返回 `app://` URL）、`preview:stop`。
7. **待确认的语义分歧**：桌面端当前采集授权用 `scope=RAW_AUDIO`，未使用后端已支持的 `CAPTURE_LOOPBACK`（详见 [`M2_IMPLEMENTATION_PLAN.md`](M2_IMPLEMENTATION_PLAN.md#四m1-遗留核查2026-12-21)）。

## 十、错误码汇总（本契约新增，未改动既有语义）

| code | HTTP | 含义 |
| --- | --- | --- |
| `METADATA_UNAVAILABLE` | 503 | 无可用元数据源或全部失败（`retryable=true`） |
| `TASK_NOT_SUCCEEDED` | 409 | 任务未成功，不能补全 |
| `COVER_NOT_FOUND` | 404 | 该候选确实没有封面 |
| `COVER_UPSTREAM_FAILED` | 502 | 封面上游不可达 |
| `PREVIEW_NOT_AVAILABLE` | 409 | 该候选没有可用试听 |
| `PREVIEW_EXPIRED` | 410 | 描述符过期 |
| `PREVIEW_BUSY` | 429 | 同一用户已有试听流在传输 |
| `PREVIEW_UPSTREAM_FAILED` / `PREVIEW_TIMEOUT` | 502 / 504 | 上游失败 / 超时 |

`/clips`、`/recognitions`、`/library` 既有错误码与状态语义本契约**不改动**；`NO_MATCH` 仍是状态而非错误。
