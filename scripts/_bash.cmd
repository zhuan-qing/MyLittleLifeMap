@echo off
rem ============================================================
rem  Bridge between *.cmd and *.sh: locate Git Bash, pass args through.
rem
rem  The orchestration lives in the .sh files only. A second copy in
rem  batch would drift (one side waits for health, the other forgets)
rem  and nobody would notice.
rem
rem  Lookup order: LIFEMAP_BASH -> Program Files\Git -> where git ->
rem  where bash. C:\Windows\System32\bash.exe (WSL) is skipped: inside
rem  WSL an E: drive path does not exist.
rem
rem  NOTE: intentionally ASCII-only. cmd.exe decodes batch files with the
rem  OEM codepage (cp936 here), so UTF-8 Chinese comments can eat the
rem  following newline and turn the next line into a stray command.
rem ============================================================
setlocal enabledelayedexpansion

set "GB="
if defined LIFEMAP_BASH if exist "%LIFEMAP_BASH%" set "GB=%LIFEMAP_BASH%"
if defined GB goto :run

for %%P in (
  "%ProgramFiles%\Git\bin\bash.exe"
  "%ProgramFiles(x86)%\Git\bin\bash.exe"
  "%LOCALAPPDATA%\Programs\Git\bin\bash.exe"
) do if not defined GB if exist "%%~P" set "GB=%%~P"

rem derive from "where git": <root>\cmd\git.exe -> <root>\bin\bash.exe
if not defined GB for /f "delims=" %%G in ('where git 2^>nul') do (
  if not defined GB if exist "%%~dpG..\bin\bash.exe" for %%B in ("%%~dpG..\bin\bash.exe") do set "GB=%%~fB"
)

if not defined GB for /f "delims=" %%B in ('where bash 2^>nul') do (
  if not defined GB (
    echo %%~B | findstr /i /c:"\System32\" >nul
    if errorlevel 1 set "GB=%%~B"
  )
)

if not defined GB (
  echo [FAIL] Git Bash not found. Install Git for Windows, or set LIFEMAP_BASH to bash.exe 1>&2
  exit /b 127
)

:run
"%GB%" %*
exit /b %ERRORLEVEL%
