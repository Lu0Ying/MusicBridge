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

echo 已停止 MusicBridge 界面与其启动的后端进程（若已退出则忽略）。
