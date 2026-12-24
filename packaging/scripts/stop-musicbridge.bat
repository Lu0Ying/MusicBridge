@echo off
chcp 65001 >nul
setlocal
set "APP_DATA=%APPDATA%\MusicBridge"
set "PID_FILE=%APP_DATA%\backend.pid"
set "MB_PKG_ROOT=%~dp0.."

taskkill /IM MusicBridge.exe /T /F >nul 2>nul

if exist "%PID_FILE%" (
  powershell -NoProfile -Command "$ErrorActionPreference='SilentlyContinue'; $rec = Get-Content -Raw -LiteralPath (Join-Path $env:APPDATA 'MusicBridge\backend.pid') | ConvertFrom-Json; if ($rec -and $rec.pid) { $p = Get-CimInstance Win32_Process -Filter ('ProcessId=' + [int]$rec.pid); if ($p) { $cl = [string]$p.CommandLine; $tokenOk = (-not $rec.instanceToken) -or $cl.ToLower().Contains(([string]$rec.instanceToken).ToLower()); $markerOk = $cl.ToLower().Contains('musicbridge-backend'); if ($tokenOk -and $markerOk) { taskkill /PID $p.ProcessId /T /F | Out-Null; Write-Output ('killed pid=' + $p.ProcessId) } else { Write-Output ('skip pid=' + $p.ProcessId + ' (not this instance)') } } }" 2>nul
  del /F /Q "%PID_FILE%" >nul 2>nul
)

rem 兜底清理：仅匹配当前安装目录 backend 下的后端 jar，避免误杀其他目录的 MusicBridge 实例或其他 java
powershell -NoProfile -Command "$ErrorActionPreference='SilentlyContinue'; $backendDir = [IO.Path]::GetFullPath((Join-Path $env:MB_PKG_ROOT 'backend')); Get-CimInstance Win32_Process -Filter 'Name=''java.exe''' | Where-Object { $_.CommandLine -and $_.CommandLine.ToLower().Contains($backendDir.ToLower()) } | ForEach-Object { taskkill /PID $_.ProcessId /T /F | Out-Null; Write-Output ('killed pid=' + $_.ProcessId) }" 2>nul

echo 已停止 MusicBridge 界面与其启动的后端进程（若已退出则忽略）。
