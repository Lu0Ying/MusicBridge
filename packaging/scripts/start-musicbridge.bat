@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0.."

set "APP_DATA=%APPDATA%\MusicBridge"
set "ENV_FILE=%APP_DATA%\backend.env.json"

where java >nul 2>nul
if errorlevel 1 (
  echo [错误] 未检测到 Java。请安装 Java 21（JRE 或 JDK）并加入 PATH 后重试。
  pause
  exit /b 1
)
for /f "tokens=3" %%g in ('java -version 2^>^&1 ^| findstr /i "version"') do set "JAVA_VER=%%~g"
for /f "tokens=1 delims=." %%a in ("%JAVA_VER%") do set "JAVA_MAJOR=%%a"
if not defined JAVA_MAJOR set "JAVA_MAJOR=0"
if %JAVA_MAJOR% LSS 21 (
  echo [错误] 检测到 Java %JAVA_VER%，MusicBridge 需要 Java 21 或更高版本。
  pause
  exit /b 1
)

if not exist "%APP_DATA%" mkdir "%APP_DATA%"
if not exist "%ENV_FILE%" (
  copy /Y "config\backend.env.example.json" "%ENV_FILE%" >nul
  echo [首次启动] 已创建配置模板：
  echo   %ENV_FILE%
  echo 请编辑该文件，至少填写 MYSQL_PASSWORD 与 MUSICBRIDGE_LOCAL_PASSWORD，
  echo 并按 config\backend.env.example.json 注释准备 MySQL 8.4 数据库（可执行 scripts\init-mysql.sql）。
  echo 保存后重新运行 start-musicbridge.bat。
  pause
  exit /b 0
)

if not exist "%~dp0..\MusicBridge.exe" (
  echo [错误] 当前目录缺少 MusicBridge.exe，请确认已完整解压压缩包。
  pause
  exit /b 1
)

start "" "%~dp0..\MusicBridge.exe"
echo MusicBridge 正在启动；后端会在桌面端自动启动，就绪后可在工作台登录。
echo 如需关闭，请使用 scripts\stop-musicbridge.bat 或从托盘退出。
