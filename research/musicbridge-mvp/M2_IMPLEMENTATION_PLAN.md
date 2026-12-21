# M2 实施计划与真实可用性验证（2026-12-21）

> 状态：**仅设计与验证，未写业务代码**。
> 基线：`origin/master` @ `70d9767`。
> 配套契约：[`M2_API_CONTRACT.md`](M2_API_CONTRACT.md)。
> 证据等级约定：**L1 = 本次真实发起的外部请求/真实进程启动**；**L2 = 单元/接口自动化测试**；**L3 = 模拟数据或人工推演**。本文件所有"可用/不可用"结论均标注等级，L3 不作为可用性依据。

## 一、结论摘要

| 能力 | 结论 | 证据等级 |
| --- | --- | --- |
| MusicBrainz 直查（recording / release） | 可用，但**频繁 503 需要重试** | L1 |
| MusicBrainz 检索（search 端点） | 可用，过载更明显；**标题检索会命中错艺人** | L1 |
| Cover Art Archive 元数据接口 | 可访问（307 重定向） | L1 |
| Cover Art Archive 实际图片 | **本机取不到**（重定向到 `archive.org`，全部超时） | L1（不通） |
| iTunes Search 元数据 | 可用（`country=TW` 命中；`country=CN` 返回 0） | L1 |
| iTunes `previewUrl` 试听 | 可用，30 s、`audio/x-m4p`、约 992 KB | L1 |
| iTunes 封面 `artworkUrl` | 可用（600×600 JPEG ≈ 128 KB） | L1 |
| Deezer 试听/元数据 | **本机网络完全不可达**，条款亦未核实 | L1（不通）/ 待核实 |
| 试听代理传输方案 | 可行：后端代理流 + Electron 主进程自定义协议 | L3（设计推演，代码未写） |

一句话：**M2 的元数据与试听技术上成立，但封面主路径（CAA）在当前网络下不可用，试听/封面的条款合规性尚未核实——这两点是本阶段真正的阻塞项，不是技术难点。**

## 二、真实可用性验证（2026-12-21）

环境：Windows / PowerShell 5、本机中国网络、未配置任何第三方密钥。
所有 MusicBrainz 请求均携带可识别 UA：`MusicBridge-MVP/0.1 (https://github.com/Lu0Ying/MusicBridge)`，并保持 ≥1 s 间隔。

### 2.1 MusicBrainz

| # | 请求 | 结果 | 结论 |
| --- | --- | --- | --- |
| 1 | `GET /ws/2/recording?query=晴天&fmt=json&limit=2` | 连续 2 次 **HTTP 503**（响应头 `Retry-After: 1`、`X-RateLimit-Zone: search`），第 3 次 **200**，3544 字节 | search 端点在过载时会拒服务；必须重试 + 退避 |
| 2 | 同上，`limit=1`，取首条 | 首条命中 **陈松伶《晴天》**（score=100） | **仅按标题取第一条会拿到错艺人**，必须校验 artist |
| 3 | `GET /ws/2/recording?query=recording:"晴天" AND artist:"周杰伦"` | 200；命中周杰倫《晴天》，recording MBID `729c6839-a400-41aa-aeb1-dfe657dc8be2`，返回 **11 个 releases** | 标题+艺人检索可用 |
| 4 | `GET /ws/2/recording/729c6839-…?inc=releases+artist-credits` | 前 2 次 503，第 3 次 **200**；`length=269746` ms | 直查可用，但同样会被 503 |
| 5 | `GET /ws/2/release/db677007-…?inc=artist-credits` | 200；`date=2026-03-25`、`country=JP`、`cover-art-archive.artwork=false` | **MB 自带封面存在性标记**，可据此省掉一次 CAA 请求 |
| 6 | `GET /ws/2/release/faf326c3-…?inc=labels` | 200；`date=2003-07-31`、`country=TW`、`cover-art-archive.artwork=true`、`front=true` | 中文专辑名 `葉惠美` 在 releases 里以 **Pseudo-Release** 形式出现 |

衍生事实（L1）：iTunes 与 MusicBrainz 对同一首歌的时长分别为 `269747 ms` / `269746 ms`，差 1 ms——**时长可作为跨源一致性校验字段**，也是 S2 匹配用 ±5 s 阈值的依据。

### 2.2 Cover Art Archive

| # | 请求 | 结果 | 结论 |
| --- | --- | --- | --- |
| 7 | `GET https://coverartarchive.org/release/db677007-…` | **404** | 该发行确实无封面；与 MB 的 `artwork=false` 一致 |
| 8 | `GET https://coverartarchive.org/release/faf326c3-…` | **307** → `https://archive.org/download/mbid-…/index.json` | CAA 只做跳转，**图片与索引都在 archive.org** |
| 9 | 跟随重定向 `archive.org/...`（`--max-time 45`） | **curl exit 28 超时**，无字节 | 本机取不到 |
| 10 | `GET .../release/faf326c3-…/front-250` | **307** 后同样超时 | 缩略图同样不可用 |
| 11 | `GET https://archive.org/`（`--max-time 20`） | **HTTP 000**（超时） | 不是 CAA 挂了，是 `archive.org` 在本机不可达 |
| 12 | `GET https://coverartarchive.org/` | **200** | CAA 站点本身可达 |

结论：**CAA 路径在本机不可完成**。实现必须先查 MB 的 `cover-art-archive.artwork`，再决定是否请求 CAA；CAA 不通时按契约降级到 iTunes 封面（受 Promo 条款限制）或直接 404 让桌面端出占位图。**不得为此做一个封面缓存/转存系统。**

### 2.3 iTunes Search

| # | 请求 | 结果 | 结论 |
| --- | --- | --- | --- |
| 13 | `search?term=晴天 周杰伦&entity=song&country=CN` | **200，`resultCount=0`** | 中国区搜不到该曲，地区差异真实存在 |
| 14 | 同上 `country=TW` | 200，命中 `晴天 / 周杰倫 / 葉惠美`，`releaseDate=2003-07-31`、`trackTimeMillis=269747`，`previewUrl` 非空 | 台湾区可用 |
| 15 | `HEAD` 该 `previewUrl` | **200**，`Content-Type: audio/x-m4p`，`Content-Length: 992309`，`Cache-Control: public, max-age=31536000`，`Access-Control-Allow-Origin: *` | 30 s 片段真实可流式获取 |
| 16 | `HEAD` `artworkUrl100` 替换尺寸为 600×600 | **200**，`image/jpeg`，128056 字节 | 封面可取得，可换尺寸 |

注意：`previewUrl` 的 `Cache-Control` 是 Apple 声明的"可缓存一年"，但**条款层面不允许我方缓存/转存 Promo Content**（见 2.4）。技术上能缓存 ≠ 合规上可以缓存，实现按"最严"处理：`no-store`、不落盘。

### 2.4 条款核查（如实标注）

| 来源 | 本轮核到什么 | 结论 |
| --- | --- | --- |
| MusicBrainz | 官方限流为 1 req/s 且要求可识别 UA；本次全程遵守，未触发 429 | **已遵守**（L1 实测：1 s 间隔未触发限流） |
| Cover Art Archive | 站点可访问；图片托管在 `archive.org`，内容版权归各发行方 | **部分核实**；使用需注明来源，不得转售 |
| iTunes | 试图读取 Apple Search API 官方文档（`apple.com/itunes/affiliates/...`）→ 301 到 `affiliate.itunes.apple.com`，**该域名 DNS 解析失败**，`previewUrl`/封面的 Promo Content 条款原文**本轮无法获取**；既有调研（`API_CAPABILITY_SURVEY.md` §3.2）记录"`previewUrl` 与封面属 Promo Content，条款严格限制缓存与下载" | **待核实**：上线前必须人工核对原文 |
| Deezer | `api.deezer.com`、`www.deezer.com` 均 **HTTP 000**（DNS 可解析、TCP 连接超时，IPv4 重试同样失败），站点不可达故也无法读条款 | **不可用 + 待核实** |

> 诚实结论：**iTunes 试听/封面在条款未核实前不具备"可上线"资格**。本契约把它标为 `TERMS_UNVERIFIED` 的能力位，允许实现、默认关闭（`musicbridge.providers.entries.itunes.enabled=false` 已是默认值），由人工核对后开启。

### 2.5 Deezer（不可用）

| 请求 | 结果 |
| --- | --- |
| `GET https://api.deezer.com/` `--max-time 20` | HTTP 000，连接超时 |
| `GET https://www.deezer.com/` `--max-time 20` | HTTP 000，连接超时 |
| `Resolve-DnsName api.deezer.com` | 可解析（23.15.178.234） |
| `curl -4` 重试 | 仍超时 |

结论：**Deezer 在本机不可用**（网络不可达，不是 API 变更）。因无法访问，`previewUrl` 形态、地区限制、条款均**未核实**，不能作为默认试听源；实现按"可选源 + 明确 `PROVIDER_UNREACHABLE`"处理。

## 三、试听传输方案评估

需求：Renderer 不持 Token、不直连第三方、不落盘、支持 Range 与中断重试、保留本机访问边界。

| 方案 | 说明 | 结论 |
| --- | --- | --- |
| A. Renderer 直连 `previewUrl` | 把第三方 URL 交给 `<audio>` | **拒绝**：URL 暴露给 Renderer（XSS 即可提取），无法保证 `no-store`，无法统一限流与中断处理，且 Deezer 不可达时代理层也没有治理点 |
| B. **后端代理流 + 主进程自定义协议**（推荐） | 后端 `.../preview/stream` 流式转发；主进程 `protocol.handle('app://musicbridge-preview/…')` 注入 Bearer 与 Range；Renderer 只拿到 `app://` URL | **采用**：满足全部约束；`app://` 不是网络 URL，Renderer 拿不到后端 Token；Range 由 `Request.headers` 透传，响应体直接回传 `ReadableStream`，不落盘 |
| C. 后端签发临时签名 URL | 一次性 token 放 query | **拒绝**：URL 即凭证，泄露即可被复用；本机单用户场景收益为零 |
| D. 主进程下载到临时文件再 `file://` 播放 | 先落盘再播放 | **拒绝**：违反"不缓存试听音频"与条款约束，且中断/清理逻辑复杂 |

B 的实施要点：

- 后端：只允许 `audio/mp4`、`audio/mpeg` 白名单；`Cache-Control: no-store`；`Content-Disposition: inline`；单次响应上限 2 MiB；同用户并发 1 路；上游超时 8 s 建连 / 20 s 读。
- 主进程：`protocol.handle` 里 `net.fetch('http://127.0.0.1:18080' + streamUrl, { headers: { Authorization, Range } })`，把 `status`、`content-type`、`content-range`、`accept-ranges` 原样回传，body 直接 `return new Response(upstream.body, ...)`。
- 中断：播放停止 → 主进程 `AbortController.abort()` → 上游连接断开；后端不计入失败指标。
- 过期：描述符 15 分钟；410 时主进程自动重新 `GET .../preview` 一次再重试，失败则给用户"重新获取试听"按钮。

## 四、M1 遗留核查（2026-12-21）

### 4.1 采集授权 scope 不一致（成立，属缺陷，但修复落在桌面端）

| 事实 | 位置 | 证据等级 |
| --- | --- | --- |
| 桌面端创建授权固定 `scope: 'RAW_AUDIO'` | `musicbridge-desktop/electron/clips.ts:287` | L1（代码核对） |
| 桌面端注释仍写"后端对 scope 硬校验 RAW_AUDIO" | `musicbridge-desktop/electron/capture/consent.ts:13-15`、`clips.ts:366` | L1 |
| 后端已支持 `RAW_AUDIO` / `CAPTURE_LOOPBACK` 白名单 | `musicbridge-backend/.../security/UploadScope.java`、`ConsentService`、`ClipService`、`RecognitionTaskService`、`RecognitionWorker` | L2（`ValidationApiTest`、`ClipServiceTest`、`RecognitionTaskServiceTest` 已覆盖，285 项全过） |

结论：**语义不一致成立**——系统音频回环采集仍以 `RAW_AUDIO` 建授权，后端无法在 scope 层区分"回环采集"与"文件上传"。**但不是功能故障**：后端两种 scope 都接受，采集链路当前可正常跑通，`purpose` 已传 `CAPTURE_PURPOSE`，来源在 purpose 层可辨。

正确语义：回环采集 → `CAPTURE_LOOPBACK`；文件上传/麦克风 → `RAW_AUDIO`；`purpose` 只表达用途，不承担来源区分。

最小补丁（桌面端，4 行，本批**未执行**）：

```ts
// clips.ts
async createConsent(retentionDays: number, purpose = CONSENT_PURPOSE, scope = 'RAW_AUDIO') { … body: JSON.stringify({ scope, purpose, retentionDays }) }
// capture 调用处
return this.createConsent(retentionDays, CAPTURE_PURPOSE, 'CAPTURE_LOOPBACK');
```

需一并验证的四项（验收标准）：
1. 未授权时采集被拒（既有 `ensureConsent` 路径，不新增判断）；
2. 授权后正常采集并上传（scope 记录为 `CAPTURE_LOOPBACK`）；
3. 撤销授权后立即停止采集（既有 revoke 流程不受影响）；
4. 历史授权记录（`scope=RAW_AUDIO`）仍可被上传与识曲消费（后端兼容，已由 `ClipServiceTest`/`RecognitionTaskServiceTest` 覆盖）。

**本批未改桌面端代码**：该目录由另一会话负责，且本轮交付定位是"先确认契约、再与桌面端对齐后编码"。此项列为待对齐第 1 项。

### 4.2 轮询窗口与"上传完成 ≠ 识别完成"（成立）

| 事实 | 位置 | 证据等级 |
| --- | --- | --- |
| 轮询间隔 2000 ms、最多 10 次 → **总窗口 20 s** | `musicbridge-desktop/electron/capture/controller.ts:89-90, 531-546` | L1 |
| 后端任务总时限 `taskTimeoutMs = 60_000`（60 s），另有队列等待 | `RecognitionProperties.java:23`、`RecognitionQueue`（`maxActivePerUser=2`，第 3 个任务提交即 429） | L1 |
| 提交成功后立即 `state:'DONE'`，message "10 秒片段已上传并提交识曲任务" | `capture/controller.ts:513-527` | L1 |

结论：
1. **窗口不足**：20 s < 60 s，正常任务仍 `RUNNING` 时桌面端已停止轮询，面板会停在空候选；配合 4.1 的 `DONE` 语义，用户容易看到"完成但没有结果"。
2. **状态语义混用**：`state='DONE'` 表示"采集+提交完成"，若 UI 用它表示"识别完成"就是误报。上传完成不等于识别完成。

建议（桌面端 + 契约说明，本批不改代码）：
- 轮询改为 **deadline 90 s**（60 s 任务时限 + 30 s 余量），间隔 1 s 起、指数放慢到 3 s；尊重后端 `Retry-After`。
- 新增 `RECOGNIZING` 状态或 `recognitionSettled: boolean`，`DONE` 只表示采集链路结束；识别结果以 `status ∈ {SUCCEEDED, NO_MATCH, FAILED, CANCELLED}` 为终态。
- 契约侧（已写入 [`M2_API_CONTRACT.md`](M2_API_CONTRACT.md)）：`GET /recognitions/{id}` 在 `PENDING`/`RUNNING` 返回 `Retry-After: 1`，客户端最长轮询 90 s；`pollAfterMs` 是**建议值**，不是终态信号。

## 五、是否需要迁移：不需要

| 需求 | 现有承载 | 结论 |
| --- | --- | --- |
| 候选 → 任务 | `recognition_candidate.task_id`（V5） | 已有 |
| 元数据补全结果 | 响应内返回，进程内 10 min TTL 缓存 | 不落库，无需表 |
| 字段级 provenance | 响应 `provenance` / `conflicts` | 不落库 |
| 封面引用 | `music_resource`（`resource_type='COVER'`、`url`、`source_license`、`retrieved_at`） | 已有表、无 Java 读写方 → 只加代码 |
| 试听引用 | `music_resource`（`resource_type='PREVIEW'`、`region`、`quality`） | 同上 |

只有"持久化字段级溯源"或"收藏/历史"才需要 DDL，均不在 M2 范围。

## 六、分批实施顺序与验收标准

| 批次 | 范围 | 验收标准（全部要证据） |
| --- | --- | --- |
| **M2-A** 元数据 | `MusicBrainzMetadataProvider`、`ItunesMetadataProvider`、`MetadataFusionService`、`POST .../enrich` | ① 真实 MB 直查 1 条成功（L1）；② 真实 iTunes TW 1 条成功（L1）；③ 检索命中错艺人时被 S2 艺人校验拒绝并返回 `UNMATCHED`（L2 单测，用真实响应样本做 fixture）；④ 空值不覆盖、冲突入 `conflicts[]`（L2）；⑤ MB 503 重试 ≤2 次后退避（L2，注入 503 桩）；⑥ 任务非 `SUCCEEDED` → 409（L2）；⑦ 跨用户候选 → 404（L2）；⑧ 既有 285 项测试无回归 |
| **M2-B** 封面 | MB `cover-art-archive` 预判 → CAA → iTunes → 404；`GET .../cover` | ① `artwork=false` 时不请求 CAA（L2）；② CAA 307 后超时被记为 `COVER_UPSTREAM_UNREACHABLE` 并降级（L2 桩 + L1 本机复现）；③ 404 返回 `COVER_NOT_FOUND`、桌面端出占位图；④ 响应 `no-store`、不落盘；⑤ 无新增表 |
| **M2-C** 试听 | `ProviderCapability.PREVIEW`、`PreviewService`、`GET .../preview`、`GET .../preview/stream` | ① 真实 iTunes 30 s 片段可完整流式播放（L1，需条款核实后开启）；② Range 请求返回 206 且 `Content-Range` 正确（L2）；③ 416 边界（L2）；④ 410 过期（L2）；⑤ 第二路并发 429 `PREVIEW_BUSY`（L2）；⑥ 服务端无任何音频落盘（L2 断言临时目录为空 + 代码无写文件）；⑦ Deezer 不可达时 `available=false` + `PROVIDER_UNREACHABLE`，不抛 5xx（L2）；⑧ `downloadAllowed=false` 且响应不含第三方 URL（L2） |
| **M2-D** 桌面端 | `enrich:candidate`、`preview:*` IPC、`app://` 协议、面板展示 | 由桌面端会话实现；本批只提供对齐点（契约 §9） |

不做：收藏、历史、下载、歌词、歌单、Provider 后台。M2-C 在条款核实前默认关闭（`itunes.enabled=false` 保持默认）。

## 七、风险与不可行项

| 风险 | 影响 | 处置 |
| --- | --- | --- |
| **iTunes Promo Content 条款未核实**（官方文档域名 DNS 不可达） | 试听代理与封面使用可能不合规 | 契约标 `TERMS_UNVERIFIED`；`itunes` 默认 disabled；**上线前必须人工核对原文**，核对前只允许本机开发验证 |
| **CAA 图片依赖 archive.org，本机不可达** | 封面主路径不通 | 先读 MB `cover-art-archive.artwork`；不通则降级 iTunes 或 404 占位；**不做转存/缓存系统** |
| MusicBrainz search 503 | 补全偶发失败 | 重试 ≤2 次 + 退避；单候选最多 3 次外部请求；禁止批量预取 |
| MB 中文覆盖弱（Pseudo-Release、译名差异） | 专辑名可能为日文/罗马字版本 | 保留原值 + `conflicts[]`，不自动翻译（音译/翻译属后续批次） |
| 标题检索错艺人（实测 `晴天` → 陈松伶） | 错误资料污染面板 | S2 强制艺人交集校验，不满足即 `UNMATCHED` |
| iTunes `country=CN` 返回 0 | 国内用户拿不到试听 | 地区顺序 `TW → HK → US`，响应记录实际 `region` |
| Deezer 不可达 + 条款未核实 | 少一个试听源 | 作为可选源，不可用即 `PROVIDER_UNREACHABLE`，不阻塞主链路 |
| 试听仅 30 s，且不等于完整歌曲 | 用户可能误以为可下载 | `license=STREAMING_PREVIEW_ONLY`、`downloadAllowed=false`、UI 明确"试听片段" |
| 面板串行补全带来的延迟（MB 1 req/s） | 呼出即补全会有 1–3 s 等待 | 面板先渲染识别结果，补全结果异步回填；不做阻塞式加载 |

## 八、待桌面端确认的对齐点

1. 采集授权 scope 改用 `CAPTURE_LOOPBACK`（§4.1，含四项验证）。
2. 轮询窗口改 90 s、引入 `RECOGNIZING` 语义（§4.2）。
3. 试听采用 `app://musicbridge-preview/{candidateId}` 自定义协议，Renderer 不持 Token、不直连第三方（契约 §9.1）。
4. `matchStatus=UNMATCHED` 必须显式展示"未匹配"。
5. 封面 404 时用本地占位图，不做后端图片缓存。
6. 新增 IPC：`enrich:candidate`、`preview:describe`、`preview:stream-url`、`preview:stop`。
