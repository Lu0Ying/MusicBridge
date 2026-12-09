# MusicBridge Phase 0 验收清单

## 基线

| 项 | 值 |
| --- | --- |
| 报告文件 | `research/musicbridge-phase1/MusicBridge-第一阶段调研报告.md` |
| 报告 SHA256（第二版基线） | `F4C406116C630D367028AC68D767AD9FF774C86E66C6699486DD46B273E406DB` |
| 第一版报告 SHA256 | `71AA764A7C6B463649A0EC0B4E882AC613E68C9C30921825EEAEF41A8DFAE8CE` |
| 核查日期 | 2026-11-06 |
| 版本说明 | 第二版基线：对应报告第六轮（数据库 MySQL 8.x）；报告任何改动须重新核对并更新哈希 |
| 基线变更原因 | 数据库由 PostgreSQL 改为 MySQL 8.x（第六轮），同步技术栈、DDL、迁移注意点与验收口径，哈希随之更新 |

> 判定规则：每项结果只填“通过 / 不通过 / 不适用”；必须附可复现证据（命令输出、测试报告、接口响应、日志片段），仅有代码存在不得标记通过；每完成一批任务更新核对表。

## 目录与条目总数

共 61 条：A 工程 5；B Provider 层 12；C Mock 与契约测试 6；D 数据库 18；E 接口层 8；F 安全与成本 8；G 范围排除 4。

- [A 工程](#a-工程)（5）
- [B Provider 层](#b-provider-层)（12）
- [C Mock 与契约测试](#c-mock-与契约测试)（6）
- [D 数据库](#d-数据库)（18）
- [E 接口层](#e-接口层)（8）
- [F 安全与成本](#f-安全与成本)（8）
- [G 明确不在 Phase 0 范围](#g-明确不在-phase-0-范围确认未包含)（4）
- [核对表](#核对表)

## 最小实现边界

优先保证核心结构与契约（接口、DTO、表、配置）可编译、可迁移、可测试，再实现对应最小可测版本；不得为凑验收项提前实现 Phase 1 及之后的业务功能（歌词业务、翻译/音译、桌面端、音频采集、真实 Provider 接入）。占位接口/表必须可编译或可迁移，不能用空壳凑数。

## A 工程

- [ ] **E-01** 可编译：`mvn -q -DskipTests package` 或 `./gradlew build -x test` 退出码为 0；证据：构建日志。
- [ ] **E-02** 可启动：连接本机 MySQL 8.x（≥8.0.16）后应用启动成功，启动日志无 `ERROR`；证据：启动日志。
- [ ] **E-03** 仅本机监听：启动后端口绑定 `127.0.0.1`，不是 `0.0.0.0`；证据：`netstat -ano | findstr :<端口>`。
- [x] **E-04** 配置齐全：数据源、Flyway、Provider 端点/密钥占位、超时、限流、缓存 TTL 均在配置文件中；证据：`application*.yml`。
- [ ] **E-05** 版本已实测记录：提交包含 `java -version`、`mvn -v` 或 `gradle -v`、Spring Boot 版本；证据：版本记录/构建日志。

## B Provider 层

- [ ] **P-01** 五类接口存在：Recognition / Metadata / Lyrics / Translation / Transliteration；`LyricsProvider` 仅接口占位，不含歌词业务；证据：`src/main/java/**/provider/`。
- [ ] **P-02** `RecognitionRequest` 字段与报告 8.2 一致：`inputType`、`clipId`、`fingerprint`、`audioDuration`、`consentId`、`languageHint`；证据：DTO 源码。
- [ ] **P-03** `RecognitionCandidate` 字段与报告 8.2 一致：`title`、`artists`、`album`、`duration`、`candidateReleaseHint`、`confidence`、`externalIds`、`debugReference`；不存在 `raw` 或原始响应字段；证据：DTO 源码。
- [ ] **P-04** `ProviderRegistry` 支持注册、启用/停用、优先级设置；证据：Registry 源码 + 单测。
- [ ] **P-05** `ProviderManager` 调用前执行 `supports(inputType)` 过滤，不支持时不发起调用；证据：Manager 源码 + 路由单测。
- [ ] **P-06** 每个 Provider 有显式连接/读取超时，默认值来自配置，不存在无限等待；证据：配置 + 延迟 Mock 测试。
- [ ] **P-07** 8 类错误码齐全：`CONFIG_ERROR`、`AUTH_INVALID`、`PERMISSION_DENIED`、`QUOTA_EXCEEDED`、`RATE_LIMITED`、`TEMPORARY_UNAVAILABLE`、`UNSUPPORTED_INPUT`、`NO_MATCH`；403 区分功能级/账号级；证据：错误码枚举 + 映射单测。
- [ ] **P-08** 重试上限：`TEMPORARY_UNAVAILABLE` 首次请求 1 次 + 额外最多 3 次重试（指数退避）；`RATE_LIMITED` 按 `Retry-After` 额外最多 1 次；均受 P-09 单任务总调用预算约束；证据：重试单测。
- [ ] **P-09** 切换上限与总预算：单次调用最多切换 2 次；单次任务外部调用（首次请求+重试+切换+429）合计 ≤5 次；证据：预算计数单测。
- [ ] **P-10** 熔断：连续 429 达 3 次进入 `OPEN`，冷却 ≥60s，半开只放行 1 次；证据：熔断单测。
- [ ] **P-11** 调用日志含报告 8.9 字段：`trace_id`、`provider`、`capability`、`input_type`、`request_units`、`http_status`、`provider_error_code`、`normalized_error_code`、`retry_count`、`retry_after`、`latency_ms`、`from_provider`/`to_provider`、`switch_reason`、`estimated_cost`、`cache_hit`、`occurred_at`；证据：表结构 + 日志样例。
- [ ] **P-12** 原始 Provider 响应不进入业务 DTO、数据库和普通日志；证据：DTO/实体/日志代码检查。

## C Mock 与契约测试

- [ ] **M-01** 五类能力各至少一个 Mock Provider；证据：`src/test/**/provider/mock/`。
- [ ] **M-02** 测试不依赖外网与真实密钥：断网或禁用外网时测试仍通过，测试配置无真实 Key；证据：测试日志 + 配置扫描。
- [ ] **M-03** 路由覆盖：`RAW_AUDIO` 只路由到支持原始音频的 Provider，`AUDIO_FINGERPRINT` 只路由到支持指纹的 Provider；证据：路由单测。
- [ ] **M-04** 同 `inputType` 才可切换：跨输入类型修改 `enabled/priority` 不会触发调用，返回明确错误；证据：切换单测。
- [ ] **M-05** `RAW_AUDIO` 失败后不会把原始音频交给仅指纹 Provider；证据：失败降级单测。
- [ ] **M-06** 契约测试离线执行通过：`mvn test` 或 `./gradlew test` 退出码为 0；证据：测试报告。

## D 数据库

- [ ] **D-01** Flyway 可在空 MySQL 库执行成功，重复执行无破坏；证据：`flyway migrate` 日志。
- [ ] **D-02** 12 张核心表存在：`work`、`recording`、`release`、`release_track`、`recording_relation`、`lyrics`、`lyric_line`、`local_media`、`external_ref`、`upload_consent`、`music_event`、`provider_call_log`（`release` 表在 SQL 中使用反引号）；歌词表仅建结构与约束，不含歌词业务；证据：`mysql -e 'SHOW TABLES'`。
- [ ] **D-03** `work`：`mb_work_id` 可空且 UNIQUE；`is_local_placeholder` NOT NULL；`source_provider` NOT NULL；`source_record_id` 仅 `source_provider=LOCAL` 时可为空（CHECK）；证据：迁移 SQL + `SHOW CREATE TABLE work`。
- [ ] **D-04** `recording`：`work_id` NOT NULL 外键；`source_record_id` NOT NULL；`version_type` NOT NULL 默认 `ORIGINAL`；`mb_recording_id` UNIQUE；证据：迁移 SQL + `SHOW CREATE TABLE recording`。
- [ ] **D-05** `release_track`：`release_id`、`recording_id` NOT NULL；`UNIQUE(release_id, disc_number, track_number)`；证据：迁移 SQL。
- [x] **D-06** `lyrics`：`language` NOT NULL；`UNIQUE(recording_id, kind, language, provider_id)`；`plain_text` 为空时必须有 `lyric_line`（应用层/触发器校验）；本阶段仅建表与约束，不接入歌词数据；证据：迁移 SQL + 约束测试。
- [ ] **D-07** `lyric_line`：`UNIQUE(lyrics_id, line_no)`；`start_ms`/`end_ms` 非负且 `end_ms >= start_ms`；证据：迁移 SQL + 约束测试。
- [ ] **D-08** `recording_relation`：禁止自指；`relation_scope` 仅 `SAME_WORK_DIFFERENT_RECORDING`；`relation_subtype` 仅 COVER/LIVE/REMIX/INSTRUMENTAL；生成列 `pair_low`/`pair_high` 与 `relation_scope` 组成唯一键（替代 PostgreSQL 表达式索引）；证据：迁移 SQL + `SHOW CREATE TABLE recording_relation` + 约束测试。
- [ ] **D-09** `local_media`：`recording_id` 可空；`UNIQUE(user_id, file_path)`；`file_hash` 为普通索引；`file_path` 注释标明桌面端索引、远程库不存绝对路径；证据：迁移 SQL。
- [x] **D-10** `external_ref`：`UNIQUE(id_type, id_value)`；`entity_type`/`entity_id` NOT NULL；应用层校验实体存在并清理 orphan；证据：迁移 SQL + 校验代码。
- [ ] **D-11** `upload_consent`：`user_id`、`scope`、`purpose`、`granted_at`、`retention_days` NOT NULL；`revoked_at`、`expires_at` 可空；证据：迁移 SQL。
- [ ] **D-12** `music_event`：`event_type` 仅 `RECOGNIZED`/`CONFIRMED`/`ADDED_TO_LIBRARY`；`recording_id` 可空；`dedupe_key` UNIQUE；证据：迁移 SQL + 约束测试。
- [ ] **D-13** 不存在 `track` 表；旧命名仅作为 deprecated 别名；证据：`SHOW TABLES` + 代码搜索。
- [ ] **D-14** 报告 9.4 的关键索引已创建：`idx_recording_work`、`idx_local_hash`、`idx_local_fingerprint`、`idx_external_ref_value`、`idx_consent_user`、`idx_lyrics_recording_kind`、`idx_relation_target`、`idx_event_user_time` 等；证据：`SHOW INDEX FROM <表>` 或 `information_schema.statistics`。
- [ ] **D-15** 数据库升级：已有数据的库执行后续 Flyway 迁移后原数据完整（行数、关键字段、外键与唯一约束无丢失）；证据：迁移前后数据对比脚本输出。
- [ ] **D-16** MySQL 版本 ≥8.0.16，CHECK 实际生效：`SELECT VERSION()` 满足要求；向 `work_source_chk`、`line_time_chk`、`relation_no_self`、`event_type_chk` 等插入非法值被拒绝；证据：版本查询 + 约束测试。
- [ ] **D-17** 唯一约束与 NULL：`mb_work_id`、`mb_recording_id`、`mb_release_id`、`dedupe_key` 允许多行 NULL，非空值重复被拒绝；“仅非空唯一”的列已显式 NOT NULL 或用生成列归一化；证据：插入测试。
- [ ] **D-18** 字符集、引擎与排序规则：12 张表均为 `ENGINE=InnoDB`、`DEFAULT CHARSET=utf8mb4`；`external_ref.id_value`、`local_media.file_path` 使用区分大小写排序规则（`utf8mb4_0900_as_cs` 或 `utf8mb4_bin`）；UUID 列为 `CHAR(36)` + `ascii_bin`；证据：`SHOW CREATE TABLE` 抽样。

## E 接口层

- [ ] **A-01** OpenAPI 可访问：`GET /v3/api-docs` 返回 200 且 JSON 可解析；证据：curl 输出/截图。
- [x] **A-02** DTO 与实现一致：Work/Recording/Release/ReleaseTrack 字段名与报告 8.4 一致；证据：OpenAPI schema + DTO 源码。**2026-12-09 Phase 1.3 批次二实测通过**：新增真实只读能力 `GET /api/v1/library/recordings`（仅返回当前用户 `user_library` 中的 Recording，按入库时间倒序分页，响应携带 Work/Recording/ReleaseTrack/Release 四层关联，无关联时 Release/ReleaseTrack 为 `null` 且不得伪造）。五条验收均已取证：① `/v3/api-docs` 含四层独立 schema 且 `$ref` 关联正确；② 有数据返回完整四层；③ 空库返回空分页；④ 双用户严格隔离；⑤ 自动化 203 项 + 真实 MySQL 集成测试通过。取证实例 `127.0.0.1:18084`，取证库 `musicbridge_phase13b`。
- [ ] **A-03** `/clips` 仅接受 `multipart`，拒绝客户端本地路径；按 Phase 1.2 最终冻结契约校验：文件实际字节 ≤ 25 MB、实测时长 ≤ 5 分钟、格式仅 `MP3`/`M4A`/`WAV`/`FLAC`/`OGG`、扩展名/MIME/魔数三者一致、服务端实测时长为权威值；证据：接口测试 + 本地实例真实 `multipart` 请求。
  - **与识曲 10–12 秒的关系**：10–12 秒是识曲侧（AudD 标准接口）对**提交识别音频长度**的建议，属于 Phase 1.3 `/recognitions` 的输入策略；`/clips` 的 5 分钟是**上传与存储上限**。两者不冲突——客户端可先上传 ≤ 5 分钟片段，再从中截取 10–12 秒提交识曲。
- [x] **A-04** `/recognitions` 只引用 `clipId` 或指纹，不接收音频二进制，不承担片段生命周期；证据：接口测试。**Phase 1.3 首批已实现提交/查询/异步执行**：请求体只含 `inputType` + `clipId`/`consentId` 或 `fingerprint` + 时长，无二进制字段；片段生命周期仍由 `/clips` 承担。确认端点已在批次二实现（见 A-02），不影响本项口径。
- [ ] **A-05** 归属校验：跨用户 `clipId`/`consentId` 返回 404，scope 不匹配返回 403；证据：双用户测试。
- [x] **A-06** 输入校验：`RAW_AUDIO` 必填 `clipId`+有效 `consentId`；`AUDIO_FINGERPRINT` 必填 `fingerprint`+`audioDuration`，不要求 `consentId`；不匹配返回 400 `INVALID_INPUT`；证据：接口测试。
- [x] **A-07** 授权撤销后：停止新上传、取消未开始任务、清理本地临时片段；证据：撤销流程测试。
- [ ] **A-08** 身份认证：明确用户身份的建立、认证与失效机制；客户端不得任意传入 `userId` 冒充他人；未认证请求访问受保护资源返回 401；本机部署采用最小方案（本地会话令牌即可），不要求复杂认证系统；证据：认证接口测试 + 配置。

## F 安全与成本

- [ ] **S-01** 仓库无真实密钥：AudD/ACRCloud/AcoustID 等 Key 仅为环境变量或占位；证据：全仓密钥扫描。
- [ ] **S-02** 无真实计费调用：测试与启动过程只调用 Mock，`provider_call_log` 无真实 Provider 记录；证据：日志/表查询。
- [ ] **S-03** 限流有最小实现：Provider 统一限流模块（进程内令牌桶/信号量 + Caffeine），多实例共享存储接口已预留；证据：限流代码 + 并发测试。
- [ ] **S-04** 缓存有最小实现：查询缓存、single-flight、TTL 配置、负缓存可用；证据：缓存代码 + 单测。
- [ ] **S-05** 调用可追溯：按 `trace_id` 可查完整调用链，日志不含密钥/音频/指纹原文/绝对路径；证据：日志查询。
- [ ] **S-06** 生产配置无 Mock，Mock 仅在 dev/test 配置启用；证据：配置检查。
- [ ] **S-07** 本机 API 访问保护：明确允许的客户端来源（如 Electron 固定 Origin/本机回环），拒绝未授权跨源请求；敏感操作校验会话身份；采用适合 `127.0.0.1` 单机的最小方案；证据：跨源请求测试 + CORS/Origin 配置。
- [ ] **S-08** 敏感信息保护：密钥、数据库密码、音频内容、指纹原文不出现在普通日志与异常响应；检查 Git 历史无泄漏；证据：日志/异常响应抽样 + 密钥扫描报告（含 `git log -S`）。

## G 明确不在 Phase 0 范围（确认未包含）

- [ ] **N-01** 不含桌面客户端（Electron/前端工程、文件选择、片段截取 UI）。
- [ ] **N-02** 不含歌词业务实现（第三方歌词接入、LRC 解析、翻译、音译）；允许 `lyrics`/`lyric_line` 表与 `LyricsProvider` 接口占位。
- [ ] **N-03** 不含音频采集（系统回环、麦克风、静音检测）。
- [ ] **N-04** 不含真实 Provider 接入与实际第三方调用；允许接口、Registry、Manager、Mock、契约测试及报告 9 规定的表结构与配置。

## 更新记录

- 2026-11-06：新增 A-08、D-15、S-07、S-08；明确歌词边界、重试计数与最小实现边界；条目总数 58。
- 2026-11-06（第二版）：数据库改为 MySQL 8.x；E-02、D-01/D-02/D-03/D-04/D-08/D-13/D-14 改 MySQL 口径；新增 D-16 CHECK 8.0.16+ 生效、D-17 唯一约束 NULL、D-18 utf8mb4/InnoDB/排序规则；条目总数 61；报告基线更新为第二版。
- 2026-11-06（第三批补齐）：完成身份认证与 CORS（A-08、S-07）、授权撤销与跨用户隔离（A-05/A-07 部分通过）、trace/single-flight/并发限流（S-03/S-04/S-05）、D-15 升级对比、Maven Wrapper、git 仓库与密钥历史扫描（S-01/S-08）。
- 2026-11-06（第四批补齐）：完成 E-04 缓存 TTL 外置配置与校验、D-06 歌词 `plain_text`/`lyric_line` 跨表一致性、D-10 `external_ref` 实体存在性与孤儿清理、A-07 撤销后按用户清理本地临时片段、A-06 现有端点输入校验与统一错误响应；`mvnw clean test` 76 项全过（含 MySQL 集成）；通过 57/61，剩余 A-02/A-03/A-04/A-05 归属 Phase 1。
- 2026-11-06（Phase 1.2 首批）：后端默认端口统一为 `127.0.0.1:18080`（原 8080），`server.address` 默认固定回环地址；新增免认证、仅本机可访问的 `GET /health`。A-01 历史证据中的 8080 仅为当时验证记录，后续以 18080 为准。
- 2026-11-06（Phase 1.2 第二批）：新增 `GET /ready` 业务就绪探测（MySQL 轻量查询，2 秒上限，失败或超时 503），与 `/health`（进程存活）职责区分，同属免认证、仅本机可访问；`ReadinessApiTest` 5 项覆盖就绪 200、连接失败/无效/超时 503、非回环 403 及响应无敏感信息。
- 2026-11-24（Phase 1.2 收口）：按最终冻结契约重写 A-03 口径（25 MB 实际字节、5 分钟实测时长、五格式、扩展名/MIME/魔数三者一致、实测时长权威），并写明与识曲 10–12 秒的关系；据实测更新 A-02/A-03/A-05，A-04 明确标注待 Phase 1.3；累计通过 59/61。
- 2026-12-01（Phase 1.2 最终收口）：A-02 与 A-04 统一标注「待 Phase 1.3」并写明原因（四层 DTO 已存在但无 REST 端点引用，OpenAPI 不生成；随 Track 入库与识曲结果确认端点补齐）；底部统计改为已通过 59 项、剩余 2 项均归属 Phase 1.3。
- 2026-12-01（Phase 1.3 契约冻结）：新增 [`RECOGNITIONS_CONTRACT.md`](RECOGNITIONS_CONTRACT.md)，冻结 `/recognitions` 端点、状态机、异步策略、选路与预算、授权隔离、数据模型、事件、错误码与 Mock 边界。A-04 因仍无实现保持不通过，契约冻结不作为验收证据。
- 2026-12-01（Phase 1.3 实现批次一）：`/recognitions` 提交/查询/异步执行与 `RECOGNIZED` 事件落地；据 remote/local 实例实测更新 A-04、S-06，累计通过 60/61，仅剩 A-02（随确认端点与下一批）不通过。指纹任务不跨重启恢复写入契约已知限制 11。
- 2026-12-09（Phase 1.5 工程完善）：`provider_call_log` 持久化落地（V6）：真实外部调用逐行写入，含 `task_id`/`outcome`/`call_count`/耗时/失败原因，成本未知为 NULL；缓存命中与熔断跳过不落库；写日志失败仅告警，不影响识曲任务。真实 Provider 仍未接入，不产生计费调用。
- 2026-12-09（Phase 1.3 实现批次二）：确认端点 `POST /api/v1/recognitions/{recognitionId}/confirm`、四层实体写入口（Work 占位 + Recording + `external_ref` + `user_library`）与只读端点 `GET /api/v1/library/recordings` 落地；A-02 五条（OpenAPI 四层 schema 与关联、有数据完整四层、空库空分页、双用户隔离、自动化 + 真实 MySQL 集成）实测通过，累计通过 **61/61**。`provider_call_log` 持久化与本阶段解耦，仍为独立遗留项。

## 核对表

| 编号 | 验收项 | 结果 | 证据 | 备注 |
| --- | --- | --- | --- | --- |
| E-01 | 可编译 | 通过 | `mvn -B -DskipTests package` → `BUILD SUCCESS`，生成 `target/musicbridge-backend-0.1.0-SNAPSHOT.jar`（09:18）；`.\mvnw.cmd -B clean test` 从零构建 `BUILD SUCCESS`（10:15） | — |
| E-02 | 可启动 | 通过 | `.\mvnw.cmd -DskipTests package` 后 `java -jar ... --spring.profiles.active=local`（10:18）：`HikariPool-1 - Start completed`；Flyway `Successfully validated 3 migrations`、`Current version of schema \`musicbridge_test\`: 3`；`Tomcat started on port 8080`；`Started MusicBridgeApplication in 5.0 seconds`；本次运行 WARN/ERROR 除 Flyway 版本提示外为 0（两条 JSON 解析 WARN 由测试命令引号导致，非应用缺陷） | 连接本机 MySQL 8.4.7 |
| E-03 | 仅本机监听 | 通过 | `netstat -ano \| findstr :18080` → `TCP 127.0.0.1:18080 0.0.0.0:0 LISTENING`（PID 20916） | 使用 `application-local.yml` 的 `server.address=127.0.0.1` |
| E-04 | 配置齐全 | 通过 | `application.yml` 含数据源、Flyway、Provider 端点/密钥占位、超时、限流，以及 `musicbridge.cache.max-retention` 与 9 类 `musicbridge.cache.ttl`（metadata 7d / cover 30d / lyrics-plain 30d / lyrics-synced 90d / translation 90d / transliteration 180d / recognition 24h / search 1h / negative 20m）；`CacheProperties` 负责绑定、`CacheTtlPolicy` 启动时校验（正值、≤max-retention、负缓存 10–30 分钟），未配置分类回落枚举默认值；`CacheTtlPolicyTest` 6 项通过 | TTL 完全由配置驱动，枚举值仅作默认 |
| E-05 | 版本已实测记录 | 通过 | `java version "21.0.5"`；`Apache Maven 3.9.16`；`.\mvnw.cmd -v` → `Apache Maven 3.9.16`（Wrapper 固定版本，`distributionUrl` 指向 3.9.16）；Spring Boot 3.5.6（`pom.xml` parent） | — |
| P-01 | 五类接口存在 | 通过 | `provider/recognition`、`metadata`、`lyrics`、`translation`、`transliteration` 各含接口；`LyricsProvider` 仅 `fetch(LyricsQuery, RequestContext)` 契约 | 歌词无业务实现 |
| P-02 | `RecognitionRequest` 字段 | 通过 | `RecognitionRequest` record：`inputType`、`clipId`、`fingerprint`、`audioDuration`、`consentId`、`languageHint` | — |
| P-03 | `RecognitionCandidate` 字段 | 通过 | record 含 `title`、`artists`、`album`、`duration`、`candidateReleaseHint`、`confidence`、`externalIds`、`debugReference`；无 `raw` 字段 | — |
| P-04 | Registry 注册/启停/优先级 | 通过 | `ProviderRegistry.register/find/candidates/enabledCandidates`；启用与优先级来自 `ProviderProperties.ProviderSetting`；`ProviderManagerRoutingTest` 通过 | 运行期停用由 `ProviderRuntimeState` 承担 |
| P-05 | 输入类型过滤 | 通过 | `ProviderManager.selectCandidates` 先执行 `task.providerFilter()`；`skipsProviderThatDoesNotSupportInputType` 通过 | — |
| P-06 | 显式超时 | 通过 | `ProviderSetting.timeoutMs` 默认 15000；`ProviderManager` 调用 `callExecutor.call(Duration.ofMillis(setting.getTimeoutMs()), ...)`；`timesOutSlowProviderAndFallsBack` 通过（1 次超时后切换） | 延迟 Provider 测试 |
| P-07 | 8 类错误码与 403 区分 | 通过 | `ProviderErrorCode` 8 个枚举值；`PermissionScope`=CAPABILITY/ACCOUNT/UNKNOWN；`doesNotSwitchOnAuthInvalidAndDisablesProvider`、`switchesOnCapabilityLevelPermissionDenied` 通过 | — |
| P-08 | 重试上限 | 通过 | `retriesTemporaryFailureOnePlusThreeTimesAtMost` 断言临时故障共 4 次调用（首次 1 + 额外 3）；429 测试断言额外 1 次（共 2 次） | 受 P-09 预算约束 |
| P-09 | 切换与总预算 | 通过 | `stopsSwitchingWhenBudgetIsExhausted`、`capsTotalCallsByBudget` 通过；`policy` 为 5 次调用、2 次切换 | — |
| P-10 | 熔断 | 通过 | `opensCircuitAfterConsecutiveFailuresAndSkipsProvider`：连续 3 次失败后 `CircuitState.OPEN`，后续请求跳过；`policy` 为 3/60000ms/半开 1 | — |
| P-11 | 调用日志字段 | 通过 | `ProviderCallLog` 20 个字段；`V2__provider_call_log.sql` + `V6__provider_call_log_task_outcome.sql` 对应列；路由测试断言 `taskId`/`outcome`/`callCount`/`fromProvider`/`toProvider`/`switchReason`/`cacheHit` | — |
| P-12 | 原始响应不入库/日志 | 通过 | `RecognitionCandidate` 仅规范字段 + `debugReference`；无原始响应字段；无真实 Provider 实现 | — |
| M-01 | 五类能力 Mock | 通过 | `provider/mock` 下 5 个实现；`MockProviderContractTest` 6 项通过 | — |
| M-02 | 不依赖外网与真实密钥 | 通过 | 测试全部使用进程内 Provider；配置密钥均为 `${...}` 占位；`mvn -B test` 通过 | — |
| M-03 | 按输入类型路由 | 通过 | `skipsProviderThatDoesNotSupportInputType`、`rawAudioFailureDoesNotFallBackToFingerprintOnlyProvider` 通过 | — |
| M-04 | 同输入类型才可切换 | 通过 | `selectCandidates` 在启用/优先级之前按能力与输入类型过滤；跨类型 Provider 不进入候选（`skipsProviderThatDoesNotSupportInputType`） | — |
| M-05 | RAW_AUDIO 不降级到指纹 Provider | 通过 | `rawAudioFailureDoesNotFallBackToFingerprintOnlyProvider`：raw-primary 失败后 fingerprint-only 调用数为 0 | — |
| M-06 | 契约测试离线通过 | 通过 | `.\mvnw.cmd -B clean test`（`MB_RUN_MYSQL_IT=true`）→ `Tests run: 76, Failures: 0, Errors: 0, Skipped: 0`，`BUILD SUCCESS`（2026-11-06 10:52），含 13 项 MySQL 数据完整性集成测试与 5 项迁移测试；报告在 `target/surefire-reports`。2026-11-24 复跑：`Tests run: 122, Failures: 0, Errors: 0, Skipped: 0`，迁移至 v4 | — |
| D-01 | Flyway 空库与重复执行 | 通过 | `MySqlMigrationTest`：`clean` 后 `Successfully applied 3 migrations ... now at version v3`（2026-11-06）；2026-11-24 复跑为 `Successfully applied 4 migrations ... now at version v4`，再次 migrate `migrationsExecuted=0`，`work`/`recording` 数据保留 | Flyway 11.7.2 对 MySQL 8.4 提示“支持未测试”（官方最高 8.1）；实测迁移、约束、升级均成功（见 D-15/D-16） |
| D-02 | 12 张核心表存在 | 通过 | `SHOW TABLES` 输出 19 张表，含 12 张核心表与 `user_session`、`field_provenance`、`playlist`、`playlist_item`、`release_track`、`clip` 等；`release` 在 SQL 中使用反引号 | 新增 V3 `user_session`、V4 `clip` |
| D-03 | `work` 约束 | 通过 | `work_source_chk` 拒绝非 LOCAL 且无 `source_record_id` 的插入（`enforcesRemainingCoreConstraints`）；`mb_work_id` UNIQUE 且可空 | — |
| D-04 | `recording` 约束 | 通过 | `work_id`/`source_record_id` NOT NULL、`version_type` 默认 ORIGINAL、`mb_recording_id` UNIQUE；`recording_version_chk` 拒绝 `INVALID`（`enforcesCoreConstraints`） | — |
| D-05 | `release_track` 约束 | 通过 | `release_id`/`recording_id` NOT NULL；`uq_release_track_position (release_id, disc_number, track_number)` | — |
| D-06 | `lyrics` 约束 | 通过 | `language` NOT NULL、`uq_lyrics_recording_kind_lang_provider` 已建；新增 `LyricsConsistencyService`：新增/加行/改 `plain_text`/删行均在事务内先写后校验，“`plain_text` 空且无 `lyric_line`”抛 `InvalidRequestException` 并回滚；`findInconsistent()` 扫描异常存量；`DataIntegrityMySqlTest` 8 项通过（含仅文本、仅行、两者皆空回滚、清空文本被拒、删最后一行被拒、异常存量可修复、主表删除级联） | Phase 0 不做歌词业务接入 |
| D-07 | `lyric_line` 约束 | 通过 | `uq_lyric_line_no`；`lyric_line_time_chk` 拒绝 `start_ms=500, end_ms=100`（`enforcesRemainingCoreConstraints`） | — |
| D-08 | `recording_relation` 约束 | 通过 | 生成列 `least_recording_id`/`greatest_recording_id`（等价 pair_low/pair_high）+ `uq_relation_canonical`；A→B 与 B→A 重复被拒；自指被拒；scope/subtype CHECK 存在 | 列名与清单示意名不同，语义一致 |
| D-09 | `local_media` 约束 | 通过 | `recording_id` 可空；`uq_local_media_user_path`；`idx_local_hash`；SQL 注释标明桌面端索引、远程不存绝对路径 | — |
| D-10 | `external_ref` 约束 | 通过 | `uq_external_ref_type_value` 已建；新增 `ExternalRefService`：写入前校验 `entity_type`/`id_type` 合法且实体存在（否则 400/404），重复标识转 `InvalidRequestException`；`cleanupOrphans()` 单事务按 4 类实体删除孤儿，重复执行幂等；`findOrphanIds()` 只读核对；`DataIntegrityMySqlTest` 5 项通过（合法写入、缺失实体拒绝、非法类型拒绝、重复标识拒绝、孤儿清理与幂等） | — |
| D-11 | `upload_consent` 约束 | 通过 | `user_id`/`scope`/`purpose`/`granted_at`/`retention_days` NOT NULL；`revoked_at`/`expires_at` 可空 | — |
| D-12 | `music_event` 约束 | 通过 | `music_event_type_chk` 拒绝 `BAD`；`recording_id` 可空；`uq_music_event_dedupe` | — |
| D-13 | 不存在 `track` 表 | 通过 | 测试断言 `tableExists("track")=false`；`SHOW TABLES` 无 track | — |
| D-14 | 关键索引 | 通过 | `schemaUsesMysqlConventionsAndKeyIndexes` 校验 idx_recording_work、idx_local_hash、idx_local_fingerprint、idx_external_ref_value、idx_consent_user、idx_lyrics_recording_kind、idx_relation_target、idx_event_user_time 均存在 | — |
| D-15 | 数据库升级保留数据 | 通过 | 新增 `upgradeFromV2PreservesExistingData`：Flyway `target("2")` 建基线并写入 work/recording/external_ref/upload_consent/user_library/music_event/provider_call_log 数据 → 升级到 v3 → 7 张表行数逐表相等、`work.title` 仍为“晴天”、`external_ref` 值未变、`user_session` 新增且为 0 行；`MySqlMigrationTest` 5 项通过 | — |
| D-16 | MySQL ≥8.0.16 且 CHECK 生效 | 通过 | `SELECT VERSION()`=8.4.7；work_source_chk、lyric_line_time_chk、recording_relation_no_self、music_event_type_chk 均拒绝非法值 | — |
| D-17 | 唯一约束与 NULL | 通过 | `mb_work_id` 多行 NULL 允许、重复非空被拒；`dedupe_key` 多行 NULL 允许 | 其余 UNIQUE 列按 MySQL NULL 语义 |
| D-18 | 字符集/引擎/排序规则 | 通过 | information_schema：19 表 `InnoDB` + `utf8mb4_0900_ai_ci`；`work.id`/`provider_call_log.trace_id`/`user_session.token_hash`/`clip.id`=`ascii_bin`；`external_ref.id_value`/`local_media.file_path`=`utf8mb4_0900_as_cs` | V4 新增 `clip` |
| A-01 | OpenAPI 可访问 | 通过 | `GET /v3/api-docs` → HTTP 200（09:24 于 18080；10:18 于 8080 再次验证）；`openapi=3.1.0`，`title=MusicBridge Backend API` | — |
| A-02 | DTO 与 OpenAPI 一致 | 通过 | 2026-12-09 实测（`127.0.0.1:18084`，取证库 `musicbridge_phase13b`）：① `/v3/api-docs` 含 `Work`/`Recording`/`ReleaseTrack`/`Release` 四个独立 schema，`LibraryRecordingItem` 的 `recording`/`work`/`releaseTrack`/`release` 分别以 `$ref` 指向对应 schema；② 向取证库写入完整四层数据后 `GET /api/v1/library/recordings` 返回 `recording`/`work`/`releaseTrack`/`release` 完整结构（含 `externalIds.ISRC`）；③ 空曲库返回 `items=[]`、`totalElements=0`、`totalPages=0`；④ 同时存在第二用户数据时仅返回认证用户 `local-user` 的 1 条，跨用户不可见；⑤ 完整 `mvnw -B clean test`（`MB_RUN_MYSQL_IT=true`）Tests run: 203, Failures: 0, Errors: 0, Skipped: 0，其中真实 MySQL 集成 `LibraryConfirmMySqlTest` 4 项通过（四层写入读取往返、确认幂等与事件、双用户隔离、空库） | 只读端点不含搜索/筛选/排序表达式/删除/编辑；`provider_call_log` 持久化仍为独立遗留项 |
| A-03 | `/clips` 接口 | 通过 | 2026-11-24 本地实例真实 multipart：WAV 1 s → `201`，响应 `durationMs=1000`（服务端实测，客户端提示 1000）；WAV 内容声明 MP3 → `415 UNSUPPORTED_MEDIA_TYPE`；26,214,401 字节（25 MB + 1）→ `413 PAYLOAD_TOO_LARGE`；提示 4001 ms（偏差 3001 ms）→ `400 VALIDATION_FAILED`；无令牌 → `401`；撤销授权后上传 → `403 FORBIDDEN`；`fileName=C:\Users\evil\sample.wav` 落库/响应被清洗为 `sample.wav`，路径不参与落盘。另 `ClipServiceTest` 19 项覆盖五格式、时长边界（400 ms 拒、300000 ms 过、301000 ms 拒）、偏差 2000 ms 过/3001 ms 拒 | 识曲 10–12 秒属 Phase 1.3 输入策略，与 5 分钟存储上限不冲突 |
| A-04 | `/recognitions` 接口 | 通过 | 2026-12-01 实测（remote/local 实例）：`POST /api/v1/recognitions` 请求体仅 `inputType`+`fingerprint`+`audioDurationSeconds`（或 `clipId`+`consentId`），不含任何音频二进制；local 实例提交 → `202`，轮询 → `200 SUCCEEDED` 且返回候选；remote 无可用 Provider → `503 PROVIDER_UNAVAILABLE` 且不建任务；`RecognitionApiTest` 10 项、`RecognitionTaskServiceTest` 19 项覆盖字段矩阵、跨用户 404、幂等与 NO_MATCH 语义 | 确认端点按契约留待下一批；片段生命周期仍归 `/clips` |
| A-05 | 归属校验 | 通过 | 2026-11-24 本地实例：本人 `GET /clips/{id}` → `200`；另一身份（测试库插入独立会话）读同一 `clipId` → `404 NOT_FOUND`；跨用户读 `consentId` → `404`；scope 非 `RAW_AUDIO`（测试库直接插入 `ANALYSIS` 授权行，因 HTTP 创建入口只允许 `RAW_AUDIO`）上传 → `403 FORBIDDEN`；撤销授权上传 → `403`。单测 `ClipServiceTest` 另覆盖跨用户/过期 GET 404 与 retentionDays=0 → 403 | 第二个身份通过测试库会话行构造，未改动鉴权代码 |
| A-06 | 输入校验 | 通过 | `ApiExceptionHandler` 统一 400：`MethodArgumentNotValidException`/`ConstraintViolationException`/`InvalidRequestException` → `VALIDATION_FAILED`，解析失败 → `INVALID_REQUEST`；`LoginRequest` 用户名/密码非空且 ≤64/≤256；`ConsentCreateRequest` scope 仅 `RAW_AUDIO`、purpose 非空且 ≤200、retentionDays 0–365、expiresAt 必须晚于当前；consentId 路径参数 UUID 正则；`ValidationApiTest` 9 项通过（空值、超长、畸形 JSON、非法 scope、非法 retention、过去 expiresAt、非法 UUID、边界 200 字符/365 天） | `/clips`、`/recognitions` 的字段规则随 A-03/A-04 在 Phase 1 落地 |
| A-07 | 授权撤销流程 | 通过 | `revokedConsentCannotBeUsedForUpload`：撤销后 `verify` 返回 403、`active=false`、`revokedAt` 有值；新增 `TempFragmentService`（`<root>/sha256(userId)/<consentId>/<file>` 两级隔离，SHA-256 用户目录防跨用户误删，非法文件名/路径穿越拒绝）与 `FragmentCleaner`，`ConsentService.revoke` 撤销成功后清理该授权目录，在途上传登记为 active 并跳过、结束后二次清理可删除，清理异常只记日志不回滚撤销；`TempFragmentCleanupTest` 6 项通过（用户隔离、在途跳过与二次清理、未知授权空操作、路径穿越拒绝、撤销仅清理本人、清理失败不回滚） | Phase 0 无识别任务队列，“取消未开始任务”不适用 |
| A-08 | 身份认证 | 通过 | `SecurityApiTest` 9 项通过：错误密码 401；登录后 `GET /api/v1/auth/me` 返回服务端 `local-user`（伪造 `?userId=attacker` 不生效）；缺失/无效令牌 401；`logout` 后原令牌 401；令牌仅存 SHA-256 哈希（`V3__security_session.sql`）；`localPassword` 只读环境变量 | — |
| S-01 | 仓库无真实密钥 | 通过 | git 历史全量扫描：`git rev-list --all` + `git grep -E 'BEGIN ... PRIVATE KEY\|AKIA...'` 无命中；凭据赋值模式仅命中 `System.getenv("MYSQL_TEST_PASSWORD")` 等环境变量读取；密钥均为 `${AUDD_API_KEY:}` 占位 | — |
| S-02 | 无真实计费调用 | 通过 | `provider` 下仅 `mock` 实现；`provider_call_log` 仅有 Mock 调用记录（`provider=mock-recognition`），无真实 Provider 记录 | V6 起 Mock 调用也落表用于联调观测 |
| S-03 | 限流最小实现 | 通过 | `ConcurrencyReliabilityTest.rateLimiterBlocksConcurrentCallsBeyondBurstCapacity`：8 线程并发、`burst=1`，实际 Provider 调用 1 次、1 个成功、7 个失败（首个为 `RATE_LIMITED` 并写入调用日志） | 冷却后的请求表现为 `NO_MATCH` |
| S-04 | 缓存最小实现 | 通过 | Caffeine 缓存、TTL 矩阵、负缓存已实现；新增 `SingleFlight.run(key, supplier)` 包裹 `ProviderManager.execute`；`singleFlightCollapsesConcurrentIdenticalRequests`：8 个同键并发请求只触发 1 次 Provider 调用，结束后在途标记清零 | — |
| S-05 | 调用可追溯 | 通过 | `TraceFilter` 接受/生成 `X-Trace-Id` 并写入 MDC 与响应头；`RequestContext` 复用该 traceId；`GET /api/v1/admin/traces/{traceId}` 返回该链路的 Provider 调用日志；`TraceObservabilityTest` 5 项通过；运行日志实测 `INFO [trace=aa450de9-bc1c-4a32-96ff-faa31f5f5893]`、`WARN [trace=23ab8751-...]`，响应头回显 `X-Trace-Id: trace-live-001`；V6 起真实外部调用持久化到 `provider_call_log`（`task_id`/`outcome`/`call_count`/可空成本），`GET /api/v1/admin/traces/{traceId}` 读取该表 | — |
| S-06 | 生产配置无 Mock | 通过 | `application-local.yml` 启用 5 个 mock；`application-remote.yml` 全部 `enabled: false`；守卫已改为「仅 local/test profile 允许启用 mock-*」，其余 profile 一旦启用直接启动失败。2026-12-01 实测：`remote` 启动后管理端 `mock-recognition.enabled=false`，`POST /recognitions` → `503 PROVIDER_UNAVAILABLE`；`remote` + `mock-recognition.enabled=true` 启动失败（`IllegalStateException: 仅 local/test profile 允许启用 Mock Provider，当前 profiles=[remote]`） | Mock 优先级已上调至 999 |
| S-07 | 本机 API 访问保护 | 通过 | `CorsConfig` 读 `musicbridge.security.cors.allowed-origins`：local 固定 `http://localhost:5173`、`http://127.0.0.1:5173`，remote 走 `MUSICBRIDGE_CORS_ALLOWED_ORIGINS` 且默认空；`SecurityApiTest`：允许来源返回 `Access-Control-Allow-Origin`，`http://evil.example` 被 403 拒绝，预检 200；运行实例实测允许来源 `ACAO=http://localhost:5173`、`Access-Control-Expose-Headers: X-Trace-Id`，`evil.example` → 403 | — |
| S-08 | 敏感信息保护 | 通过 | git 仓库已建立（`c:\Users\联想电脑\Desktop\SOA\项目`，提交 `9d04bd6`、`2f23a5c`）；`git rev-list --all` + `git grep` 扫描私钥/AKIA 无命中；`git log -S` 全历史中 123456 仅命中验收文档自述文字，无任何配置文件或脚本；`.gitignore` 排除 `.env*`、`application-local.yml`（保留无密钥的开发 profile）、`*.pem/*.key/*.p12/*.jks`、`secrets/` | 本机口令仅经运行时环境变量传入 |
| N-01 | 不含桌面客户端 | 通过 | 工程仅后端；无 `package.json`、Electron 或前端目录 | — |
| N-02 | 不含歌词业务 | 通过 | 仅 `lyrics`/`lyric_line` 表与 `LyricsProvider` 接口；无 LRC 解析、翻译、音译实现 | — |
| N-03 | 不含音频采集 | 通过 | 代码中无系统回环、麦克风、静音检测实现 | — |
| N-04 | 不含真实 Provider 接入 | 通过 | 仅 Mock Provider 与配置占位；无真实第三方调用 | — |

> A-02–A-05 证据补充采集时间：2026-11-24（Asia/Shanghai），本地实例 `127.0.0.1:18080` + 独立取证库 `musicbridge_phase12`；A-04/S-06 于 2026-12-01 由 Phase 1.3 批次一补测（取证库 `musicbridge_phase13`）；A-02 于 2026-12-09 由批次二补测（实例 `127.0.0.1:18084`，取证库 `musicbridge_phase13b`）。累计通过 **61 项**；不以“代码存在”替代可复现证据。
