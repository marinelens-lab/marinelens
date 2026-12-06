@echo off
setlocal

set "launcher=%~dp0runtime\Start-MarineLens.ps1"
if not exist "%launcher%" goto wsl

powershell.exe -NoLogo -NoProfile -ExecutionPolicy RemoteSigned -File "%launcher%"
if errorlevel 1 exit /b %errorlevel%

echo MarineLens: http://localhost:5173
exit /b 0

:wsl
where.exe wsl.exe >nul 2>nul
if errorlevel 1 (
    echo See README.md for the WSL environment setup.
    exit /b 1
)
wsl.exe --cd "%~dp0." --exec bash scripts/start_local.sh
exit /b %errorlevel%
