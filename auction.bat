@echo off
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0auction.ps1" %*
exit /b %errorlevel%
