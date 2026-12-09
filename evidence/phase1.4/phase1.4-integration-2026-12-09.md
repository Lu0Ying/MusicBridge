# Phase 1.4 桌面端识曲闭环联调与取证（2026-12-09）

> 范围：使用本机测试账号 `local` 与本机后端 `127.0.0.1:18080` 完成识曲闭环联调、Mock 防污染核查与断开/恢复门禁验证。
> 凭据与令牌处理：测试密码仅由脚本在进程内读取；Bearer 令牌只存在于进程内存；本文件与截图、提交均不含密码、令牌或本机绝对路径。
> 曲库操作：全程只读核查，未删除、修改或清空任何既有记录。

## 一、环境与结果概览

| 项目 | 结果 |
| --- | --- |
| 后端 | 本机 `local` profile，`/health` 200、`/ready` 200 |
| 测试账号 | `local-user`（登录成功，令牌未落盘） |
| 自动化测试 | 7 / 7 通过 |
| 类型检查 / 构建 | 通过（`tsc --noEmit`、`tsc -p tsconfig.electron.json`、`vite build`） |
| 曲库记录数 | 联调前后均为 1 条（无新增污染） |
| 真实 Provider | 未配置、未接入，相关结论标注为「未经真实 Provider 验证」 |

## 二、真实 API 响应（脱敏摘要）

| 步骤 | 结果 |
| --- | --- |
| `GET /ready` | 200 `{"status":"UP"}` |
| `POST /api/v1/auth/login` | 200，`userId=local-user` |
| `POST /api/v1/consents` | 201，`scope=RAW_AUDIO`，`active=true` |
| `POST /api/v1/clips` | 201，`format=WAV`，`durationMs=3000`，`sizeBytes=264644`，`status=STORED` |
| `POST /api/v1/recognitions` | 202，`status=PENDING`，`deduplicated=false`，`pollAfterMs=1000` |
| `GET /api/v1/recognitions/{id}` | 200，`status=SUCCEEDED`，`providerId=mock-recognition`，候选 1 条（晴天 / 周杰伦 / 叶惠美 / 269000ms / 0.92） |
| `GET /api/v1/library/recordings?page=0&size=20` | 200，`total=1`，仅既有「晴天」记录 |

识别任务 `recognitionId=04029b6c-c983-4f78-9249-c7626ca67bcc` 的候选 `candidateId=1dd03907-ebf7-498c-8edb-45e170f0bf0b` **未调用确认端点**，`recognition_candidate.recording_id` 为 `NULL`。

## 三、既有 Mock《晴天》污染核查（只读）

截图联调前，`musicbridge` 库中已存在一条由 Mock 结果确认入库的记录：

| 证据项 | 值 |
| --- | --- |
| `recognition_task.id` | `237caa96-8cd8-40f7-867c-43d7c9bd61db` |
| 任务所属用户 | `local-user` |
| 任务状态 / Provider | `SUCCEEDED` / `mock-recognition` |
| `recognition_candidate.id` | `6f0f72a4-7d54-4170-ac6d-9906ad04efc6` |
| `recording.id` | `44c57fd8-edf0-4f0f-913c-f80abe1f144f` |
| `recording.source_provider` | `LOCAL`（确认入库时写入的本地载体） |
| `recording.source_record_id` | `6f0f72a4-7d54-4170-ac6d-9906ad04efc6`（即候选 ID） |
| `work.id` | `9123c615-7e12-428f-b0f4-d719830c2ab9`（`is_local_placeholder=1`，标题「晴天」） |
| `user_library.id` | `7f591ef3-9179-4df8-be7c-0fc2213cf5e3` |
| `user_library.user_id` | `local-user` |
| 加入时间 | `2026-12-09 11:02:02.695` |
| `external_ref` | `MBID=mock-mbid-0001`、`ISRC=MOCK-ISRC-0001`，`source_provider=mock-recognition` |
| `music_event` | `RECOGNIZED`（11:00:57）、`ADDED_TO_LIBRARY`/`CONFIRMED`（11:02:02），payload 中 `providerId=mock-recognition` |

结论：该《晴天》确属既有 Mock 识别结果确认入库，归属 `local-user`；Provider 链路来源为 `mock-recognition`（`recording.source_provider=LOCAL` 是入库载体字段，非识别来源）。按要求**未删除该记录**。

## 四、联调后复核（只读）

| 指标 | 值 |
| --- | --- |
| `recording` 行数 | 1 |
| `user_library` 行数 | 1 |
| `recognition_task` 行数 | 2（新增任务未确认） |
| 新增事件的 `ADDED_TO_LIBRARY` / `CONFIRMED` | 仍各 1 条，未新增 |
| 新任务候选 `recording_id` | `NULL` |

## 五、桌面端门禁与 Mock 标识（CDP 实测）

| 场景 | 实测结果 | 截图 |
| --- | --- | --- |
| 后端就绪（外部启动） | `state=UP`，识曲区无离线提示，曲库显示 1 条「晴天」 | `window-manual-2026-12-09T03-27-01-118Z.png`、`window-manual-2026-12-09T03-27-05-778Z.png` |
| Mock 任务恢复展示 | 候选标题徽标 `MOCK 示例`；提示「示例数据，非真实识别」；`providerId=mock-recognition`；确认按钮文案「Mock 结果禁止入库」且 `disabled=true` | `window-manual-2026-12-09T03-27-11-577Z.png` |
| 后端断开 | `state=DOWN`；提交识曲、查询已有任务、三个输入框均 `disabled=true`；显示「后端未连接…已停用」与「以下是断开前的查询结果」；曲库显示「曲库加载已停用」 | `window-manual-2026-12-09T03-27-36-452Z.png` |
| 断开时真实请求 | `getRecognition`、`listLibrary` 均返回 `CONNECTION_REFUSED`，无虚假成功 | 同上 |
| 恢复连接 | 应用内启动后端后 `state=UP`、`managedByApp=true`；凭任务 ID 重新查询成功（SUCCEEDED）；刷新曲库成功；Mock 确认仍禁用 | `window-manual-2026-12-09T03-31-36-730Z.png` |

## 六、真实验证 / Mock 验证 / 未验证

### 已实测

- 登录、创建授权、上传 WAV、提交识曲、轮询至 `SUCCEEDED`、查询任务、查询曲库（真实本机 API）。
- Mock 候选在界面上有醒目 `MOCK 示例` 徽标与「示例数据，非真实识别」说明。
- Mock 结果确认按钮默认禁用（策略层 + 界面实测）。
- 后端断开时依赖后端的入口禁用、真实请求返回网络错误、旧任务明确标记为断开前结果。
- 恢复连接后凭任务 ID 重试查询、刷新曲库均成功，任务记录未被破坏。
- 联调未新增曲库记录。

### Mock 链路验证

- 识曲结果来自 `mock-recognition`，固定样本「晴天」，与音频内容无关。

### 未验证（明确说明）

1. **真实 Provider 不受限**：本环境未配置任何真实 Provider（`audd`/`acoustid` 等均为 disabled），仅完成策略层与代码路径验证（测试 6），**未经真实 Provider 验证**，不声称真实链路已通过。
2. **重复确认幂等**：需调用确认端点写入/复用曲库记录，超出本次「曲库只读核查」授权，未重复执行；该项沿用 Phase 1.3 的 A-02 实测记录。
3. **请求进行中断开**：未精确制造「请求在途瞬间断开」的时序，仅在断开状态发起真实请求验证错误返回；轮询期间断开的停止逻辑由策略测试 3 覆盖。

## 七、备注

- 应用内「启动本机后端」在本次环境中因构建产物被外部清理后需重新编译，首次就绪耗时约 3–4 分钟；属环境因素，非产品缺陷。
- 本次未修改任何业务代码；仅新增本报告与联调截图。
