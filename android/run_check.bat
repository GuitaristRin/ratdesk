@echo off
rem Run the JVM protocol self-test against a live ratdesk server
setlocal
set ROOT=%LOCALAPPDATA%\Temp\rdroid
set JAVA_HOME=%ROOT%\jdk-extract\jdk-17.0.2
set PATH=%JAVA_HOME%\bin;%ROOT%\gradle-8.9\bin;%PATH%
set BUILDDIR=C:\rd-build\ratdesk-android
if not exist %BUILDDIR% (
  mkdir %BUILDDIR%
  xcopy /e /i /q "%~dp0*" %BUILDDIR%\ >nul
)
cd /d %BUILDDIR%
call gradle.bat --no-daemon :protocol:run --args="%*"
endlocal
