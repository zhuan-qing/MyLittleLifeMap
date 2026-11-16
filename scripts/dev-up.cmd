@echo off
rem ============================================================
rem  P7-T01 - one-command startup (Windows entry point)
rem
rem  Same as: bash scripts/dev-up.sh %*
rem  Args   : --build / --no-frontend
rem  Stop   : scripts\dev-down.cmd
rem ============================================================
setlocal
call "%~dp0_bash.cmd" "%~dp0dev-up.sh" %*
exit /b %ERRORLEVEL%
