@echo off
setlocal
cd /d "%~dp0"
if not exist slidebranch.json copy /y tools\slidebranch.example.json slidebranch.json >nul
if not exist target\slidebranch.jar goto build
if exist target\slidebranch-cloud.jar goto run
:build
call mvn package
if errorlevel 1 goto failure
:run
python -X utf8 tools\local_mysql.py up
if errorlevel 1 goto failure
exit /b 0
:failure
pause
exit /b 1
