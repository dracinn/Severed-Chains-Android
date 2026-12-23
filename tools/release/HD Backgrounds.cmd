@echo off
setlocal
"%SystemRoot%\System32\WindowsPowerShell\v1.0\powershell.exe" -NoProfile -STA -ExecutionPolicy Bypass -File "%~dp0..\Release-Manager.ps1" -Action Backgrounds
if errorlevel 1 (
  pause
  exit /b 1
)
exit /b 0
