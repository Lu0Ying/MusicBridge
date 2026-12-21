# M2 测试方案（分层 · 2026-12-21）

> 文档性质：**只写文档，未修改任何代码**。基线 `a3a003d`。
> 配套任务拆解：[`M2_TASK_BREAKDOWN.md`](M2_TASK_BREAKDOWN.md)（批次编号 A1–D2、修订点 R1–R8 均引用该文件）。
> 上游契约：[`M2_API_CONTRACT.md`](M2_API_CONTRACT.md)；真实可用性证据：[`M2_IMPLEMENTATION_PLAN.md`](M2_IMPLEMENTATION_PLAN.md)。

---

## 一、测试目标与基线

M2 要证明的不是"接口能返回 JSON"，而是四件事：

1. **补全可信**：标识符优先、艺人校验能挡住错匹配、空值不覆盖、冲突可追溯、未匹配明确标注。
2. **封面真实**：优先使用已验证来源；不可用时降级为占位而不是伪造；不缓存、不转存。
3. **试听真能播**：`HEAD 200` 不算数，必须 `GET` + `Range` + Electron 实际出声。
4. **不泄不外落**：试听音频不落盘、第三方 URL 与令牌不进 Renderer；开始采集/隐藏面板/切歌即释放。

基线（2026-12-21 本机实测）：

| 项 | 结果 | 命令 |
| --- | --- | --- |
| 后端 | 285 项，0 失败，31 跳过（MySQL 集成需 `MB_RUN_MYSQL_IT=true`） | `.\mvnw.cmd -B test` |
| 桌面端 | 24 项，0 失败 | `npm test`（`musicbridge-desktop`） |
| 桌面端类型与构建 | 通过 | `npm run typecheck && npm run build` |

---

## 二、测试分层定义

| 层 | 名称 | 含义 | 允许的网络 | 工具 |
| --- | --- | --- | --- | --- |
| **U** | 单元 | 纯逻辑：映射、仲裁、融合、解析、状态机 | 无 | JUnit 5；`node --test` |
| **S** | 模拟 | HTTP 桩、夹具、MockMvc、MySQL 集成 | 仅 localhost 桩 | `MockRestServiceServer`（先例 `RestClientAuddApiClientTest`）、`MockMvc`、`MB_RUN_MYSQL_IT=true` |
| **R** | 真实 API | 真实第三方调用（手工、串行、限额） | 外网 | curl / 脚本，逐条记录 |
| **E** | 真机端到端 | Electron 实际播放、面板交互、释放与不落盘 | 外网 | 手工操作 + 目录快照 |

**规则**：U/S 必须在 CI 可重复；R 不允许写成自动化测试（额度与条款约束）；E 必须留截图与日志。任一结论必须标注所属层。

---

## 三、门禁与命令

| 门禁 | 命令 | 判定 |
| --- | --- | --- |
| 后端全量 | `.\mvnw.cmd -B test` | 全过；数量 ≥ 285（新增用例只能增加） |
| 后端 MySQL 集成 | `MB_RUN_MYSQL_IT=true` + `MYSQL_TEST_URL/USER/PASSWORD` | 涉及"零写入"断言的批次必开 |
| 桌面端 | `npm run typecheck && npm test` | 全过；数量 ≥ 24 |
| 桌面端构建 | `npm run build` | 通过 |
| 迁移零新增 | `db/migration` 文件清单不变 | V1–V7 共 7 个 |
| 敏感信息 | `git diff` 与 `git status` 人工检查 | 无令牌、无密码、无个人绝对路径 |

> R 层调用不计入 CI；每次执行后在验收记录中登记，避免重复消耗与超限。

---

## 四、用例矩阵

### 4.1 M2-A1 元数据适配器

| ID | 层 | 用例 | 断言 |
| --- | --- | --- | --- |
| A1-U1 | U | MB `recording` + `artist-credits` + `releases` → `MetadataRecord` | 艺人列表顺序保留；`length` → `Duration`；`releaseDate` 取最早；`externalIds.ISRC` 有值；`coverUrls` 为空 |
| A1-U2 | U | MB `release` → `ReleaseDTO` | `date`/`country`/`status`/`mediumFormat` 映射正确；缺字段为 `null` |
| A1-U3 | U | iTunes `results[0]` → `MetadataRecord` | `trackName`/`artistName`/`collectionName`/`releaseDate`/`trackTimeMillis` 映射；`artworkUrl100` 升 `600x600` |
| A1-U4 | U | iTunes 缺 `collectionName`、缺 `releaseDate` | 字段为 `null`，**不补造**、不继承候选值 |
| A1-U5 | U | iTunes `resultCount=0` | `hasMatch()==false`，不抛异常 |
| A1-S1 | S | 请求构造（中文/空格艺人、`entity=song`、`country` 顺序） | `MockRestServiceServer` 断言 URL 与查询参数编码 |
| A1-S2 | S | 上游 503 | 透传 `ProviderException(TEMPORARY_UNAVAILABLE)`，适配器内不重试 |
| A1-S3 | S | 上游 429 带 `Retry-After` | `Retry-After` 原样上抛，由 `ProviderManager` 决策 |
| A1-S4 | S | 配置绑定 | `itunes`/`musicbrainz` 默认 `enabled=false`；`musicbridge.providers.entries.itunes.base-url` 指向桩后生效 |
| A1-S5 | S | `User-Agent` | MB 请求头含可识别 UA（`MusicBridge-MVP/...`），iTunes 请求头不为空 |
| A1-C1 | 静态 | 全仓检索适配器实现 | 无 `Thread.sleep` 重试、无 `logger.info` 打原始响应、无密钥 |

### 4.2 M2-A2 融合服务

| ID | 层 | 用例 | 断言 |
| --- | --- | --- | --- |
| A2-U1 | U | S1：候选 `ISRC` 直查命中 | `matchStatus=MATCHED`、`confidence=0.95` |
| A2-U2 | U | S1：候选 `MBID` 直查命中（合成数据） | 同上；不伪造 MBID |
| A2-U3 | U | S2：标题全半角/空格/大小写差异 + 艺人交集 + 时长差 1 ms | `PARTIAL`、`0.75` |
| A2-U4 | U | S2 时长边界 | 差 5000 ms 通过；5001 ms 不通过 |
| A2-U5 | U | **反例**：`晴天` + 周杰倫 的候选，MB top hit 为陈松伶（fixture） | `UNMATCHED`，**不得**返回陈松伶资料 |
| A2-U6 | U | 空值不覆盖 | MB `album=null` 时保留 iTunes 值；两者皆空保留候选值 |
| A2-U7 | U | 冲突记录 | `葉惠美`(MB) vs `叶惠美`(iTunes) → `chosen=葉惠美`、`conflicts[0].reason=SOURCE_PRIORITY` |
| A2-U8 | U | 多发行日期 | 取最早日期；其余日期入 `conflicts[]` 或按契约记录 |
| A2-U9 | U | `durationMs` 优先级 | 候选识别时长优先于 MB `length` 与 iTunes `trackTimeMillis` |
| A2-U10 | U | `UNMATCHED` 回填 | `metadata` 为候选原值；`provenance` 全 `RECOGNITION_CANDIDATE`；`cover.available=false`；`url=null` |
| A2-U11 | U | 标识符缺失 | `isrc`/`recordingMbid`/`releaseMbid` 为 `null`，不推算 |
| A2-U12 | U | 艺人集合不同 | 取高优先级源全集，冲突入 `conflicts[]` |
| A2-U13 | U | provenance 完整性 | 每个非空字段都有来源；`durationMs` 来源为候选 |
| A2-S1 | S | 真实响应样本夹具 | `src/test/resources/fixtures/` 中样本可被解析；夹具不含密钥、不含个人路径 |

### 4.3 M2-A3 `enrich` 端点

| ID | 层 | 用例 | 断言 |
| --- | --- | --- | --- |
| A3-S1 | S | 无令牌 | 401 `UNAUTHENTICATED` |
| A3-S2 | S | 路径非 UUID | 400 `VALIDATION_FAILED` |
| A3-S3 | S | 任务属他人 / 不存在 | 404 `NOT_FOUND`（不泄露存在性） |
| A3-S4 | S | 任务 `PENDING`/`RUNNING`/`NO_MATCH`/`FAILED` | 409 `CONFLICT` + `TASK_NOT_SUCCEEDED` |
| A3-S5 | S | 候选不属于该任务 | 404 `NOT_FOUND` |
| A3-S6 | S | 无可用元数据 Provider（全部 disabled） | 503 `METADATA_UNAVAILABLE`，`retryable=true` |
| A3-S7 | S | 正常补全 | 200，字段与契约 §3.3 一一对齐（含 `cached`、`generatedAt`） |
| A3-S8 | S | `UNMATCHED` 时零写入 | `recognition_task`/`recognition_candidate`/`music_resource`/`release` 行数不变（MySQL IT） |
| A3-S9 | S | 缓存命中 | 第二次请求 `cached=true`，`provider_call_log` 无新增记录 |
| A3-S10 | S | 同一候选 30 s 内重复 + 上游 503 | 429 `RATE_LIMITED` |
| A3-S11 | S | 响应安全 | 无第三方 URL、无令牌、无原始上游报文 |
| A3-S12 | S | 方法/路径约束 | `POST` + `Content-Type: application/json`；其它方法 405 |

### 4.4 M2-B1 封面端点

| ID | 层 | 用例 | 断言 |
| --- | --- | --- | --- |
| B1-S1 | S | `size` 白名单 | `250`/`500` 通过；`333`、`0`、`abc` → 400 |
| B1-S2 | S | MB `artwork=false` | 请求计数中 **无** CAA 调用 |
| B1-S3 | S | CAA 307 → 跟随超时 | 502 `COVER_UPSTREAM_FAILED`；不落盘 |
| B1-S4 | S | 上游 404 | 404 `COVER_NOT_FOUND` |
| B1-S5 | S | 非图片 `Content-Type` | 拒绝（状态码与 `code` 固定并写入契约附录） |
| B1-S6 | S | 上游响应 > 2 MiB | 502，中止传输 |
| B1-S7 | S | 响应头 | `Cache-Control: no-store`、`Content-Disposition: inline`、`X-Cover-Source` |
| B1-S8 | S | 不落盘 | `java.io.tmpdir` 前后文件数/总字节不变 |
| B1-C1 | 静态 | 代码检索 | 无 `writeFile`/`Files.write`/本地封面目录 |

### 4.5 M2-C1 试听描述符

| ID | 层 | 用例 | 断言 |
| --- | --- | --- | --- |
| C1-U1 | U | iTunes TW 命中 | `available=true`、`region=TW`、`durationSeconds=30`、`mimeType=audio/mp4` |
| C1-U2 | U | TW 空 → HK 命中 | `region=HK`，记录实际地区 |
| C1-U3 | U | TW/HK 空 → US | `region=US` |
| C1-U4 | U | 三地区全空 | `available=false`、`reason=NO_PREVIEW_FOUND` |
| C1-U5 | U | 上游超时/连接失败 | `reason=PROVIDER_UNREACHABLE`，`detail` 记录来源标签（不展示给用户） |
| C1-U6 | U | 15 min 内二次请求 | 复用描述符，无第二次外部调用 |
| C1-U7 | U | 契约字段 | `downloadAllowed=false`；`license=STREAMING_PREVIEW_ONLY`；`streamUrl` 以 `/api/v1/` 开头 |
| C1-S1 | S | 响应 schema | 不可用时所有字段显式为 `null`，不省略、不返回静默空对象 |
| C1-S2 | S | iTunes `previewUrl` 缺失 | `available=false` + `NO_PREVIEW_FOUND` |
| C1-S3 | S | **禁止 HEAD 判可用**（R5） | 桩只放行 `GET`；实现若发 `HEAD` 测试立即失败 |
| C1-S4 | S | 无 Deezer 依赖（R8） | 启动上下文无 `deezer` 配置/Bean；不存在未实现的死代码分支 |

### 4.6 M2-C2 试听流

| ID | 层 | 用例 | 断言 |
| --- | --- | --- | --- |
| C2-S1 | S | 全量请求 | 200；`Content-Type` 白名单；`Accept-Ranges: bytes`；`Content-Length` 与上游一致 |
| C2-S2 | S | `Range: bytes=0-1023` | 206；`Content-Range: bytes 0-1023/total` |
| C2-S3 | S | 越界 Range | 416；`Content-Range: bytes */total` |
| C2-S4 | S | 非法 Range 头 | 固定行为（忽略或 400），写入契约附录后不得反复变更 |
| C2-S5 | S | 上游 4xx/5xx | 502 `PREVIEW_UPSTREAM_FAILED` |
| C2-S6 | S | 上游超时 | 504 `PREVIEW_TIMEOUT` |
| C2-S7 | S | 描述符过期 | 410 `PREVIEW_EXPIRED` |
| C2-S8 | S | 同用户并发 2 路 | 第二路 429 `PREVIEW_BUSY`；第一路结束后可重试 |
| C2-S9 | S | 响应 > 2 MiB | 502，连接中止，不返回部分文件落盘 |
| C2-S10 | S | 响应头 | `no-store`、`inline`、`X-Preview-Source`；响应内无第三方 URL |
| C2-S11 | S | 无令牌 | 401 |
| C2-S12 | S | 流式而非聚合 | 上游分块读取时首字节在整包结束前即可输出（暂停上游后仍能读到已发字节） |
| C2-S13 | S | 不落盘 | tmpdir 快照不变；无 `Content-Disposition: attachment` |
| C2-S14 | S | 中断 | 客户端断开 → 上游连接关闭（桩断言读端被关闭），不计入失败指标 |

### 4.7 M2-C3 桌面端播放与释放

| ID | 层 | 用例 | 断言 |
| --- | --- | --- | --- |
| C3-U1 | U | `streamUrl` 生成 | 仅含 `candidateId`；正则不匹配 `http://`/`https://`/`Bearer`/`token` |
| C3-U2 | U | 描述符过期 | 自动重新 `describe` 一次；仍失败返回可展示错误 |
| C3-U3 | U | `stop()` 幂等 | 连续调用不抛错，引用计数归零 |
| C3-U4 | U | 切换候选 | 旧 `AbortController` 被 abort，新请求独立 |
| C3-U5 | U | 契约解析 | `available`/`reason`/`expiresAt`/`mimeType` 正确；未知 `reason` 回退通用文案 |
| C3-U6 | U | reason → 文案 | 五项逐一映射；不展示 `detail` |
| C3-E1 | E | 实际播放 | 30 s 片段出声；`currentTime` 单调增长；`ended` 触发 |
| C3-E2 | E | 播放中开始采集（R6） | `<audio>` 立即暂停、`src` 清空、主进程 abort 日志出现；采集正常开始 |
| C3-E3 | E | 播放中隐藏面板（R6） | 同上；无残留进程/连接 |
| C3-E4 | E | 播放中切换候选（R6） | 旧流断开，新候选可正常 describe + 播放 |
| C3-E5 | E | 不落盘 | 播放前后 `userData`、系统临时目录、Electron Cache 目录总字节无增长（±4 KB 日志误差） |
| C3-E6 | E | 令牌与第三方不暴露 | DevTools：`<audio>.src` 为 `app://...`；Network 无 `itunes.apple.com`；`dist/` 产物中检索 `Bearer` 只出现在主进程产物 |
| C3-E7 | E | 断网 | 显示 `PROVIDER_UNREACHABLE` 文案与重试入口，不静默、不假装成功 |

### 4.8 M2-D1 面板展示 / M2-D2 端到端

| ID | 层 | 用例 | 断言 |
| --- | --- | --- | --- |
| D1-U1 | U | 结果卡投影 | `matchStatus`、`provenance`、`cover.available`、`reason` 均进入视图模型 |
| D1-U2 | U | 未匹配态 | `UNMATCHED` 显示"未匹配（仅识别结果，未核实）"，不出现"已核实" |
| D1-E1 | E | 有封面 | 封面与发行年显示，来源标注正确 |
| D1-E2 | E | 无封面 | 占位图，无破图、无错误弹窗 |
| D2-E1 | E | 主链路 | 呼出 → 采集 → 真实识别 → 补全 → 封面 → 试听 → 隐藏，每步有判据（见 §七） |
| D2-E2 | E | 失败四连 | 断网 / 无试听 / 无封面 / 无匹配：文案互不混淆，均有降级或重试入口 |
| D2-C1 | 静态 | M1 零改动 | `git diff a3a003d -- musicbridge-desktop/electron/capture musicbridge-desktop/electron/recognition-policy.ts musicbridge-desktop/electron/clips.ts` 为空 |
| D2-C2 | 静态 | 白名单改动 | 桌面端变更仅限 `main.ts`/`preload.ts`/`preview.ts`/`panel/*`/`types.ts`/`tests/*` |

---

## 五、真实 API 调用计划（R 层）

> 所有 R 层调用**必须串行**执行，逐条登记。下表的上限是"一次完整 M2 验收"的预算，不含调试；调试同样计数。

| 编号 | 调用 | 单次验收上限 | 额度/成本 | 条款与限制 | 记录字段 |
| --- | --- | --- | --- | --- | --- |
| R-MB-1 | MB `recording` 直查（ISRC 优先） | 3 | 免费 | 1 req/s；必须带可识别 UA；过载 503 需退避；禁止批量预取 | 时间、MBID/ISRC、状态码、字节数、重试次数 |
| R-MB-2 | MB `recording?query=recording+artist` 检索 | 3 | 免费 | 同上；必须做艺人校验 | 查询词、top hit 艺人、是否被 S2 拒绝 |
| R-MB-3 | MB `release` 查询（`inc=artist-credits`/`labels`） | 2 | 免费 | 同上；用于 `cover-art-archive.artwork` 预判与最早发行日期 | release MBID、`artwork` 标记 |
| R-CAA-1 | CAA `front-250/500` | 2 | 免费 | 图片托管在 `archive.org`，本机大概率超时；版权归发行方，**不得转存/转售** | 状态码（含 307）、是否超时、字节数 |
| R-IT-1 | iTunes `search`（`country=TW/HK/US`） | 3 | 免费、无 Key | Promo Content 条款**未核实**（官方文档域名 DNS 失败）；仅本机开发验证 | 地区、`resultCount`、`previewUrl` 是否非空 |
| R-IT-2 | iTunes `previewUrl` **GET**（含一次 Range） | 2 | 免费、无 Key | 仅流式、禁缓存/转存；需注明 courtesy of iTunes（条款核实后定稿） | 方法、状态码、`Content-Type`、字节数、Range 是否 206 |
| R-IT-3 | iTunes `artworkUrl` 600×600 GET | 1 | 免费、无 Key | 同上；不得落盘 | 状态码、`Content-Type`、字节数、尺寸 |
| R-DZ-1 | Deezer 任何端点 | **0** | — | 本机不可达 + 条款未核实；M2 不实现（R8） | 仅登记"未调用" |
| R-AUDD-1 | AudD 任何端点 | **0** | 300 次免费额度（消耗型） | M2 不需要识别；误调用即消耗额度并可能产生费用 | 仅登记"未调用" |

**合计**：一次完整 M2 验收的外部请求预算 ≤ 16 次（MB ≤8、CAA ≤2、iTunes ≤6）。全部为免费读接口，不消耗付费额度，但受条款与限流约束。

**R 层三条硬规则**

1. **不允许用 `HEAD` 作为可用性结论**（R5）。R-IT-2 必须用 `GET`，并至少验证一次 `Range` 返回 206。
2. **不允许并发的 MB 请求**：任何批量脚本必须串行 + ≥1 s 间隔，否则 503 会被误判为"服务不可用"。
3. **失败必须如实记录**：超时、503、0 结果都写入验收记录，不得用重试成功覆盖首次失败。

---

## 六、试听专项（用户硬要求逐条落实）

| 要求 | 验证手段 | 层 |
| --- | --- | --- |
| iTunes 为已验证来源，Deezer 不是必需依赖 | C1-U1–U4 走 iTunes；C1-S4 断言无 Deezer 依赖 | U/S |
| `HEAD 200` 不等于可播放 | C1-S3 桩只放行 GET；R-IT-2 用 GET；E 层实际出声 | S/R/E |
| 覆盖 GET、Range（如需要）、Electron 实际播放 | C2-S1–S3、C3-E1（含 seek 到 20 s 触发 206） | S/E |
| 试听音频不缓存、不落盘 | C2-S13、C3-E5（tmpdir/userData/Cache 快照对比） | S/E |
| 第三方 URL 与服务端凭据不暴露给 Renderer | C3-U1、C3-E6（DevTools + 产物检索） | U/E |
| 开始采集、隐藏面板、切换歌曲须暂停并释放 | C3-E2/E3/E4 + `preview.stop()` 调用日志 | E |

补充判据：

- **实际播放成功**的定义：`<audio>` 触发 `playing`，`currentTime` 增长 ≥ 3 s，无 `error` 事件，且 `duration` 与描述符 `durationSeconds` 相差 ≤ 1 s。
- **释放成功**的定义：`<audio>.paused === true`、`src` 为空、主进程日志出现 `preview aborted`、后端流连接断开（后端日志无 5xx 记录）。
- **不落盘**的取证：播放前后分别执行 `Get-ChildItem -Recurse $env:TEMP | Measure-Object Length -Sum` 与 `userData` 同口径统计，差值需可解释（±4 KB 日志）。

---

## 七、真机端到端脚本（E 层）

前置：`MB_PROFILE=mvp`；`ITUNES_ENABLED=true`；`MUSICBRAINZ_ENABLED=true`；AudD 已配置或 Mock 已按要求关闭（Mock 结果不得进入本验收）；后端/桌面端均为当前分支构建。

| 步 | 操作 | 通过判据 | 记录 |
| --- | --- | --- | --- |
| 1 | 启动后端与桌面端 | `/ready` 就绪；面板可呼出 | 日志 |
| 2 | 播放视频并 `Ctrl+Shift+M` 呼出 | 面板出现，采集状态条可交互 | 截图 |
| 3 | 采集 → 识别 | ≤15 s 出现真实识别结果 | 截图 + 任务 ID |
| 4 | 观察补全结果 | 有封面/发行年，或明确"未核实/未匹配" | 截图 |
| 5 | 点试听 | 实际出声 30 s，标注来源与"30 秒试听" | 截图 + `currentTime` |
| 6 | 播放中开始采集 | 试听立即停止并释放，采集正常 | 日志 |
| 7 | 播放中隐藏面板 | 试听停止、采集停止（默认）、无残留连接 | 日志 |
| 8 | 切换候选 | 旧流断开，新候选可播 | 日志 |
| 9 | 断网重试 | 试听显示 `PROVIDER_UNREACHABLE` 文案，可重试；识别结果仍在 | 截图 |
| 10 | 全流程结束后检查目录 | 无音频文件残留；临时目录与 `userData` 无异常增长 | 目录清单 |

> 若第 3 步因 AudD 额度/配置不可用，则如实记录"M1 未完整通过，M2 端到端未开始"，**不得**用 Mock 结果继续后续步骤冒充。

---

## 八、失败与降级矩阵

| 场景 | 期望 HTTP / code | 期望 UI | 断言层 |
| --- | --- | --- | --- |
| 无可用元数据源 | 503 `METADATA_UNAVAILABLE` | "资料补全暂不可用，可重试" | S |
| 任务未成功 | 409 `TASK_NOT_SUCCEEDED` | 不该出现（面板只在终态后调用） | S |
| 源可用但没匹配 | 200 `matchStatus=UNMATCHED` | "未匹配（仅识别结果，未核实）" | U/S |
| 无试听 | 200 `available=false` / `NO_PREVIEW_FOUND` | "该歌曲暂无试听片段" | U/S |
| 地区不支持 | 200 `REGION_NOT_SUPPORTED` | "当前地区暂不支持该歌曲试听" | U |
| 试听服务不可达 | 200 `PROVIDER_UNREACHABLE`（描述符层）/ 502/504（流层） | "试听服务暂时连不上，请稍后重试" | S/E |
| 上游限流 | 200 `UPSTREAM_LIMITED` + `retryAfterSeconds` | "试听请求过于频繁，请稍后重试" | U/S |
| 条款未核实 | 200 `TERMS_UNVERIFIED` | "该来源的使用条款尚未核实，暂不提供试听" | U |
| 描述符过期 | 410 `PREVIEW_EXPIRED` | 自动重取一次；再失败给"重新获取试听" | S/E |
| 并发第二路 | 429 `PREVIEW_BUSY` | "已有试听在播放" | S |
| 封面不存在 | 404 `COVER_NOT_FOUND` | 占位图，不报错 | S/E |
| 封面上游失败 | 502 `COVER_UPSTREAM_FAILED` | 占位图 + 可重试 | S |
| 流超限 | 502 `PREVIEW_UPSTREAM_FAILED` | "试听中断，请重试" | S |

`reason` 与错误码的对应关系以 [`M2_API_CONTRACT.md`](M2_API_CONTRACT.md) §4.2、§十 为准；本表只增补 UI 文案断言，不改变契约语义。

---

## 九、不可自动化项与记录要求

| 项 | 原因 | 处理 |
| --- | --- | --- |
| 真实第三方调用 | 额度、限流、条款 | 手工、串行、逐条登记（§五） |
| Electron 实际播放 | 依赖真实解码器与声卡 | E 层手工 + 录屏/截图 |
| 条款合规判定 | 官方文档域名不可达 | 标记"待人工核对"；核对前默认关闭 |
| 封面版权与展示限制 | 内容版权归发行方 | 只做代理展示，不转存；UI 标注来源 |
| Mock 隔离 | Mock 仅 local/test 可注册 | 静态断言 + 启动失败用例（既有守卫） |

**验收证据目录**（实施批创建，不入库）：

```
evidence/m2/
  external-calls-<date>.jsonl    # R 层逐条记录（方法/URL/状态码/字节数/耗时）
  preview-playback-<date>.png    # 实际播放截图
  preview-release-log-<date>.log # 开始采集/隐藏/切歌时的 abort 日志
  dir-snapshot-before.txt        # 不落盘取证（前后两份）
  dir-snapshot-after.txt
  enrich-sample-<date>.json      # 脱敏后的补全响应样本
```

---

## 十、回归与交接判定

M2 完成（可交接）的最低条件：

1. U/S 用例全部通过，后端 ≥285 项、桌面端 ≥24 项且无跳过以外的失败。
2. R 层记录齐全，且**没有任何**`HEAD` 作为可用性结论的证据。
3. E 层脚本十步全绿，或未通过项有明确原因且未被包装为成功。
4. `git diff` 检查：无 M1 逻辑改动（D2-C1）、无迁移新增、无敏感信息。
5. R1–R8 修订点已由用户确认或明确记录为"按建议实现、待后续正式修订契约"。
