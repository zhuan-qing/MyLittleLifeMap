@echo off
rem ============================================================
rem  P7-T04 - register the nightly backup in Windows Task Scheduler
rem  (daily 03:00). No admin rights needed for the current user.
rem
rem  Usage:
rem    scripts\install-backup-task.cmd            create or overwrite
rem    scripts\install-backup-task.cmd /run       create, then run once
rem    scripts\install-backup-task.cmd /delete    remove the task
rem
rem  Why a .cmd wrapper instead of pointing the task at backup.sh:
rem  Task Scheduler only runs Windows executables; a .sh needs Git Bash.
rem  backup.cmd already locates bash and redirects output to
rem  logs\backup.log, so the task action stays a plain path.
rem
rem  The task runs "only when the user is logged on" (schtasks default),
rem  which is fine for a home desktop. To also catch a missed 03:00 run:
rem  Task Scheduler -> this task -> Properties -> Settings/Conditions ->
rem  tick "Run task as soon as possible after a scheduled start is
rem  missed" and "Wake the computer to run this task".
rem ============================================================
setlocal
set "TASK=LifeMap Backup"
set "TARGET=%~dp0backup.cmd"

if /i "%~1"=="/delete" goto :delete

echo [1/2] register task "%TASK%": daily 03:00
schtasks /Create /TN "%TASK%" /TR "\"%TARGET%\"" /SC DAILY /ST 03:00 /F
if errorlevel 1 (
  echo [FAIL] registration failed. If access is denied, rerun from an elevated prompt.
  exit /b 1
)

echo.
echo [2/2] task definition:
schtasks /Query /TN "%TASK%" /FO LIST | findstr /i "TaskName Next Run Status"

if /i "%~1"=="/run" (
  echo.
  echo [extra] run once to verify the exit code
  schtasks /Run /TN "%TASK%"
  echo         backup takes about 10s; then check the last result, 0x0 means OK:
  echo         schtasks /Query /TN "%TASK%" /V /FO LIST ^| findstr /i "Last Result"
)
exit /b 0

:delete
echo delete task "%TASK%"
schtasks /Delete /TN "%TASK%" /F
exit /b %ERRORLEVEL%
