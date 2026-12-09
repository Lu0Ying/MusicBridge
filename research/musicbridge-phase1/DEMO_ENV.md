# 演示/联调测试环境（Phase 1.5）

> 目的：为后续真实 Provider 联调和课程演示提供一套**初始曲库为空、与历史数据物理隔离**的环境。
> 历史数据保留在原库 `musicbridge`（含 `recordingId=44c57fd8-edf0-4f0f-913c-f80abe1f144f` 的 Mock《晴天》），本环境不对其做任何写操作。

## 1. 隔离方式

当前认证模型是**单机单账号**：账号与 `userId` 来自环境变量（见 `musicbridge.security.*`），没有注册/多用户体系。因此隔离不靠账号，而靠**独立数据库实例/库名**：

| 项 | 历史环境 | 演示环境 |
| --- | --- | --- |
| 数据库 | `musicbridge` | `musicbridge_phase15` |
| 默认端口 | `18080` | `18085` |
| 曲库初始状态 | 保留既有数据（只读） | 空 |
| 账号来源 | `MUSICBRIDGE_LOCAL_*` 环境变量 | 同左，可独立设置 |

两套数据位于不同 schema，互不可见；演示环境中的回收、清空、重建均不影响历史库。

## 2. 创建数据库

```sql
CREATE DATABASE IF NOT EXISTS musicbridge_phase15
  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
```

表结构由 Flyway 在应用启动时自动迁移到最新版本（V1–V5），无需手工建表。

## 3. 启动

在 `musicbridge-backend` 目录执行（PowerShell；口令只从环境变量读取，不写入仓库）：

```powershell
$env:MYSQL_URL='jdbc:mysql://127.0.0.1:3306/musicbridge_phase15?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true'
$env:MYSQL_USER='<数据库用户>'
$env:MYSQL_PASSWORD='<数据库口令>'
$env:MUSICBRIDGE_LOCAL_PASSWORD='<演示登录口令>'
$env:MB_SERVER_PORT='18085'
$env:MB_PROFILE='local'

.\mvnw.cmd -B -DskipTests package
java -jar .\target\musicbridge-backend-0.1.0-SNAPSHOT.jar
```

- `MUSICBRIDGE_LOCAL_USER_ID` 默认 `local-user`、`MUSICBRIDGE_LOCAL_USERNAME` 默认 `local`，可按需覆盖；不同数据库下同名账号的数据互不相通。
- 演示环境默认启用 Mock Provider（`mock-recognition`），真实 Provider 下一批单独接入。
- 服务仅监听 `127.0.0.1`，端口由 `MB_SERVER_PORT` 指定。

## 4. 验证

```powershell
$login = Invoke-RestMethod -Uri 'http://127.0.0.1:18085/api/v1/auth/login' -Method Post `
  -ContentType 'application/json' -Body '{"username":"local","password":"<演示登录口令>"}'
$headers = @{ Authorization = "Bearer $($login.token)" }
Invoke-RestMethod -Uri 'http://127.0.0.1:18085/api/v1/library/recordings' -Headers $headers
```

首次启动应返回 `items: []`、`totalElements: 0`、`totalPages: 0`。

## 5. 演示环境重置（可选，仅限本库）

仅在明确需要清空演示数据时执行，**禁止对 `musicbridge` 执行**：

```sql
DROP DATABASE musicbridge_phase15;
CREATE DATABASE musicbridge_phase15
  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
```

重启应用后 Flyway 会重新建表，曲库回到空状态。
