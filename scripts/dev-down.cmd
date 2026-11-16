@echo off
rem ============================================================
rem  P7-T01 - one-command shutdown (Windows entry point)
rem
rem  Same as: bash scripts/dev-down.sh %*
rem  Args   : --keep-docker (stop apps only)
rem ============================================================
setlocal
call "%~dp0_bash.cmd" "%~dp0dev-down.sh" %*
exit /b %ERRORLEVEL%
