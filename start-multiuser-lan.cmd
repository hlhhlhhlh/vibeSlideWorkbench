@echo off
setlocal DisableDelayedExpansion
cd /d "%~dp0"
if not exist "target\slidebranch.jar" (
    echo Build target\slidebranch.jar before starting SlideBranch.
    pause
    exit /b 1
)
set "SLIDEBRANCH_JAVA=java"
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" set "SLIDEBRANCH_JAVA=%JAVA_HOME%\bin\java.exe"
if exist "D:\java\bin\java.exe" set "SLIDEBRANCH_JAVA=D:\java\bin\java.exe"
set "SLIDEBRANCH_BIND="
if not "%~1"=="" set "SLIDEBRANCH_BIND=%~1"
if not defined SLIDEBRANCH_BIND (
    ipconfig | findstr /i "IPv4"
    set /p "SLIDEBRANCH_BIND=Enter the host computer's Wi-Fi or Ethernet IPv4 address: "
)
if not defined SLIDEBRANCH_BIND exit /b 1
set "SLIDEBRANCH_DATA=%CD%\data"
set "SLIDEBRANCH_PORT=8080"
"%SLIDEBRANCH_JAVA%" -cp "target\slidebranch.jar" studio.slidebranch.DesktopLauncher
if errorlevel 1 pause
