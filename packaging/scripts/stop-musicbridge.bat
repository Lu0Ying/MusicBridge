@echo off
chcp 65001 >nul
setlocal
set "APP_DATA=%APPDATA%\MusicBridge"
set "PID_FILE=%APP_DATA%\backend.pid"

taskkill /IM MusicBridge.exe /T /F >nul 2>nul

if exist "%PID_FILE%" (
  for /f "usebackq delims=" %%p in (`powershell -NoProfile -Command "(Get-Content '%PID_FILE%' -Raw | ConvertFrom-Json).pid" 2^>nul`) do (
    if not "%%p"=="" taskkill /PID %%p /T /F >nul 2>nul
  )
  del /F /Q "%PID_FILE%" >nul 2>nul
)

rem 兜底清理：PID 文件缺失或已失效时，按命令行特征精确匹配后端进程（只认 musicbridge-backend 的 jar，避免误杀其他 java）
powershell -NoProfile -Command "Get-CimInstance Win32_Process -Filter 'Name=''java.exe''' | Where-Object { $_.CommandLine -like '*musicbridge-backend*.jar*' } | ForEach-Object { taskkill /PID $_.ProcessId /T /F | Out-Null; Write-Output ('killed pid=' + $_.ProcessId) }" 2>nul

echo 已停止 MusicBridge 界面与其启动的后端进程（若已退出则忽略）。
