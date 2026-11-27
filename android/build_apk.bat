@echo off
rem RatDesk Android build script
rem Builds from an ASCII-only path (AGP rejects non-ASCII project paths on Windows),
rem then copies the APK back next to this script.
setlocal
set ROOT=%LOCALAPPDATA%\Temp\rdroid
set JAVA_HOME=%ROOT%\jdk-extract\jdk-17.0.2
set ANDROID_HOME=%ROOT%\android-sdk
set PATH=%JAVA_HOME%\bin;%ROOT%\gradle-8.9\bin;%PATH%
set BUILDDIR=C:\rd-build\ratdesk-android

if exist %BUILDDIR% rmdir /s /q %BUILDDIR%
mkdir %BUILDDIR%
xcopy /e /i /q "%~dp0*" %BUILDDIR%\ >nul
if exist %BUILDDIR%\app\build rmdir /s /q %BUILDDIR%\app\build
if exist %BUILDDIR%\protocol\build rmdir /s /q %BUILDDIR%\protocol\build

cd /d %BUILDDIR%
call gradle.bat --no-daemon :app:assembleDebug
if errorlevel 1 (
  echo BUILD FAILED
  exit /b 1
)
copy /y %BUILDDIR%\app\build\outputs\apk\debug\app-debug.apk "%~dp0ratdesk-android-debug.apk" >nul
echo APK: %~dp0ratdesk-android-debug.apk
endlocal
