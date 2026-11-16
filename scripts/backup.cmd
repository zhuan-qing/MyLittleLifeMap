@echo off
rem ============================================================
rem  P7-T02 / T04 - backup (Windows entry point, also what Task
rem  Scheduler calls every day at 03:00)
rem
rem  Same as: bash scripts/backup.sh %*
rem  Args   : --no-mirror
rem
rem  Task Scheduler has no console, so everything is appended to
rem  logs\backup.log; backup.sh writes its own dated copy under
rem  D:\lifemap-backup\logs\ as well.
rem ============================================================
setlocal
set "REPO=%~dp0.."
if not exist "%REPO%\logs" mkdir "%REPO%\logs"
call "%~dp0_bash.cmd" "%~dp0backup.sh" %* >> "%REPO%\logs\backup.log" 2>&1
exit /b %ERRORLEVEL%
