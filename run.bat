@echo off
cd /d "%~dp0"
javac -encoding UTF-8 -d out Monitor.java || goto :fail
start "" javaw -cp "out;lib\*" Monitor
exit /b 0
:fail
pause
