-- MusicBridge 首次部署 MySQL 8.4 初始化脚本（请在 mysql 客户端以管理员执行）
-- 请先把下面的密码改成与 %APPDATA%\MusicBridge\backend.env.json 中 MYSQL_PASSWORD 一致的值。
CREATE DATABASE IF NOT EXISTS musicbridge
  CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE USER IF NOT EXISTS 'musicbridge'@'127.0.0.1' IDENTIFIED BY 'change-this-password';
GRANT ALL PRIVILEGES ON musicbridge.* TO 'musicbridge'@'127.0.0.1';
FLUSH PRIVILEGES;

-- 表结构由后端启动时 Flyway 自动迁移（V1–V12），无需手工建表。
