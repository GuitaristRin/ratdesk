@echo off
setlocal
cd /d "%~dp0"
if not exist "native\publish\RatDesk.exe" (
    echo Please build the native application: npm run desktop:build
    pause
    exit /b 1
)
start "" "native\publish\RatDesk.exe"
