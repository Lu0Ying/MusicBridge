# Phase 1.4 收尾：演示环境桌面端端到端验证（2026-12-09）

> 环境：演示库 `musicbridge_phase15`、后端 `127.0.0.1:18085`、Mock Provider。
> 旧库 `musicbridge`（含历史 Mock《晴天》，`recordingId=44c57fd8-edf0-4f0f-913c-f80abe1f144f`）全程只读，未修改、未删除。
> 凭据与令牌：测试口令仅由脚本在进程内读取；Bearer 令牌只存在于主进程内存；本文件与截图、提交均不含密码、令牌或本机绝对路径。

## 一、环境准备与隔离

| 项 | 结果 |
| --- | --- |
| 演示库 | `musicbridge_phase15`（Flyway V1–V6） |
| 演示后端 | 外部启动，`/health` 200、`/ready` 200，`managedByApp=false` |
| 登录 | `local` / `local-user` 成功 |
| 旧库 | 验证前后 `recording=1`、`user_library=1`，事件计数不变 |

说明：开始验证时发现演示库已被前序会话写入 1 条 Mock 曲库记录与 2 个任务。为满足「初始曲库为空」，按 `DEMO_ENV.md` 第 5 节仅对 `musicbridge_phase15` 执行 `DROP/CREATE` 重置，Flyway 自动重建；未触碰 `musicbridge`。

## 二、逐项验证结果

| # | 验证项 | 结果 | 证据 |
| --- | --- | --- | --- |
| 1 | 后端就绪检查与登录 | `state=UP`，登录成功 `userId=local-user` | `window-manual-2026-12-09T04-18-32-729Z.png` |
| 2 | 选择音频、本地预检 | 文件 `mb-demo-tone.wav`，WAV，264644 字节，容器时长 3000 ms，预检通过 | `window-manual-2026-12-09T04-20-13-414Z.png` |
| 2 | 创建授权、上传片段 | 授权 `4309d1ca-5fb6-47d0-8368-a4f4b4fd22c1`（RAW_AUDIO，保留 1 天）；clip `021f12c2-8c86-4bdf-a51a-7f64d9f1db8d`，服务端时长 3000 ms，`STORED` | `window-manual-2026-12-09T04-20-19-167Z.png`、`window-manual-2026-12-09T04-21-10-763Z.png` |
| 3 | 提交识曲、有界轮询 | `recognitionId=3a3da157-6378-4417-994d-b7445fd1a11b`，轮询至 `SUCCEEDED` | `window-manual-2026-12-09T04-21-23-955Z.png` |
| 4 | 候选展示 | 红色 `MOCK 示例` 徽标存在；「示例数据，非真实识别」提示存在；`providerId=mock-recognition` | 同上 |
| 5 | 确认按钮禁用 | 按钮文案「Mock 结果禁止入库」，`disabled=true` | 同上 |
| 6 | 曲库来自演示库 | 显示「共 0 条 · 第 1 / 1 页 · 曲库为空：后端返回空列表（未在前端构造演示数据）」 | `window-manual-2026-12-09T04-21-29-738Z.png` |
| 7 | 关闭重开后凭任务 ID 恢复 | 重开后任务 ID 仍为 `3a3da157-6378-4417-994d-b7445fd1a11b`，展示 `SUCCEEDED` 与 Mock 标记 | `window-manual-2026-12-09T04-22-01-751Z.png` |
| 8 | 断开后端门禁 | `state=DOWN`；提交识曲、查询已有任务均 `disabled=true`；显示「后端未连接…以下是断开前的查询结果」；真实请求返回 `CONNECTION_REFUSED` | `window-manual-2026-12-09T04-22-22-730Z.png` |
| 8 | 恢复后继续查询 | 后端恢复 `UP` 后点击「查询已有任务」成功，Mock 禁止入库仍生效 | `window-manual-2026-12-09T04-23-29-751Z.png` |

## 三、数据库只读复核

### 演示库 `musicbridge_phase15`（验证后）

| 指标 | 值 |
| --- | --- |
| `recording` | 0 |
| `user_library` | 0 |
| `recognition_task` | 1（`3a3da157…`，`SUCCEEDED`，`mock-recognition`） |
| `recognition_candidate` | 1（`b288716c…`，晴天，`recording_id=NULL`） |
| `music_event` | 仅 `RECOGNIZED × 1`，无 `ADDED_TO_LIBRARY` / `CONFIRMED` |

### 旧库 `musicbridge`（只读核查）

| 指标 | 值 |
| --- | --- |
| `recording` | 1 |
| `user_library` | 1 |
| 事件 | `RECOGNIZED`、`ADDED_TO_LIBRARY`、`CONFIRMED` 各保持原状 |

## 四、已知限制（按要求明确说明）

**确认入库这一步在 Mock 下按设计被禁止，因此桌面端没有走通「确认并加入曲库」的界面路径。** 这是 Mock 防污染的预期行为，不是缺陷掩盖；本次未绕过禁用按钮，也未直接调用确认端点。演示库曲库保持为空。

另：本环境未接入真实 Provider（未使用任何真实 API Key、未注册、未付费），因此「真实 Provider 确认入库」未经真实验证；相关逻辑仅有策略层与代码路径测试（`npm test` 第 6 项）。

## 五、构建与测试

- `npm run typecheck`：通过
- `npm run build`：通过（Vite 32 modules，dist 生成）
- `npm test`：**7 / 7 通过**
  1. 后端未启动时：选择/预检可用，上传与识曲等操作不可用
  2. 后端就绪时：原有上传与识曲闭环门禁放行
  3. 操作期间后端断开：已有任务标记为陈旧，不显示为当前成功
  4. Mock 候选识别：`providerId` 前缀判定为 Mock
  5. Mock 候选禁止确认入库
  6. 真实 Provider 候选不受 Mock 限制
  7. 网络恢复后可以重新查询已有任务

## 六、清理

- 验证结束后将桌面端 API Base URL 恢复为 `http://127.0.0.1:18080`，并清除演示任务的本机最近任务记录。
- 已停止桌面端与 18085 演示后端进程。
