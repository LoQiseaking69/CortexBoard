@echo off
rem Double-click or run from a terminal to build the CortexBoard APK on Windows.
rem Passes options through, e.g.  build.cmd -AcceptLicenses -BundleModel -Install
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0build.ps1" %*
set RC=%ERRORLEVEL%
if "%~1"=="" pause
exit /b %RC%
