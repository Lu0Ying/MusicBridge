# MusicBridge Phase 2 现状盘点与实施规划

> 文档性质：只读盘点 + 实施规划，不含代码改动、迁移变更、契约变更与第三方注册。
> 盘点日期：2026-12-20
> 仓库：`Lu0Ying/MusicBridge`，分支 `master`，本地与 `origin/master` 一致（0 领先 / 0 落后），HEAD `6483ad3`（`feat(phase1.10): 服务端拒绝 Mock 识别结果入库`）。
> 后端测试基线：`src/test` 下 33 个测试文件、254 个 `@Test`（本次静态统计）；`PROJECT_PROGRESS.md` 第 11 行记录 `Tests run: 254, Failures: 0, Errors: 0, Skipped: 0`。本次未重跑测试（只读任务，避免改动 `target/`）。
> 结论标注口径：**【已实现】**=已实现且有代码证据；**【已设计未实现】**=已有设计/表/接口但无生产代码路径；**【官方确认】**=官方资料已确认；**【待验证】**=尚待实际验证；**【建议新增】**=建议新增。

---

## 1. 当前实现盘点及代码证据

### 1.1 端到端已打通的链路（实测与代码双证据）

| 能力 | 实现位置 | 证据类型 |
| --- | --- | --- |
| 认证与会话（单机单账号，token 只留主进程） | `musicbridge-backend/.../security/`、`musicbridge-desktop/electron/auth.ts` | 【已实现】 |
| 文件导入 → 片段上传 `/clips` → 授权撤销与过期清理 | `clips/ClipService.java`、`web/clips/ClipController.java` | 【已实现】 |
| 异步识曲 `/recognitions`（提交/轮询/确认） | `recognition/RecognitionTaskService.java`、`RecognitionWorker.java`、`web/recognitions/RecognitionController.java` | 【已实现】 |
| 确认入库（Work 占位 + Recording + `external_ref` + `user_library` + 两类事件） | `recognition/RecognitionConfirmService.java` | 【已实现】 |
| 曲库只读分页 `GET /api/v1/library/recordings` | `web/library/LibraryController.java`、`library/LibraryService.java`、`library/JdbcLibraryRepository.java` | 【已实现】 |
| ProviderManager（选路/重试/切换/熔断/限流/缓存/single-flight/计量） | `provider/manager/ProviderManager.java`（26.7 KB） | 【已实现】 |
| `provider_call_log` 持久化（V6） | `provider/observability/JdbcProviderCallLogRecorder.java`、`db/migration/V6__provider_call_log_task_outcome.sql` | 【已实现】 |
| Mock 隔离（服务端 403 + 启动期 profile 守卫 + 桌面端 UI 拦截） | `RecognitionConfirmService.java:71-76`、`provider/registry/ProviderRegistry.java:32-51` | 【已实现】 |

后端 HTTP 表面实测只有这些：`GET /health`、`GET /ready`、`POST|GET /api/v1/clips`、`POST|GET /api/v1/recognitions`、`POST /api/v1/recognitions/{id}/confirm`、`GET /api/v1/library/recordings`、`GET /api/v1/admin/traces/{traceId}`，外加认证/授权/Provider 管理端点（`grep @GetMapping|@PostMapping` 于 `web/` 目录）。**没有曲目详情、没有搜索、没有收藏切换、没有元数据刷新、没有歌词端点。**

### 1.2 曲库四层实体的真实结构

表结构来源：`musicbridge-backend/src/main/resources/db/migration/V1__core_schema.sql`。

| 表 | 关键列 | 与 Phase 2 相关的判断 |
| --- | --- | --- |
| `work`（L6-22） | `title`、`mb_work_id`、`is_local_placeholder`、`language`、`source_provider`、`source_record_id`、`retrieved_at` | 有占位标记；**无作曲家/作词家列**，而 `WorkDTO` 有 `composers`/`lyricists`（`provider/dto/WorkDTO.java`）【已实现】结构 / 【已设计未实现】映射 |
| `recording`（L24-46） | `work_id`、`title`、`artist_credits JSON`、`duration_ms`、`version_type`、`mb_recording_id` | 艺人是**字符串数组 JSON**，无 `artist` 实体、无 MB artist id【已实现】 |
| `release`（L49-66） | `title`、`mb_release_id`、`release_group_id`、`country`、`release_date`、`status`、`medium_format` | **无 `is_local_placeholder`**，与 `work` 不一致；**无封面列**【已实现】结构缺口 |
| `release_track`（L68-83） | `release_id`、`recording_id`、`disc_number`、`track_number`、`position` | 表达"同录音多发行"的正确位置【已实现】 |
| `external_ref`（L143-159） | `entity_type`、`entity_id`、`id_type`、`id_value`、`source_provider`、`is_primary` | `id_type` 仅允许 `ISRC/MBID/SPOTIFY_ID/ITUNES_ID/ACOUSTID`；**缺 `source_record_id`/`source_license`/`retrieved_at`**，与项目"外部数据必须四项留痕"的既有约定不一致【已实现】结构 / 【建议新增】补齐 |
| `user_library`（L254-266） | `user_id`、`recording_id`、`added_at`、`source`、`favorite` | 唯一键 `(user_id, recording_id)`；**无移除标记、无用户备注、无用户修正字段**【已实现】 |
| `field_provenance`（L177-191） | `entity_type`、`entity_id`、`field_name`、`source_provider`、`source_record_id`、`value_hash` | 表已建，**生产代码零写入**（`grep field_provenance` 仅命中 SQL 文件）【已设计未实现】 |
| `lyrics` / `lyric_line`（L105-141） | `kind`、`language`、`provider_id`、`plain_text`、`start_ms`/`end_ms` | 已能表达普通/同步歌词、多版本多来源【已实现】结构 |
| `recording_relation`（L193-228） | 只允许 `SAME_WORK_DIFFERENT_RECORDING` | 表已建，**生产代码零写入**【已设计未实现】 |
| `music_resource`（L85-103）、`local_media`（L230-252）、`playlist`（L269-292） | — | 均**只有表，无任何生产代码写入**（`grep` 仅命中迁移文件）【已设计未实现】 |
| `music_event`（L294-311） | `event_type` 仅 `RECOGNIZED/CONFIRMED/ADDED_TO_LIBRARY` | Phase 2 若要记录"补全/覆盖/移除"事件，必须迁移【已实现】限制 |

### 1.3 确认入库的实际行为（Phase 2 的核心起点）

`recognition/RecognitionConfirmService.java`：

- `createRecording()`（L118-127）只写 `title`、`artists`、`durationMs`，`Work` 固定 `is_local_placeholder=true`、`source_provider='LOCAL'`，`Recording` 固定 `source_provider='LOCAL'`、`source_record_id=candidateId`。
- **候选里的 `album` 与 `candidateReleaseHint` 被丢弃**（`recognition_candidate` 表存了它们，`V5__recognition_task.sql:50-53`，但确认时未写入任何 Release）。
- 复用既有记录的判据只有 `MBID` → `ISRC`（L104-116）；无标题/艺人/时长近似匹配。
- `external_ref` 写入用 `INSERT ... ON DUPLICATE KEY UPDATE id = id`（`catalog/JdbcCatalogRepository.java:54-60`），唯一键是 `(id_type, id_value)` 全局唯一。**当该 ISRC/MBID 已被别的 Recording 占用时，写入被静默吞掉，既不报错也不建立关联。**

结论：**当前曲库中的每条记录都是"本地占位 Work + LOCAL Recording"，没有专辑、没有发行、没有封面、没有任何字段级来源。** 这正是 Phase 2 要解决的问题，也是最大的产品断层。【已实现】现状

### 1.4 元数据 Provider：只有接口与 Mock

| 事实 | 证据 |
| --- | --- |
| `MetadataProvider` 接口与 `MetadataQuery`/`MetadataRecord` 四层 DTO 已定义 | `provider/metadata/MetadataProvider.java`、`provider/dto/MetadataRecord.java` |
| `ProviderManager.lookupMetadata()` 已实现（含缓存、single-flight、降级） | `provider/manager/ProviderManager.java:149-159` |
| **没有任何生产代码调用 `lookupMetadata`** | 全仓 `grep MetadataProvider` 只命中接口、Mock 与 ProviderManager 内部 |
| 唯一实现是 `MockMetadataProvider`，固定返回《晴天》/《叶惠美》 | `provider/mock/MockMetadataProvider.java:43-57` |
| 配置里已有 `musicbrainz`、`itunes` 条目（含 base-url、限流参数）但**无对应适配器类** | `application.yml:152-165`；`provider/` 下只有 `audd/` 子包 |

即：配置是"悬空配置"，能力是"空转能力"。【已设计未实现】

### 1.5 歌词：表、DTO、写入服务齐备，但没有入口

| 事实 | 证据 |
| --- | --- |
| `LyricsProvider`/`LyricsQuery`/`LyricsDTO`/`LyricsKind` 已定义 | `provider/lyrics/` |
| `ProviderManager.fetchLyrics()` 已实现 | `provider/manager/ProviderManager.java:161-173` |
| 唯一实现是 `MockLyricsProvider` | `provider/mock/MockLyricsProvider.java` |
| `LyricsConsistencyService` 已实现插入歌词、插行、跨表一致性校验、孤儿检测 | `lyrics/LyricsConsistencyService.java` |
| **该服务只被测试引用，无 HTTP 端点、无 Provider 调用** | `grep LyricsConsistencyService` 仅命中 `src/test` |
| 配置里有 `lrclib` 条目（base-url、0.4 req/s）但无适配器 | `application.yml:166-172` |

【已设计未实现】

### 1.6 桌面端现状

单页纵向堆叠，无路由：连接配置 / 后端连接状态 / 本机会话 / 文件导入 / 识曲 / 个人曲库（只读）/ 后端进程（`musicbridge-desktop/src/App.tsx`，7 个 `<h2>`）。

| 事实 | 证据 |
| --- | --- |
| 曲库卡片展示的是 `recordingId`、`versionType`、`releaseTrack` 位次、`release` 介质等技术字段 | `App.tsx:1436-1489` |
| 曲库无封面、无专辑名（API 不返回）、无详情入口、无收藏切换、无搜索 | `src/types.ts:215-273`（`LibraryRecording` 无 album/cover）+ `LibraryController` 仅一个 GET |
| 候选结果展示完整（艺人/专辑/时长/匹配度/外部标识），Mock 有红色徽标且禁止入库 | `App.tsx:1288-1363` |
| 确认后只显示 `recordingId` 文本，不跳转曲库、不触发补全、不提示下一步 | `App.tsx:1365-1379` |
| 空曲库、后端断开、未登录、旧数据过期均有显式文案（不伪造数据） | `App.tsx:1395-1401`、`1425-1426` |
| IPC 白名单共 15 个通道，无元数据/歌词/详情通道 | `electron/preload.ts:3-44` |

### 1.7 工程与依赖现状

- Java 21 + Spring Boot（web/validation/jdbc）+ Flyway + MySQL Connector + Caffeine + jaudiotagger + springdoc（`musicbridge-backend/pom.xml:21-71`）。**没有 HTTP 图片处理库、没有 JSON-LD/XML 解析专用库**（MusicBrainz 返回 XML 或 JSON，需用现有 Jackson；`spring-boot-starter-web` 已自带 `RestClient`）。
- 缓存 TTL 矩阵已含 `metadata: 7d`、`cover: 30d`、`lyrics-plain: 30d`、`lyrics-synced: 90d`（`application.yml:64-76`），说明缓存策略已预留，但 `cover` 与 `metadata` 分类**没有任何业务在写**。【已实现】配置 / 【已设计未实现】使用
- Mock 只在 `local`/`test` profile 可启用（`application-local.yml:13-23` + `ProviderRegistry.java:32-51`），`remote`/`prod` 启用即启动失败。

---

## 2. 当前产品流程与主要缺口

### 2.1 用户旅程的实际状态

```
选文件 → 本地预检 → 授权 → 上传 /clips → 提交识曲 → 轮询 → 看到候选（歌名/艺人/专辑/时长/匹配度）
   → 点"确认并加入曲库" → 返回 recordingId → 手动刷新曲库 → 看到一条"本地占位"记录
```

【已实现】前半段有端到端证据（`research/musicbridge-phase1/DEMO_ENV.md`、`PROJECT_PROGRESS.md` 记录的 Phase 1.4 演示环境 E2E）；后半段（确认后的资料完整性）**断在这一步**。

### 2.2 三个断点

1. **确认即丢信息**：候选明明带了专辑名和发行日期提示，确认时只落 `title/artists/duration`，专辑永久为 `null`。【已实现】的代码行为
2. **入库后没有"变完整"的路径**：没有补全端点、没有详情页、没有封面、没有字段来源；曲库只是"识曲结果的收纳盒"。【已实现】的缺失
3. **没有"资料是否可信"的表达**：`field_provenance` 空表，用户无法看到某字段来自哪里、也无法区分"Provider 给的"与"用户改的"。【已设计未实现】

### 2.3 现有数据模型表达不了的情况

| 情况 | 现状 |
| --- | --- |
| 同一作品的不同录音（原版/翻唱/Live） | 靠 `recording.version_type` + `recording.relation`（表在，无写入）勉强表达；无 UI |
| 同录音多次发行 | `release_track` → `release` 可表达；但曲库只取"第一条"发行（`JdbcLibraryRepository.java:39-42`） |
| 用户手动修正错误元数据 | **无任何存储位**（`user_library` 与四层表均无 `user_edited`/覆盖列） |
| 字段级来源与冲突 | `field_provenance` 有表无写入 |
| 从曲库移除 | 无 `DELETE` 端点、无软删列 |
| 候选专辑名（未经权威确认） | `release` 无占位标记列，无法安全落库 |

---

## 3. 第三方服务调研及官方来源

> 本节数字均于 2026-12-20 从官方页面核对；标注"官方确认"的条目可直接作为实现依据，"待验证"条目需在接入时实测。

### 3.1 MusicBrainz Web Service（元数据主源）

| 项目 | 结论 | 来源 |
| --- | --- | --- |
| 认证 | 无需 API Key；**必须**提供有意义的 `User-Agent`（含应用名/版本/联系网址或邮箱），匿名 UA（空、`Java`、`Apache-HttpClient` 等）会被限流 | [Rate Limiting](https://musicbrainz.org/doc/MusicBrainz_API/Rate_Limiting) |
| 限流 | 按来源 IP **平均 1 req/s**，超限直接 503 全量拒绝（不是按比例丢包）；全局 300 req/s | 同上 |
| 数据许可 | 核心数据 **CC0**；补充数据与 Live Data Feed 为 **CC BY-NC-SA 3.0**；文档同为 CC BY-NC-SA 3.0 | [Data License](https://musicbrainz.org/doc/About/Data_License) |
| 封面 | **MusicBrainz 数据集不含封面**，封面走 Cover Art Archive | 同上 |
| 行为要求 | 不要定时批量抓取、不要轮询元数据变更、批量操作应随机分散 | [Rate Limiting](https://musicbrainz.org/doc/MusicBrainz_API/Rate_Limiting) |
| 四层映射 | Work / Recording / Release / ReleaseTrack 与现有实体一一对应，MBID 天然可作 `external_ref.MBID` | [MusicBrainz API](https://musicbrainz.org/doc/MusicBrainz_API) |
| 中文覆盖 | 偏弱（第一阶段调研已记录"中文偏弱"，样本实测英文/繁体可查） | `research/musicbridge-phase1/MusicBridge-第一阶段调研报告.md` 4.2 节 |

**判断**：MusicBrainz 是唯一能同时补 Work/Release/ReleaseTrack 与 MBID 关系的免费源，且许可最宽松，**应作为 Phase 2 元数据主源**。1 req/s 意味着必须串行 + 队列化，不能对整库做并发补全。【官方确认】

### 3.2 iTunes Search API（封面/别名补充）

| 项目 | 结论 | 来源 |
| --- | --- | --- |
| 认证 | 无需 Key | [iTunes Search API](https://performance-partners.apple.com/search-api) |
| 限流 | **约 20 次/分钟**（官方原文 "approximately 20 calls per minute (subject to change)"） | 同上 |
| 返回 | `artworkUrl100`/`artworkUrl60`（仅在有封面时返回）、`previewUrl`（30 秒试听）、`trackTimeMillis` | 同上 |
| 法律 | Promo Content（含 album art 与试听）仅可用于**推广该内容本身**，须紧邻 "Download on iTunes/App Store" 徽章；试听**只能流式播放，不得下载、保存、缓存或同步**；(v) 不得用于独立娱乐价值；(vi) 不得用于推广其他商品服务 | 同上（Legal 段） |
| 地区差异 | `country` 参数切换曲库；第一阶段实测 `country=cn` 样本返回 0 | 调研报告 4.2 |

**判断**：iTunes 的**封面可用于促销式展示，但不能作为本地曲库的持久缓存资产**——现有"`cover: 30d` 缓存 + Local-first 本地保存"若直接套 iTunes 封面，属于条款明确禁止的"cached/saved"。这是一个**必须在设计阶段就定性的法律边界**，不能先做再补。【官方确认】+【待验证】具体条款适用边界（是否构成"独立娱乐价值"需自查）

### 3.3 Cover Art Archive（CAA，封面主源）

| 项目 | 结论 | 来源 |
| --- | --- | --- |
| 接口 | `https://coverartarchive.org/release/{mbid}/`、`/release/{mbid}/front`，按 Release MBID 取图 | [CAA API](https://musicbrainz.org/doc/Cover_Art_Archive/API) |
| 限流 | 超限返回 **503**（文档未给硬性数值，与 MusicBrainz 同源治理） | 同上 |
| 版权 | 站点明示"All images are copyrighted by their respective copyright owners" | [coverartarchive.org](https://coverartarchive.org/) |
| 覆盖率 | 只有存在社区上传封面的 Release 才有图 | 【待验证】（需实测样本覆盖率） |

**判断**：CAA 与 MusicBrainz 天然配对（一个 MBID 打通元数据 + 封面），工程上最顺；但图片版权属原权利人，**只能用于本机个人展示，不能二次分发**，需在 UI 与文档中标注来源。【官方确认】接口 /【待验证】覆盖率与 503 触发阈值

### 3.4 LRCLIB（歌词可选源）

| 项目 | 结论 | 来源 |
| --- | --- | --- |
| 认证 | 无需 Key；要求 `User-Agent` 标识应用名/版本/主页，可选注册拿更高额度 | [LRCLIB Docs](https://lrclib.net/docs) |
| 限流 | 未注册通用客户端 ~45 次/分/IP；带 UA 标识 ~90 次/分/IP；注册客户端侧应用 ~180 次/分/IP；**明确说明"不是 API 契约、可随时变化"** | 同上 |
| 错误 | 429 + `Retry-After`，必须遵守并加 0–30% 抖动；503 `ServerOverloaded` | 同上 |
| 行为要求 | 串行请求，批量时每条间隔 200–500 ms | 同上 |
| 数据 | 同时提供 `plainLyrics` 与 `syncedLyrics`（LRC），`/api/search` 最多 20 条无分页 | 同上 |
| 版权 | 数据库免费，**歌词版权归原权利人** | 同上 |

**判断**：歌词技术上可行、成本为零，但**不是 Phase 2 的必要条件**；且歌词内容再分发/长期缓存有版权灰区，需要"仅本机缓存 + 来源标注"的明确约束。【官方确认】限流 /【待验证】中文覆盖率与同步质量

### 3.5 与现有实体的映射缺口

| Provider 字段 | 现有落点 | 缺口 |
| --- | --- | --- |
| MB Work（title、MBID） | `work.title`、`work.mb_work_id` | work 无 composer/lyricist 列 |
| MB Recording（title、artist-credit、length、ISRC、MBID） | `recording.*` | artist-credit 是关联实体，现库是字符串数组 |
| MB Release（title、date、country、status、packaging/medium） | `release.*` | `release_group_id` 有列无来源 |
| MB ReleaseTrack（disc/track/position） | `release_track.*` | 一致 |
| CAA 封面 | **无落点** | 需新增封面表 |
| LRCLIB plain/synced | `lyrics.plain_text` / `lyric_line` | 无端点、无适配器 |

---

## 4. 数据模型需要调整的地方

> 以下均为**建议**，本次未改动任何迁移文件。按"必要性优先"排序，标注是否需要 Flyway 迁移。

| # | 调整 | 必要性 | 迁移 | 理由与影响 |
| --- | --- | --- | --- | --- |
| M1 | `release` 增加 `is_local_placeholder TINYINT(1) NOT NULL DEFAULT 0` | **必须** | 是（V7） | 与 `work` 对齐。确认入库时把候选 `album` 落为"本地占位发行"，才能让专辑名不再丢失，同时不伪造权威发行。【建议新增】 |
| M2 | 新增 `release_cover` 表（`release_id`、`source_provider`、`source_url`、`local_path`（相对路径）、`width/height`、`is_primary`、`license_note`、`retrieved_at`） | **必须**（若要封面） | 是（V7） | 现有四层表**没有任何封面落点**；用独立表而非 `release.cover_url` 列，是为了支持"多来源 + 许可 + 本地缓存路径"。【建议新增】 |
| M3 | `external_ref` 补 `source_record_id`、`source_license`、`retrieved_at` | 建议 | 是（V7） | 现有列只有 `source_provider`，不满足项目"外部数据四项留痕"约定。【建议新增】 |
| M4 | `user_library` 增加 `removed_at`（软删）与 `user_note` | 可选 | 是 | Phase 2 最小闭环可不做；但"从曲库移除"迟早需要，无软删列会让删除变成硬删事件。【建议新增】 |
| M5 | 新增 `user_field_override`（或复用 `field_provenance` 增加 `is_user_override`、`overridden_at`） | 建议（如做冲突仲裁） | 是 | 用户修正元数据目前**无处可存**；直接改四层表会丢失"原 Provider 值"，破坏可追溯性。【建议新增】 |
| M6 | `music_event.event_type` 增加 `METADATA_ENRICHED` / `REMOVED_FROM_LIBRARY` 等 | 可选 | 是（改 CHECK） | 现 CHECK 只允许三种事件，补全动作无法留痕。【建议新增】 |
| M7 | 引入 `artist` 实体与 `recording_artist` 关联 | **不建议 Phase 2** | 是（大改） | 现有 `artist_credits JSON` 足够展示；引入艺人实体意味着全量映射 MB artist-credit、去重合并、迁移历史数据，投入产出比低。先用 JSON + 展示层规范化，Phase 3 再评估。 |
| M8 | `recording_relation` 写入 | 不建议 Phase 2 | 否 | 表已就绪；"同作品不同录音"需要先有稳定的 Work 归并能力（依赖 MB 补全），提前做只会产出错关联。 |

**不改的部分**：四层语义、`release_track` 位置唯一约束、`user_library` 唯一键、确认幂等语义、`external_ref` 的 `(id_type, id_value)` 全局唯一（外部标识本就应全局唯一，问题在"写入时静默跳过"，属行为修正而非模型调整）。

---

## 5. Phase 2 最小可交付闭环

### 5.1 与既有路线图的关系（需要显式说明）

第一阶段调研报告把 Phase 2 定义为"歌词与本地"（LRCLIB 适配器、LRC 解析、本地扫描、标签读取、去重，见 `MusicBridge-第一阶段调研报告.md:1066`）。本次任务把 Phase 2 重新定义为**"识别结果 → 完整、准确、可管理的音乐资料"**，其核心（元数据补全、四层实体真正落地、字段来源、冲突处理）在原路线图中是被 Phase 1 末尾"RecordingDraft/四层映射"隐含掉的欠账。

因此本规划的口径是：**Phase 2 = 资料完整性主线 + 歌词为可选批次（2.6）**。若课程进度紧张，2.1–2.5 构成可独立交付的闭环，歌词整批推迟到 Phase 3 之前，不破坏任何已冻结契约。

### 5.2 最小闭环定义（DoD）

一条新识别的歌曲，在**不引入任何付费服务**的前提下，端到端满足：

1. 确认入库后，曲库条目**带专辑名**（有则显示，无则明确标注"未关联发行"，不伪造）。
2. 曲目详情页能看到：标题、艺人、时长、专辑、发行日期、介质、版本类型、外部标识（MBID/ISRC）、**每个字段的来源**。
3. 有一个"补全资料"动作，调用 MusicBrainz 按 MBID 或 标题+艺人 查询，把 Work/Release/ReleaseTrack 补进四层实体；同一 MBID 已在库时**复用而非新建**。
4. 有封面时展示封面（CAA + 本机缓存），无封面时展示明确的占位（不是随机图）。
5. 无匹配时给出可操作提示（"未找到更权威的资料，可手动填写/保持现状"），**不静默失败、不伪造**。
6. 多候选时让用户选择，选择结果落库并记录来源与选择时间。
7. 第三方不可用（503/超时/无网络）时，**已有数据完整可读**，补全动作降级为"暂不可用"，不阻塞曲库浏览。
8. 全部既有能力（Phase 0–1.10）回归通过，Mock 仍无法写入正式曲库。

### 5.3 明确不做

- 不做系统音频采集（Phase 4）。
- 不接任何付费识曲/歌词服务，不注册账号、不购买额度、不使用真实 AudD Key。
- 不做艺人实体化与作品合并算法（M7/M8）。
- 不做整库批量扫描与标签写入（原路线图 Phase 2 范围，本阶段不展开）。
- 不做翻译/音译（Phase 3）。
- 不做歌单/时间线/Provider 管理 UI（Phase 5）。

---

## 6. 分批实施计划及依赖关系

依赖图：`2.1 → 2.2 → 2.3 → 2.4 → 2.5`，`2.6` 依赖 `2.1` 且可与 `2.4/2.5` 并行。

### 批次 2.1 资料落库修正与详情读模型（后端为主，无第三方）

| 项 | 内容 |
| --- | --- |
| 目标与用户价值 | 确认入库不再丢专辑；曲库与详情能看到完整四层；为后续补全提供稳定读模型 |
| 后端模块 | `catalog/`（确认时写占位 Release + ReleaseTrack）、`library/`（新增详情查询）、`web/library/`（新增 `GET /api/v1/library/recordings/{recordingId}`） |
| 桌面端 | 曲库卡片补专辑字段；新增详情区域（先只读） |
| 数据库迁移 | **需要 V7**：M1（`release.is_local_placeholder`）；M3（`external_ref` 补留痕列） |
| 复用 API | `GET /api/v1/library/recordings`、`POST /recognitions/{id}/confirm` |
| 自主实现 | 占位 Release 的创建与复用（同一 recording 不重复建占位）、详情聚合查询（一次取四层 + 外部标识 + 来源）、跨用户 404 语义延续 |
| 测试与验收 | 见 7.1 |
| 前置与风险 | 若候选 `album` 为空则不建占位发行（避免造出空标题 Release）；旧库 Mock《晴天》记录需保持可读，禁止清理 |

### 批次 2.2 MusicBrainz 元数据适配器（真实调用，免费无 Key）

| 项 | 内容 |
| --- | --- |
| 目标与用户价值 | 用权威数据替换"本地占位"：补 Work 标题/MBID、Release/ReleaseTrack、发行日期与地区；MBID 让同曲不再重复入库 |
| 后端模块 | 新增 `provider/musicbrainz/`（`MusicBrainzMetadataProvider`、`MusicBrainzApiClient`、映射器）、`musicbridge.providers.entries.musicbrainz` 配置生效 |
| 桌面端 | 详情页"补全资料"按钮 + 结果反馈 |
| 数据库迁移 | 无（复用 V1 四层表 + V7 的 M3） |
| 复用 API | `ProviderManager.lookupMetadata`（已实现，无需改选路/预算/熔断）、`CacheCategory.METADATA`、`provider_call_log` |
| 自主实现 | 字段映射（MB JSON → 四层 DTO）、MBID 关联复用、空值不覆盖已有值、艺术家属性的字符串化策略、User-Agent 与 1 req/s 串行约束 |
| 测试与验收 | 见 7.2 |
| 前置与风险 | 依赖 2.1；**不注册、不付费**；MB 中文覆盖弱，需接受"部分曲目补全不到"；1 req/s 意味着补全必须是单条触发而非批量；`provider_call_log` 应记 `estimated_cost=NULL`（免费但不虚构 0 与未知的区分） |

### 批次 2.3 封面：CAA 取图 + 本机缓存

| 项 | 内容 |
| --- | --- |
| 目标与用户价值 | 曲库与详情"看起来像音乐软件"；封面是演示最直观的增量 |
| 后端模块 | 新增 `provider/cover/`（`CoverArtProvider` 抽象 + `CoverArtArchiveProvider`）、`catalog/` 封面写入、`web/library/` 封面读取端点（返回本机缓存文件，不 302 到第三方） |
| 桌面端 | 卡片缩略图 + 详情大图 + 无封面占位 |
| 数据库迁移 | **需要 V7**：M2（`release_cover`） |
| 复用 API | `ProviderManager` 的限流/熔断/缓存骨架（新增 `COVER` 能力入口）、`CacheCategory.COVER`（TTL 已配置 30d 但无使用） |
| 自主实现 | 取图失败降级、尺寸归一（只存一份原图 + 一份缩略图）、本机存储目录布局（`userData/covers/<releaseId>/`）、来源与许可写入 `release_cover.license_note` |
| 测试与验收 | 见 7.3 |
| 前置与风险 | **法律边界**：CAA 图片版权归原权利人，只允许本机个人展示；**禁止用 iTunes 封面做本地缓存**（条款明确"不得 cached/saved"）。CAA 503 需按 `Retry-After` 退避 |

### 批次 2.4 字段来源与冲突仲裁

| 项 | 内容 |
| --- | --- |
| 目标与用户价值 | 让"准确"可验证：每个字段来自哪里、谁覆盖了谁；这是"SOA 增量"最集中的地方 |
| 后端模块 | `data/ExternalRefService` 扩展、新增 `provenance/`（`FieldProvenanceService`）、`library/` 冲突判定、可选 `user_field_override` |
| 桌面端 | 详情页字段旁显示来源徽标；冲突时显示"两个来源不一致"并提供选择 |
| 数据库迁移 | 是（若采纳 M5） |
| 复用 API | `field_provenance` 表（已建）、`ProviderException` 错误分类 |
| 自主实现 | 冲突判定规则（**用户显式选择 > MB 权威 > 识别候选 > 已有值**）、不覆盖用户确认值、`value_hash` 比对、写入幂等 |
| 测试与验收 | 见 7.4 |
| 前置与风险 | 依赖 2.2（要有第二个真实来源才谈得上冲突）。**这是最容易被过度设计的批次**，必须限定为"两源冲突 + 用户选择"三态，不做通用仲裁引擎 |

### 批次 2.5 桌面端"从发现到收藏"闭环收口

| 项 | 内容 |
| --- | --- |
| 目标与用户价值 | 把上面所有能力串成一条用户能走通的路径，解决"确认后断掉"的核心体验问题 |
| 后端模块 | 无新增（仅暴露已有能力）；可能补一个"补全任务状态"轻量端点 |
| 桌面端 | 详情页（路由或面板切换）、确认后自动跳转详情、补全按钮与进度、多候选选择、无匹配提示、错误分类文案、封面占位 |
| 数据库迁移 | 无 |
| 复用 API | 2.1–2.4 全部端点；IPC 白名单按最小面新增 |
| 自主实现 | 前端状态机（加载/空/无匹配/多候选/冲突/离线）、断线时"只读旧数据 + 禁用补全"的门禁延续、不伪造演示数据 |
| 测试与验收 | 见 7.5 |
| 前置与风险 | 依赖 2.1–2.4；Electron 端 `npm run typecheck` 必须通过；演示环境（18085/`musicbridge_phase15`）与旧库隔离不可破 |

### 批次 2.6（可选）歌词：LRCLIB + 本地 LRC

| 项 | 内容 |
| --- | --- |
| 目标与用户价值 | 识别的歌能看歌词，中文同步歌词是加分项 |
| 后端模块 | 新增 `provider/lrclib/`（`LrclibLyricsProvider` + LRC 解析器）、`web/library/` 歌词端点、`lyrics/LyricsConsistencyService` 接入生产 |
| 桌面端 | 详情页歌词区（同步滚动/纯文本两态）、来源标注 |
| 数据库迁移 | 可能（本地 LRC 需要落点，建议不存绝对路径） |
| 复用 API | `ProviderManager.fetchLyrics`、`CacheCategory.LYRICS_PLAIN/SYNCED`、`lyrics`/`lyric_line` 表 |
| 自主实现 | LRC 解析与行号/时间戳校验（`lyric_line` CHECK 已要求有序非负）、多版本选择策略（用户本地 > 在线）、来源与版权提示 |
| 测试与验收 | 见 7.6 |
| 前置与风险 | 依赖 2.1；LRCLIB 限流为"非契约近似值"，必须按 `Retry-After` 实现；**歌词版权归原权利人**，只能本机缓存 + 来源展示；中文覆盖率与同步质量【待验证】 |

---

## 7. 每批验收标准

> 原则延续 Phase 0–1.10：**没有可复现证据不算通过**；不得以"代码看起来对"作为验收依据；不得删除或弱化既有断言。

### 7.1 批次 2.1

- 确认一条带 `album` 的候选后，`release`（`is_local_placeholder=1`）+ `release_track` 各 1 行；`GET /library/recordings` 返回的 `release.title` 等于候选专辑名（SQL 与接口双证据）。
- 同一候选重复确认 3 次：`release`/`release_track` **不重复增长**，`recordingId` 与 `confirmedAt` 保持一致（延续既有幂等语义）。
- 候选无专辑时**不创建**空标题 Release，接口返回 `release: null`，前端显示"未关联发行"。
- 新增详情端点：跨用户访问返回 404（真实请求证据），未认证返回 401。
- 旧库《晴天》记录（`recordingId=44c57fd8-...`）可正常读取，且未被修改。
- `mvnw -B clean test`（`MB_RUN_MYSQL_IT=true`）全绿，总数 ≥ 254 且无跳过。

### 7.2 批次 2.2

- 对一条真实曲目执行补全：`work.mb_work_id`、`release.mb_release_id`、`release_track` 位次落库，且 `external_ref` 写入 MBID（SQL 证据 + 接口响应证据）。
- 同一 MBID 再次补全或再次识别同一首歌：**复用既有 Recording，不新增行**（`SELECT COUNT(*)` 前后对比）。
- 补全返回空/无匹配：接口返回明确的 `NO_MATCH` 语义，**不清空**已有字段（前后快照对比）。
- 连续补全触发 429/503：按 `Retry-After` 退避，`provider_call_log` 记录 `outcome` 与失败原因，任务不崩溃。
- `User-Agent` 含应用标识与联系方式（抓包或日志证据），请求间隔 ≥ 1s（日志时间戳证据）。
- 关闭 MusicBrainz（`enabled=false`）后：补全端点返回"能力不可用"，曲库读取不受影响。

### 7.3 批次 2.3

- 有 CAA 封面的 Release：`release_cover` 写入 1 行，本机缓存文件存在，接口返回本机 URL（**不是**重定向到 coverartarchive.org）。
- 无封面的 Release：`release_cover` 为空，前端显示占位，**不发起随机图**。
- 图片版权与来源写入 `license_note`，UI 显示来源；确认不存在任何 iTunes 封面缓存路径（grep + 运行证据）。
- CAA 返回 503 时降级为"封面暂不可用"，不影响详情其余字段。

### 7.4 批次 2.4

- 两个来源给出不同标题/发行日期时，`field_provenance` 各 1 行，详情返回冲突标记，UI 提供选择。
- 用户选择后：选中值生效，`is_user_override`（或等价标记）置位，**再次补全不得覆盖用户选择**（重复调用后值不变）。
- 相同值重复写入：`field_provenance` 不产生重复行（唯一键幂等）。
- 单来源场景不产生"伪冲突"。

### 7.5 批次 2.5

- 完整演示脚本可复现：选文件 → 授权 → 上传 → 识曲 → 确认 → **自动进入详情** → 补全 → 看到专辑/封面/来源 → 刷新曲库看到条目。
- 断网/后端未启动：曲库与详情读取旧数据并显式标注"断开前的数据"，补全按钮禁用，不伪造成功。
- 无匹配、多候选、冲突三种情况各有独立可演示 UI 状态。
- Mock 任务：候选仍有 `MOCK 示例` 徽标，确认按钮仍禁用，服务端仍 403（回归）。
- `npm run typecheck`、`npm run build` 通过；`npm test` 全绿；不新增未经校验的 IPC 通道。

### 7.6 批次 2.6（若实施）

- 中文曲目返回 `syncedLyrics` 与 `plainLyrics`，`lyric_line` 行号连续、`start_ms<=end_ms`（DB CHECK 与接口双重）。
- 无歌词时返回明确空态，不写空 `lyrics` 行（`plain_text` 与 `lyric_line` 不能同时为空）。
- 本地 LRC 导入优先于在线歌词，且不被自动刷新覆盖。
- 429 场景按 `Retry-After` 退避，不连续重试。

---

## 8. 技术风险与暂缓事项

| 风险 | 影响 | 应对 |
| --- | --- | --- |
| MusicBrainz 1 req/s + 503 全量拒绝 | 补全体验慢，批量补全不可行 | 串行 + 队列 + 前端"单条补全"；缓存 `metadata: 7d` 已就绪；禁止后台定时批量抓取（官方明确禁止）【官方确认】 |
| MusicBrainz 中文覆盖弱 | 演示中出现"补全不到"很尴尬 | 演示曲目提前验证；UI 允许"手动保持现状"；不伪造结果 |
| iTunes 封面法律限制 | 若把 iTunes 封面缓存进本地库，属条款禁止行为 | **只用 CAA**；iTunes 仅作元数据别名参考，不做封面落库【官方确认】 |
| CAA 图片版权 | 图片版权归原权利人 | 仅本机展示 + 来源标注 + 不做二次分发；文档写明 |
| CAA 覆盖率不确定 | 部分条目永远没封面 | 明确占位设计；【待验证】实测样本覆盖率 |
| 冲突仲裁过度设计 | 吞掉大量工期，演示价值低 | 限定"两源冲突 + 用户选择"三态；不做通用合并引擎 |
| 旧数据兼容 | 旧库 Mock《晴天》记录结构不完整（无 Release） | 详情端点必须容忍 `release/release_track` 为 `null`，不为此补造数据；**禁止清理旧库** |
| 迁移风险 | V7 给 `release` 加列、给 `external_ref` 加列 | 均为加列/加表，向后兼容；`external_ref` 新增列允许 NULL；迁移后必须跑 `MySqlMigrationTest` |
| 测试基线 | 254 项既有测试必须保持全绿 | 每批结束跑完整套件（含 MySQL 集成）；新增测试不得削弱既有断言 |
| Demo 环境被污染 | 演示库与旧库混用会破坏证据链 | 继续使用 `musicbridge_phase15`（18085）独立库；补全测试先在该库执行 |
| `external_ref` 静默跳过 | 同一 ISRC 挂到第二个 Recording 时无提示 | 2.1 起把"冲突跳过"改为**记录告警 + 响应中标记未关联**，不静默 |

**暂缓事项**：艺人实体化（M7）、`recording_relation` 写入（M8）、整库扫描与标签读写、翻译/音译、歌单与时间线、Provider 管理 UI、系统音频采集。

---

## 9. 第三方能力复用与自主增量对照表

| 能力 | 第三方复用（不自己造） | 自主实现（真正的 SOA 增量） | 状态 |
| --- | --- | --- | --- |
| 音频识别 | AudD / ACRCloud / AcoustID 的匹配能力 | Provider 抽象、选路、预算、熔断、错误码归一、Mock 隔离、调用记账 | 【已实现】（识别侧） |
| 四层元数据 | MusicBrainz 的 Work/Recording/Release/ReleaseTrack 与 MBID | **四层实体落库与冲突策略**：MB 只给数据，不给"如何与本地库合并" | 【已设计未实现】 |
| 封面 | CAA 的图片资源 | 本机缓存、来源与许可留痕、无图占位、失效降级 | 【已设计未实现】 |
| 歌词 | LRCLIB 的 plain/synced 文本 | LRC 解析校验、多版本选择、本地优先策略、行级时间轴一致性 | 【已设计未实现】 |
| 字段可信度 | 无（没有任何第三方提供字段级溯源） | **`field_provenance` + 冲突仲裁 + 用户覆盖**：这是全项目最独特的自主设计 | 【已设计未实现】 |
| 用户确认与幂等 | 无 | 确认幂等、跨用户隔离、事件留痕、Mock 不可入库 | 【已实现】 |
| 可观测性 | 无 | `provider_call_log` 每次真实调用一行、traceId 贯穿 | 【已实现】 |

**真实增量判断**：如果 Phase 2 只做"调 MB 接口把标题贴过来"，增量接近于零，等同 API 拼接；**增量集中在"多来源合并成一份用户可信的资料"**——即字段级来源、冲突仲裁、用户覆盖、无匹配降级。这也是课程答辩中最能体现架构成色的部分，应作为 2.4 的重点，而不是可选项。

---

## 10. 对整个课程项目演示效果的影响

| 维度 | 现状（Phase 1.10） | Phase 2 完成后 | 变化 |
| --- | --- | --- | --- |
| 演示开场印象 | 一屏技术面板（后端状态、PID、traceId、原始 ID） | 曲库有封面、有专辑、有艺人，像音乐应用 | **显著提升** |
| 核心故事线 | "能识别，但入库后是一条占位记录" | "识别 → 补全 → 可信资料 → 收藏"完整闭环 | **从演示识曲升级为演示产品** |
| 架构说服力 | ProviderManager 只能靠讲 | 可现场演示：同一首歌两个来源、字段来源标注、冲突选择、第三方挂掉仍可读 | **最强加分点** |
| 失败路径展示 | Mock 徽标、断开提示 | 增加无匹配、多候选、冲突、封面缺失四类真实失败态 | 更能体现工程严谨性 |
| 技术风险 | 低（全部本机、无外部依赖） | 中（引入 MB/CAA 真实网络依赖） | 需准备离线兜底演示脚本 |
| 工作量 | — | 2.1–2.5 为必做，2.6 可选 | 建议先保 2.1–2.3 可演示，再做 2.4/2.5 深化 |

**建议的演示脚本**（Phase 2 完成后）：选一段本地音频 → 识曲 → 确认 → 自动进详情（此时只有占位资料）→ 点"补全资料" → 专辑、发行日期、封面、来源徽标出现 → 再补全一首同 MBID 的歌证明**不重复入库** → 手动改一个字段并展示"来源=用户" → 断开外网，证明曲库仍完整可读。

---

## 附：按优先级排序的任务清单

| 优先级 | 任务 | 所属批次 |
| --- | --- | --- |
| P0 | 确认入库保留候选专辑，落"本地占位 Release + ReleaseTrack"（V7：M1） | 2.1 |
| P0 | 新增曲目详情端点（四层 + 外部标识 + 来源，跨用户 404，缺失层为 null） | 2.1 |
| P0 | `external_ref` 补齐留痕列并停止静默跳过（V7：M3） | 2.1 |
| P0 | 曲库卡片与详情展示专辑/艺人/发行信息，无值显式标注 | 2.1 / 2.5 |
| P1 | MusicBrainz 元数据适配器（真实调用、1 req/s 串行、UA 标识、MBID 复用） | 2.2 |
| P1 | 补全动作与结果反馈（成功/无匹配/不可用三态） | 2.2 / 2.5 |
| P1 | `release_cover` 表 + CAA 取图 + 本机缓存 + 来源许可留痕（V7：M2） | 2.3 |
| P1 | 确认后自动进入详情，打通"发现→收藏"体验 | 2.5 |
| P2 | `field_provenance` 生产写入 + 字段来源展示 | 2.4 |
| P2 | 两源冲突检测 + 用户选择 + 用户覆盖不被自动刷新覆盖 | 2.4 |
| P2 | 多候选选择交互（元数据候选） | 2.4 / 2.5 |
| P3 | LRCLIB 适配器 + LRC 解析 + 歌词端点 + 详情页歌词区 | 2.6 |
| P3 | 本地 LRC 导入与"本地优先"策略 | 2.6 |
| 暂缓 | 艺人实体化、录音关系写入、整库扫描、标签写入、翻译音译、歌单、系统音频采集 | — |

> 所有第三方来源均为官方文档或官方网站，抓取日期 2026-12-20；未注册任何账号、未购买任何额度、未发起任何真实 AudD 请求。本次任务全程只读，未修改业务代码、迁移文件或 API 契约。
