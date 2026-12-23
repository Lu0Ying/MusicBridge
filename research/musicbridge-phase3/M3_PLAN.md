# MusicBridge M3 本地曲库：现状盘点与最小实施方案

> 实际基线：`ea6e6e7`（`master`，`git pull --ff-only` 已是最新；任务给出的 `b1bb3fa` 在当前仓库不存在）。
> 本文仅为只读分析成果，未修改任何 Java / TypeScript / SQL / YAML 代码、配置或数据库，未提交、未推送。
> 依据：[`AGENTS.md`](../../AGENTS.md)、[`PROJECT_PROGRESS.md`](../../PROJECT_PROGRESS.md)、[`research/musicbridge-mvp/MVP_IMPLEMENTATION_PLAN.md`](../musicbridge-mvp/MVP_IMPLEMENTATION_PLAN.md)。

---

## A. 当前实现盘点

### A.1 已有数据模型与职责

核心四层模型定义在 `musicbridge-backend/src/main/resources/db/migration/V1__core_schema.sql`：

| 模型 / 表 | 职责 | 关键约束与证据 |
| --- | --- | --- |
| `work` | 作品层（同一作品可有多个录音版本） | 主键 `id`；`mb_work_id` 唯一；`is_local_placeholder` 区分本地占位与外部来源。见 `catalog/CatalogWorkRecord.java` |
| `recording` | 录音版本层，是曲库 / 收藏 / 歌单引用的核心实体 | 主键 `id`；外键 `work_id → work.id`；`artist_credits JSON`、`version_type`。**M3 所有“歌曲”都应引用 `recording.id`，不得新建 Track/Song/Music 表** |
| `` `release` `` | 发行层（专辑） | 主键 `id`；`is_local_placeholder` 由 V7 增加，区分候选推导的本地占位发行与正式发行 |
| `release_track` | Recording 在 Release 中的位置 | `UNIQUE(release_id, disc_number, track_number)`；`release_id` 级联删除，`recording_id` 外键 |
| `external_ref` | 外部标识（ISRC/MBID/ITUNES_ID 等）统一表 | `UNIQUE(id_type, id_value)`；V7 补齐 `source_record_id/source_license/retrieved_at` |
| **`user_library`** | **本地曲库条目 + 收藏标记** | `UNIQUE(user_id, recording_id)` 天然防止重复入库；`favorite TINYINT(1) NOT NULL DEFAULT 0`；`source` 记录来源；外键 `recording_id → recording.id` |
| **`playlist`** | 简单歌单主表 | `id, user_id, title, created_at, updated_at`；仅 `idx_playlist_user(user_id)`，无标题唯一约束；V1 注释明确“Playlist 完整字段列入后续任务，第一版只保证 sort_key” |
| **`playlist_item`** | 歌单与歌曲关联 | `id, playlist_id, recording_id, sort_key NOT NULL, added_at`；`playlist_id` 外键 **`ON DELETE CASCADE`**；`recording_id` 外键；**当前没有 `UNIQUE(playlist_id, recording_id)`** |
| `music_event` | 行为事件日志 | `event_type` CHECK 仅允许 `RECOGNIZED / CONFIRMED / ADDED_TO_LIBRARY`；`dedupe_key` 唯一用于幂等 |
| `local_media` | 本地文件记录（预留，当前无 Java 写入方） | `UNIQUE(user_id, file_path)`；引用 `recording_id` |
| `lyrics` / `lyric_line` / `music_resource` / `recording_relation` | 后续阶段模型，M3 不使用 | — |

识曲任务相关表定义在 `V5__recognition_task.sql`：

| 表 | 职责 | M3 需要注意的事实 |
| --- | --- | --- |
| `recognition_task` | 异步识曲任务（六状态：`PENDING/RUNNING/SUCCEEDED/NO_MATCH/FAILED/CANCELLED`） | 有 `expires_at`；`RecognitionProperties.resultRetention` 默认 **24h**，`RecognitionCleanupJob` + `JdbcRecognitionRepository.deleteExpired` 会**物理删除过期任务**，候选随外键级联删除 |
| `recognition_candidate` | 单任务候选快照（标题/艺人/专辑/时长/置信度/外部标识） | `recording_id` 在确认后回填；随任务删除而消失 |

迁移机制：Flyway，脚本目录 `musicbridge-backend/src/main/resources/db/migration/`，当前为 `V1`–`V7`（V2 provider_call_log、V3 security_session、V4 clip、V5 recognition_task、V6 provider_call_log_task_outcome、V7 release 占位标记与 external_ref 留痕）。配置见 `application.yml`（`spring.flyway.locations=classpath:db/migration`）。

### A.2 已有数据库关联与写入链路

- **确认入库链路**：`musicbridge-backend/src/main/java/com/musicbridge/recognition/RecognitionConfirmService.java`
  - 校验任务属于当前用户、未过期、`SUCCEEDED`；
  - `mock-*` Provider 任务在**任何写库动作之前**返回 403 `MOCK_RESULT_NOT_CONFIRMABLE`；
  - 锁定候选；按 MBID/ISRC 复用既有 `recording`，否则新建占位 `work` + `recording` + 本地占位 `release`/`release_track`；
  - 回填 `recognition_candidate.recording_id`，写 `external_ref`；
  - 当 `addToLibrary=true` 时调用 `CatalogRepository.addToUserLibrary`；
  - 写 `CONFIRMED` / `ADDED_TO_LIBRARY` 事件（`MusicEventWriter`）。
- **入库幂等**：`musicbridge-backend/src/main/java/com/musicbridge/catalog/JdbcCatalogRepository.java`
  - `addToUserLibrary` 使用 `INSERT ... ON DUPLICATE KEY UPDATE id = id`，依赖 `UNIQUE(user_id, recording_id)`，写入 `favorite = 0`；重复确认不会产生第二行，也不会重置已有 `favorite`。
- **曲库只读链路**：`com.musicbridge.library` 包
  - `LibraryRepository` / `JdbcLibraryRepository`：`findPage`、`findDetail`、`count`、`findExternalIds`，均按认证 `userId` 过滤；`user_library → recording → work`，`LEFT JOIN release_track/release`，无发行时返回 `null` 不伪造。
  - `LibraryService` / `web/library/LibraryController`：分页上限 100、按 `added_at DESC, id DESC` 排序；详情跨用户/不存在统一 404。
- **识曲资料融合链路**：`CandidateEnrichService` 明确注释“不写任何数据库表”，`MetadataFusionService` 结果仅作为候选补全响应返回。**确认入库使用 `recognition_candidate` 的候选快照（title/artists/album），并未消费融合后的元数据**；这是 M2 既有边界，M3 不应改动。
- **当前数据流逐段结论**：

| 环节 | 状态 | 证据 |
| --- | --- | --- |
| 识别结果 | 已完成 | `POST /api/v1/recognitions`、`GET /api/v1/recognitions/{id}`、`RecognitionWorker` |
| 候选资料融合 | 已完成（展示用，不落库） | `CandidateEnrichService.enrich`、`POST .../candidates/{candidateId}/enrich` |
| 用户确认 | 已完成（服务端 + 工作台 UI） | `RecognitionConfirmService.confirm`；`RecognitionSection` → `handleConfirmCandidate`（固定 `addToLibrary=true`） |
| 正式歌曲数据 | 已完成 | 确认时写 `work` / `recording` / 占位 `release` / `release_track` / `external_ref` |
| 本地曲库管理 | **部分完成** | 仅有只读列表/详情；收藏写入、历史、歌单均未实现 |
| 悬浮面板 | 已验收（M1/M2） | `src/panel/PanelApp.tsx` 只做采集/结果/试听，**不提供确认、收藏、历史或歌单入口** |

### A.3 已有相关 API

全部走 Bearer 认证（`AuthFilter`），业务层 userId 只取 `AuthContext`：

| 接口 | 状态 | 说明 |
| --- | --- | --- |
| `POST /api/v1/recognitions` | 已有 | 提交异步识曲任务 |
| `GET /api/v1/recognitions/{recognitionId}` | 已有 | 查询单任务状态与候选（**无历史列表**） |
| `POST /api/v1/recognitions/{recognitionId}/confirm` | 已有 | 确认候选，可 `addToLibrary`，幂等 |
| `POST /api/v1/recognitions/{recognitionId}/candidates/{candidateId}/enrich` | 已有（M2） | 候选补全（不落库） |
| `GET .../candidates/{candidateId}/preview`、`/cover`、preview stream | 已有（M2） | 试听与封面，M3 不改 |
| `GET /api/v1/library/recordings?page=&size=` | 已有（只读冻结契约） | 当前用户曲库分页 |
| `GET /api/v1/library/recordings/{recordingId}` | 已有（只读冻结契约） | 当前用户单条详情 |

**不存在**：收藏写入/收藏列表、识别历史列表、歌单 CRUD、歌单歌曲增删查接口；在 `musicbridge-backend/src/main/java` 中搜索 `playlist|favorite|history|user_library`，仅有 `user_library` 的入库与读取，以及 `LibraryController` 的只读端点。

### A.4 已有桌面端页面与组件

- **工作台（主窗口）**：`musicbridge-desktop/index.html` → `src/App.tsx`，单页纵向分区，无路由：
  - `SessionSection`（登录）、`ClipSection`（片段）、`RecognitionSection`（识曲/确认）、`LibrarySection`（曲库只读）、`BackendProcessSection`、`CaptureSection`。
- **悬浮面板**：`panel.html` → `src/panel/PanelApp.tsx`，仅采集状态 + 识别结果卡 + 试听/商店页；不参与曲库管理。
- **主进程 API Client**：`musicbridge-desktop/electron/recognitions.ts` 的 `RecognitionClient`
  - 统一附加令牌、超时、错误归一化（`describeHttpError`）、401 失效会话；
  - 已有方法：`submit`、`get`、`confirm`、`listLibrary`、`getLibraryRecording`；
  - 类型与解析：`parseLibraryItem` 等。
- **IPC 白名单**：`electron/preload.ts` 暴露 `listLibrary`、`getLibraryRecording`、`confirmCandidate`；`electron/main.ts` 注册 `library:list`、`library:get`、`recognition:confirm` 等 handler；`src/types.ts` 定义 `LibraryItem` / `LibraryPage` / `RecognitionTask` 等并声明 `window.musicbridge`。
- **曲库 UI**：`src/components/LibrarySection.tsx` 已实现列表、分页、详情弹层；已展示 `favorite` 标签（`收藏` / `已收藏/未收藏`）、`source`、`localPlaceholder` 标记。**只读，无操作按钮**。
- **确认 UI**：`RecognitionSection` 已按 `providerId` 禁用 Mock 确认，提示“Mock 结果禁止入库”；确认成功后自动刷新曲库第 0 页。
- **安全边界**：`contextIsolation: true`、`sandbox: true`、`nodeIntegration: false`（`electron/panel.ts`、`main.ts`）；令牌只留在主进程，渲染层只拿投影结果。M3 新增 IPC 必须沿用此模式。

### A.5 可直接复用的部分

1. **实体**：`recording`、`work`、`release`、`release_track`、`external_ref` 与 `user_library`（含 `favorite` 列）、`playlist`、`playlist_item` 全部已存在。
2. **约束**：`user_library` 的 `UNIQUE(user_id, recording_id)` 已保证同一歌曲不重复入库；`playlist_item.playlist_id ON DELETE CASCADE` 已保证删歌单只删关联。
3. **后端模式**：`LibraryController` 的认证/分页/404 语义、`LibraryRecordingItem` 四层视图、`JdbcLibraryRepository` 的查询与外部标识读取、`JdbcCatalogRepository.addToUserLibrary` 的幂等写法、`ApiExceptionHandler` 的统一错误体、`AuthContext` 用户隔离。
4. **桌面端模式**：`RecognitionClient.send` + 错误分类 + `LibrarySection` 列表/详情与样式、`App.tsx` 单页分区、`preload.ts`/`main.ts` 参数校验 IPC 模式、`types.ts` 展示类型。
5. **既有防护**：确认链路的 Mock 入库拦截（服务端 403 + 桌面端禁用按钮）必须保留并复用到历史写入/展示。

### A.6 当前缺失

| 能力 | 缺失内容 |
| --- | --- |
| 收藏 | 无 `PUT/DELETE .../favorite`、无收藏列表查询；`user_library.favorite` 无任何写入方；桌面端无收藏按钮 |
| 识别历史 | 无持久历史表/写入、无历史列表 API；`recognition_task` 仅保留 24h 且会被清理，无法承担历史；`music_event` 只在 `SUCCEEDED` 时写 `RECOGNIZED`，无 `NO_MATCH`/`FAILED` 记录，也无列表查询 |
| 歌单 | 无任何 Java 读写代码与 API/UI；`playlist_item` 缺防重复唯一约束；`sort_key` 生成规则未实现 |
| 桌面端 | `RecognitionClient`/IPC/preload/`types.ts` 无收藏、历史、歌单方法；无对应分区组件 |
| 测试 | 现有测试仅覆盖只读曲库与确认入库；收藏/历史/歌单的接口、持久化、幂等、跨用户隔离测试均缺 |

---

## B. 最小数据模型方案

### B.1 收藏：复用 `user_library.favorite`，不新增表

- 收藏对象就是 `user_library` 中已确认入库的歌曲（主键语义为 `(user_id, recording_id)`）。
- 写入只需 `UPDATE user_library SET favorite = ? WHERE user_id = ? AND recording_id = ?`。
- 取消收藏只把 `favorite` 置 0，**不删除曲库条目**，不丢 `added_at/source`。
- 唯一约束已存在，同一歌曲不可能出现重复收藏行；重复 PUT/DELETE 幂等。
- 现有 `addToUserLibrary` 的 `ON DUPLICATE KEY UPDATE id = id` 不会覆盖已有收藏状态，可直接复用。
- 边界决策：收藏前该歌曲必须已在当前用户曲库中（确认时 `addToLibrary=true`）。若未入库返回 404，不隐式新增曲库条目，避免“收藏接口变成第二个入库入口”与 `source` 语义混乱。若产品后续希望“未入库也能收藏”，应改为显式 upsert 并定义 `source`，不在 M3 默认范围内。

### B.2 识别历史：新增 `recognition_history`（V8）

**为什么不能复用现有表：**

- `recognition_task` / `recognition_candidate` 是短生命周期任务表：`result_retention=24h`，`RecognitionCleanupJob` 到期物理删除；且没有按用户分页查询历史的方法。
- `music_event` 是行为事件日志：CHECK 仅允许三种事件；`RECOGNIZED` 的 `recording_id` 为 `NULL`、`payload` 只存 `topCandidate` 的部分字段；`NO_MATCH` / `FAILED` 不写事件；不适合作为可查询的历史列表。
- 历史需要保留“歌曲基本信息 + 状态 + 与正式 Recording 的关联”，必须独立于 24h 清理与候选删除而持久化。

**最小表结构（`V8__recognition_history.sql`）：**

```sql
CREATE TABLE recognition_history (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    user_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    recognition_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status VARCHAR(16) NOT NULL,
    recording_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    title VARCHAR(512) NULL,
    artists JSON NOT NULL DEFAULT (JSON_ARRAY()),
    album VARCHAR(512) NULL,
    provider_id VARCHAR(32) NULL,
    error_code VARCHAR(32) NULL,
    recognized_at DATETIME(3) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uq_recognition_history_task (recognition_id),
    KEY idx_recognition_history_user_time (user_id, recognized_at DESC),
    KEY idx_recognition_history_recording (recording_id),
    CONSTRAINT fk_recognition_history_recording FOREIGN KEY (recording_id)
        REFERENCES recording (id) ON DELETE SET NULL,
    CONSTRAINT recognition_history_status_chk
        CHECK (status IN ('SUCCEEDED', 'NO_MATCH', 'FAILED'))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci;
```

- **关联**：`recording_id` 可空，确认候选后回填为正式 `recording.id`；`ON DELETE SET NULL` 保证歌曲数据变化不破坏历史。**不对 `recognition_task` 建外键**（任务 24h 后会被删除）。
- **快照字段**：`title/artists/album` 在任务终态时从首候选（`seq=0`）复制，保证任务与候选清理后历史仍可读；不伪造未提供字段（`NULL` / 空数组）。
- **幂等**：`UNIQUE(recognition_id)` + 写入使用 `ON DUPLICATE KEY UPDATE`（或先查后写），重复终态处理不产生多行。
- **状态范围**：只记录 `SUCCEEDED / NO_MATCH / FAILED`（真实完成并进入终态的任务）；`PENDING/RUNNING` 不落历史；`CANCELLED` 不视为完成记录。`NO_MATCH`/`FAILED` 的歌曲字段为空且 `recording_id` 为空。
- **Mock 隔离**：写入端对 `providerId` 以 `mock-` 开头的任务跳过（复用与 `RecognitionConfirmService.isMockProvider` 相同判定）；发现历史列表里不存在 Mock 任务。
- **写入时机**：`RecognitionWorker` 在 `markTerminal` 成功返回后、针对非 Mock 结果写入（失败只告警，不影响任务终态，与 `MusicEventWriter` 现有降级策略一致）；`RecognitionConfirmService` 在确认完成时把该 `recognition_id` 的历史行 `recording_id` 回填（无行时无操作）。不修改任何既有响应结构与状态码。
- **不做历史回填**：旧任务可能已被清理或来源不明，迁移只建表，不补造历史。

### B.3 歌单：复用 `playlist` / `playlist_item`，仅补唯一约束（V9）

现有表已满足最小字段需求（`playlist` 仅需 `title`），**不新增歌单表、不改列**。仅补：

```sql
ALTER TABLE playlist_item
    ADD UNIQUE KEY uq_playlist_item_recording (playlist_id, recording_id);
```

- 现状该表无任何写入方（全新功能），预期为空；迁移前先确认不存在重复行（`GROUP BY playlist_id, recording_id HAVING COUNT(*) > 1`）。
- 该唯一约束从数据库层阻止重复添加同一歌曲到同一歌单；`playlist_id` 已有外键级联删除。
- 歌单归属校验由 SQL 条件 `playlist.user_id = 当前用户` 保证；`playlist_item` 不存 `user_id`（沿用现有模型）。
- `sort_key`：由服务端生成，采用可按字典序递增的值（例如 `%015d` 毫秒时间戳 + 短随机后缀，或事务内读取同歌单最大 `sort_key` 递增）；列表按 `sort_key ASC, added_at ASC` 排序。
- 添加歌单歌曲时校验目标 `recording_id` 属于当前用户 `user_library`；歌单里只允许曲库歌曲。
- 删除歌单只删 `playlist` 行，`playlist_item` 随外键级联删除，`recording` 与 `user_library` 保留。
- 重命名/增删歌曲时同步更新 `playlist.updated_at`（同一事务），以便列表排序与展示。

---

## C. API 方案

通用约定（沿用现有实现）：

- 全部需要 Bearer 认证；`userId` 只取 `AuthContext`，不接受请求体中的 `userId`；跨用户/不存在统一 404 `NOT_FOUND`，不泄露资源存在性。
- 请求体非法 JSON / 字段非法返回 400 `VALIDATION_FAILED`；未登录 401 `UNAUTHENTICATED`；成功返回 JSON（除非注明 204）。
- 新增端点不修改三个已冻结契约（`/clips`、`/recognitions`、`/api/v1/library/recordings*`）。

### C.1 收藏（复用既有 `user_library`）

#### 1) 收藏歌曲
`PUT /api/v1/library/recordings/{recordingId}/favorite`

- 请求：无请求体；`recordingId` 为 UUID。
- 响应 `200`：
  ```json
  { "recordingId": "uuid", "favorite": true }
  ```
- 行为：仅更新当前用户 `user_library` 已有行的 `favorite=1`；重复调用幂等返回 200。
- 异常：400 非法 UUID；401；404 该歌曲不在当前用户曲库（或不存在）。

#### 2) 取消收藏
`DELETE /api/v1/library/recordings/{recordingId}/favorite`

- 请求：无请求体。
- 响应 `200`：
  ```json
  { "recordingId": "uuid", "favorite": false }
  ```
- 行为：`favorite=0`，**保留曲库条目**；已为 0 时仍返回 200（幂等）。
- 异常：400 非法 UUID；401；404 不在当前用户曲库。

#### 3) 查询收藏列表
`GET /api/v1/library/favorites?page=0&size=20`

- 请求：分页规则与现有曲库一致（`page >= 0`，`size` 1–100，默认 0/20）。
- 响应 `200`：**复用现有 `LibraryRecordingsResponse` / `LibraryRecordingItem` 结构**（`items/page/size/totalElements/totalPages`），只返回 `favorite=1` 的当前用户条目，按 `added_at DESC, id DESC`。
- 异常：400 分页非法；401。
- 不复用 `GET /api/v1/library/recordings` 加筛选参数，避免改动已冻结契约；新增独立端点即可。

### C.2 识别历史

#### 4) 查询识别历史
`GET /api/v1/recognition-history?page=0&size=20`

- 请求：`page >= 0`，`size` 1–100，默认 0/20；可选（非必需）`status` 精确过滤 `SUCCEEDED/NO_MATCH/FAILED`。
- 响应 `200`：
  ```json
  {
    "items": [
      {
        "id": "history-uuid",
        "recognitionId": "recognition-uuid",
        "status": "SUCCEEDED",
        "title": "晴天",
        "artists": ["周杰伦"],
        "album": "叶惠美",
        "recordingId": "recording-uuid-or-null",
        "providerId": "audd",
        "errorCode": null,
        "recognizedAt": "2026-12-23T12:00:00Z"
      }
    ],
    "page": 0,
    "size": 20,
    "totalElements": 1,
    "totalPages": 1
  }
  ```
- 说明：按 `recognized_at DESC, id DESC` 排序；`NO_MATCH`/`FAILED` 的 `title/album/recordingId` 为 `null`、`artists` 为空数组，`FAILED` 带 `errorCode`；`recordingId` 仅在用户确认候选后非空；Mock 任务不写入、不返回。
- 异常：400 分页/status 非法；401。

### C.3 歌单

#### 5) 歌单列表
`GET /api/v1/playlists`

- 响应 `200`：
  ```json
  {
    "items": [
      {
        "playlistId": "uuid",
        "title": "我的歌单",
        "itemCount": 3,
        "createdAt": "2026-12-23T12:00:00Z",
        "updatedAt": "2026-12-23T12:05:00Z"
      }
    ]
  }
  ```
- 仅当前用户歌单，按 `updated_at DESC, id DESC`；`itemCount` 用子查询统计 `playlist_item`。
- 异常：401。歌单数量少，不做分页（最小实现）。

#### 6) 创建歌单
`POST /api/v1/playlists`

- 请求体：`{ "title": "我的歌单" }`
- 校验：`title.trim()` 非空、长度 ≤ 255；不限制同名（现有表无唯一约束，最小实现）。
- 响应 `201`：返回与列表项相同的歌单摘要（`itemCount: 0`）。
- 异常：400 标题空白/超长/请求体非法；401。

#### 7) 重命名歌单
`PATCH /api/v1/playlists/{playlistId}`

- 请求体：`{ "title": "新名称" }`，校验同上。
- 响应 `200`：更新后的歌单摘要。
- 异常：400 非法 UUID/标题非法；401；404 歌单不存在或不属于当前用户。

#### 8) 删除歌单
`DELETE /api/v1/playlists/{playlistId}`

- 响应 `204`（无响应体）。
- 行为：仅删除当前用户歌单，`playlist_item` 由外键级联删除；`recording` / `user_library` / 收藏状态不变。
- 异常：400 非法 UUID；401；404 歌单不存在或不属于当前用户。

#### 9) 查询歌单内歌曲
`GET /api/v1/playlists/{playlistId}/items?page=0&size=50`

- 请求：分页规则同上（`size` 1–100，默认 50；无分页也可，但沿用现有分页模式）。
- 响应 `200`：
  ```json
  {
    "playlistId": "uuid",
    "title": "我的歌单",
    "items": [
      {
        "playlistItemId": "uuid",
        "addedAt": "2026-12-23T12:01:00Z",
        "sortKey": "000001700000000000-abc",
        "recording": { "...同 RecordingView..." },
        "work": { "...同 WorkView..." },
        "releaseTrack": { "...或 null..." },
        "release": { "...或 null..." }
      }
    ],
    "page": 0,
    "size": 50,
    "totalElements": 1,
    "totalPages": 1
  }
  ```
- 复用 `RecordingView/WorkView/ReleaseTrackView/ReleaseView` 与 `JdbcLibraryRepository` 的四层读取规则（无发行返回 null）；按 `sort_key ASC, added_at ASC`。
- 异常：400 非法 UUID/分页；401；404 歌单不存在或不属于当前用户。

#### 10) 添加歌曲到歌单
`POST /api/v1/playlists/{playlistId}/items`

- 请求体：`{ "recordingId": "uuid" }`
- 行为：
  - 校验歌单属于当前用户（否则 404）；
  - 校验 `recordingId` 存在于当前用户 `user_library`（否则 404，避免把非曲库歌曲加入歌单）；
  - 若该歌曲已在歌单中，幂等返回 200，不新增行（依赖 `uq_playlist_item_recording`，捕获并发唯一键冲突同样按已存在处理）；
  - 新增时生成 `sort_key` 并刷新 `playlist.updated_at`。
- 响应 `200`：
  ```json
  { "playlistItemId": "uuid", "recordingId": "uuid", "added": true }
  ```
  已存在时返回原 `playlistItemId` 且 `added: false`。
- 异常：400 非法 UUID；401；404 歌单不存在/不属于当前用户，或歌曲不在当前用户曲库。

#### 11) 从歌单移除歌曲
`DELETE /api/v1/playlists/{playlistId}/items/{recordingId}`

- 响应 `204`；重复移除幂等返回 204；刷新 `playlist.updated_at`。
- 行为：只删除 `playlist_item`，不删除 `recording` / `user_library`（不影响收藏）。
- 异常：400 非法 UUID；401；404 歌单不存在或不属于当前用户。

---

## D. 桌面端交互方案

原则：沿用现有“工作台单页分区”结构，不引入 Router、不新增窗口、不改造已验收的悬浮面板。

1. **曲库 / 收藏（`LibrarySection` 扩展）**
   - 工作台现有“个人曲库”区域即曲库入口。
   - 卡片与详情弹层增加“收藏 / 取消收藏”按钮，调用 `PUT/DELETE /api/v1/library/recordings/{id}/favorite` 后刷新当前页与详情；继续复用现有 `favorite` 标签与 `localPlaceholder` 展示。
   - 增加“只看收藏”开关（或“全部 / 收藏”两个切换按钮），切到收藏时调用 `GET /api/v1/library/favorites`，分页行为与现有列表一致。
2. **歌单（新增 `PlaylistSection`，放在 `LibrarySection` 之后）**
   - 单页内展示当前用户歌单列表，提供创建输入框、重命名、删除；
   - 点击某歌单进入同分区内的简单详情（可复用现有 `detail-overlay` 或内联面板，不新增路由）：显示歌曲列表、移除按钮；
   - 在曲库卡片/详情中提供“加入歌单”选择（下拉选择现有歌单，或按需创建后加入）；
   - 删除歌单前明确提示“仅删除歌单，歌曲仍保留在曲库”。
3. **识别历史（新增 `RecognitionHistorySection`，放在 `RecognitionSection` 之后或曲库之前）**
   - 列表展示时间、状态标签（识别成功/未匹配/识别失败）、歌曲标题/艺人/专辑；`recordingId` 非空时可跳转到曲库详情（若不在曲库则提示“已识别，未加入曲库”）；
   - 不展示 Mock 记录（服务端已过滤）；失败/未匹配只展示状态与错误提示，不提供“自动入库”。
   - 不支持自动轮询历史，按需“刷新”。
4. **悬浮面板**：M3 最小范围**不修改** `PanelApp.tsx`（保持 M1/M2 已验收行为）。识别结果后续如需在面板直接收藏，应另行评审（当前面板不执行确认入库，直接收藏会绕过用户确认流程）。
5. **API Client / IPC / 类型**
   - 在 `electron/recognitions.ts` 中扩展 `RecognitionClient`（复用 `send` 与 `describeHttpError`）或新增轻量 `library` 客户端类；新增方法：`favorite`、`unfavorite`、`listFavorites`、`listRecognitionHistory`、`listPlaylists`、`createPlaylist`、`renamePlaylist`、`deletePlaylist`、`listPlaylistItems`、`addPlaylistItem`、`removePlaylistItem`。
   - `electron/main.ts` 注册对应 IPC handler 并做参数类型校验；`electron/preload.ts` 白名单暴露；`src/types.ts` 增加响应/结果类型与 `window.musicbridge` 声明。
   - 继续保持令牌、Base URL、网络请求只在主进程；渲染层只接收投影结果，不暴露任何文件路径或密钥。

---

## E. 实施拆分

### 批次 1：收藏能力（后端）
- **内容**：在 `LibraryRepository`/`JdbcLibraryRepository` 增加 `updateFavorite(userId, recordingId, boolean)` 与收藏分页查询；`LibraryService` 增加收藏/取消/收藏列表；`LibraryController` 增加 C.1 三个端点与必要 DTO。
- **文件范围**：`library/LibraryRepository.java`、`library/JdbcLibraryRepository.java`、`library/LibraryService.java`、`web/library/LibraryController.java`、新增 `web/library/FavoriteResponse.java`（或复用现有 DTO）；对应测试。
- **依赖**：无（不改表结构、不改确认链路）。
- **测试**：
  - 单元/接口测试：认证必需、合法/非法 UUID、404 非本用户/不存在、重复 PUT/DELETE 幂等、收藏列表只返回当前用户 `favorite=1`、分页校验；
  - MySQL 集成测试：收藏后重启（新连接/新服务实例）仍为 true；取消收藏后 `user_library` 行保留；重复确认入库不重置 favorite；两用户隔离。
- **验收**：收藏状态落库且在服务重启后保留；同一歌曲只有一条 `user_library`；取消收藏不丢歌曲条目；既有曲库只读端点行为与测试不变。

### 批次 2：识别历史（后端 + 迁移 V8）
- **内容**：V8 建 `recognition_history`；新增 record/repository/service/controller 与历史查询；`RecognitionWorker` 在非 Mock 终态写入（SUCCEEDED/NO_MATCH/FAILED）；`RecognitionConfirmService` 确认后回填 `recording_id`；历史列表 API。
- **文件范围**：`db/migration/V8__recognition_history.sql`；新增 `recognition/RecognitionHistory*.java`、`web/history/RecognitionHistoryController.java`；小范围增量修改 `recognition/RecognitionWorker.java`、`recognition/RecognitionConfirmService.java`、`recognition/RecognitionConfiguration.java`（如需装配）；对应测试。
- **依赖**：独立于批次 1；复用批次 0 已有确认链路。
- **测试**：
  - 历史服务/接口测试：SUCCEEDED/NO_MATCH/FAILED 状态与字段、分页、跨用户隔离、400/401、`status` 过滤；
  - Mock 隔离：`mock-*` 任务不写入历史、列表不出现；
  - 持久化/清理：`RecognitionCleanupJob` 删除 24h 过期任务后历史仍保留；候选删除后历史快照仍可读；重复终态幂等；
  - 确认回填：确认后历史 `recordingId` 更新，未确认保持 null；失败/未匹配不产生 `recording`/`user_library` 行（逐表核对）；
  - 迁移：`MySqlMigrationTest` 验证 V7→V8 升级保留既有数据。
- **验收**：能查看真实完成的识别历史与状态；Mock 不出现在历史；失败/未匹配不写入正式曲库；历史不随 24h 任务清理消失。

### 批次 3：歌单（后端 + 迁移 V9）
- **内容**：V9 为 `playlist_item` 加唯一约束；新增歌单仓储/服务/控制器，实现 C.3 全部接口；添加歌曲时事务校验曲库归属与生序 `sort_key`；删除歌单仅级联关联。
- **文件范围**：`db/migration/V9__playlist_item_unique.sql`；新增 `playlist/PlaylistRepository.java`、`JdbcPlaylistRepository.java`、`PlaylistService.java` 及记录类；新增 `web/playlist/PlaylistController.java` 与 DTO；对应测试。
- **依赖**：批次 1（收藏/曲库校验可复用 `user_library`；严格说仅依赖既有 `user_library`，可与批次 1 并行，但建议按顺序）。
- **测试**：
  - 接口测试：创建/空标题/超长/重命名/删除/404/跨用户隔离/非法 UUID；
  - 添加/重复添加/移除/重复移除/查询顺序；非曲库歌曲 404；
  - MySQL 集成测试：重复添加只 1 行；唯一约束生效；删除歌单后 `playlist_item` 清空而 `recording`/`user_library` 行数不变；并发重复添加处理；迁移测试。
- **验收**：歌单 CRUD 与歌曲增删查可用且持久化；重复添加不产生重复行；删除歌单不删除歌曲数据。

### 批次 4：桌面端 API Client / IPC / 类型
- **内容**：扩展 `RecognitionClient` 或新增客户端方法、主进程 IPC handler、preload 白名单、`src/types.ts` 与 `global.d.ts` 类型；保持错误处理（401 失效会话、错误码透出）与参数校验模式。
- **文件范围**：`musicbridge-desktop/electron/recognitions.ts`、`electron/main.ts`、`electron/preload.ts`、`src/types.ts`、`src/global.d.ts`（如有必要）、`tests/` 新增 client/policy 单测。
- **依赖**：批次 1–3 的接口契约（可按契约先行，不依赖实现完成）。
- **测试**：`npm run typecheck`、`npm test`；Node 单测覆盖请求路径/方法、响应解析、400/404/401 错误归一化、返回结构校验（不发起真实网络）。
- **验收**：类型检查与既有桌面测试通过；渲染层无令牌与网络直接调用；新方法可被工作台调用。

### 批次 5：桌面端 UI 与验收
- **内容**：`LibrarySection` 增加收藏按钮、收藏筛选；新增 `PlaylistSection`、`RecognitionHistorySection` 并接入 `App.tsx`；补充样式；手动联调验收。
- **文件范围**：`src/components/LibrarySection.tsx`、新增 `src/components/PlaylistSection.tsx`、`src/components/RecognitionHistorySection.tsx`、`src/App.tsx`、`src/styles.css`（及必要时 `src/lib/format.ts`）、相关测试。
- **依赖**：批次 1–4。
- **测试/验收**：
  - 自动化：`npm run typecheck && npm test`；后端完整测试（含 MySQL 集成按约定设置 `MB_RUN_MYSQL_IT=true`）；
  - 手动场景：真实非 Mock 识别确认入库 → 收藏 → 重启应用/后端后仍为已收藏且无重复；收藏列表正确；创建歌单 → 加歌 → 重复加歌不重复 → 重命名 → 删除歌单后曲库与收藏仍在；历史中可见成功/未匹配记录且无 Mock；失败任务不进入曲库；所有新增数据在后端重启后保留。
- **验收标准**：M3 三项能力端到端可用；既有 M1/M2 识曲、确认、试听、悬浮面板行为与测试不回归；`git diff --check` 通过且无敏感信息。

---

## F. 风险与边界

| 风险 / 边界 | 现状与处理 |
| --- | --- |
| **重复收藏** | `user_library` 已有 `UNIQUE(user_id, recording_id)`；收藏只 UPDATE 不 INSERT，天然避免重复行；`addToUserLibrary` 的 `ON DUPLICATE KEY UPDATE id=id` 不重置 `favorite`。需测试重复确认 + 收藏组合。 |
| **重复添加歌单歌曲** | 现有 `playlist_item` 无唯一约束，是真实缺口；V9 增加 `UNIQUE(playlist_id, recording_id)` 并在服务层把唯一键冲突按“已存在”处理。迁移前检查存量重复行（当前无写入方，预期为空）。 |
| **删除歌单时歌曲是否保留** | `playlist_item.playlist_id → playlist.id ON DELETE CASCADE` 只删关联行；`recording` 与 `user_library` 不被删除，收藏状态保留。需集成测试逐表确认行数。 |
| **识别历史与正式曲库关系** | 历史独立表，不自动写入 `work/recording/user_library`；`SUCCEEDED` 记录歌曲快照，`NO_MATCH/FAILED` 无歌曲信息；只有用户确认候选才创建正式 Recording（`addToLibrary` 决定是否同时进曲库）；历史 `recording_id` 由确认回填，`ON DELETE SET NULL` 防悬空。 |
| **Mock 结果隔离** | 服务端确认链路已有 403 `MOCK_RESULT_NOT_CONFIRMABLE` 守卫（`RecognitionConfirmService`），不得弱化；历史写入端必须以同一 `mock-` 前缀判定跳过 Mock 成功任务，历史查询端不得返回 Mock；桌面端保留现有 Mock 禁止确认提示。Mock 永远不会产生 `user_library` 行，因此不会出现在收藏/歌单来源中。 |
| **数据库迁移兼容性** | V8 仅新增表，V9 仅新增唯一索引（`playlist_item` 当前无写入方）；均为增量、可回滚式风险低。Flyway 11.7.2 对 MySQL 8.4 的升级告警既有，本阶段不升级依赖；实现前先验证存量 `playlist_item` 无重复，迁移测试覆盖 V7→V8→V9 且旧数据不丢。 |
| **历史写入与任务终态的一致性** | `RecognitionWorker` 的 `markTerminal` 与历史写入目前不在同一事务；极端崩溃窗口可能漏一条历史。最小实现采用“终态成功后立即幂等 upsert，写失败只告警”，不阻断既有任务终态；如需更强一致后续再收敛事务。历史不随任务清理删除。 |
| **24h 清理对历史的依赖** | 不得把历史列表建立在 `recognition_task`/`recognition_candidate` 上（会被 `RecognitionCleanupJob` 删除）；历史表不建任务外键，保留独立快照。 |
| **收藏范围边界** | 收藏只允许针对当前用户 `user_library` 中的歌曲；`addToLibrary=false` 确认的 Recording 可被历史关联但不在曲库、不能收藏（404）。UI 需提示先加入曲库；不隐式创建库条目。 |
| **M1/M2 回归风险** | 不修改 `/clips`、`/recognitions` 既有请求/响应与状态码、`/api/v1/library/recordings*` 只读语义、enrich/preview/cover 与悬浮面板；对 `RecognitionWorker`/`RecognitionConfirmService` 仅做增量历史写入/回填，需以现有确认、Mock 防护、幂等、试听测试作为回归门禁。 |
| **桌面端安全与持久化** | 新 IPC 沿用 `contextIsolation`、`sandbox`、参数类型校验，令牌只在主进程；所有状态持久化在 MySQL（收藏/歌单/历史），重启后端与桌面端后恢复，不依赖 `localStorage` 作为数据源（`localStorage` 仍只用于上次任务 ID 等 UI 记忆）。 |
| **其他非目标** | 不做复杂播放队列、推荐、社交分享、下载、歌词；不新增 `Track/Song/Music` 重复实体；不重构现有模块结构；不修改 `AGENTS.md`；歌单标题允许重名、不做分页列表细化、不做历史清理策略（本地轻量数据，后续如有需要再评估）。 |
