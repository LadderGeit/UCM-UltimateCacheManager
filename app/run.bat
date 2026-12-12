@echo off
REM   run.bat          builds, then opens the desktop shell (..\desktop)
setlocal
cd /d "%~dp0"

REM Always rebuild - see the note in test.bat.
call "%~dp0build.bat"
if errorlevel 1 exit /b 1

REM The shell starts its engine from the out\ just built, so nothing else to do
REM on the Java side.
where npm >nul 2>&1
if errorlevel 1 (
  echo.
  echo   Node.js was not found on PATH - the desktop shell needs it.
  echo   Install it from nodejs.org and open a NEW terminal.
  echo.
  exit /b 1
)

cd /d "%~dp0..\desktop"
REM First run on a machine: Electron and electron-builder, at the versions in
REM package-lock.json.
if not exist node_modules\.bin\electron.cmd (
  echo Installing the desktop shell's packages - first run only...
  call npm ci
  if errorlevel 1 exit /b 1
)

REM Anything after run.bat goes to the shell, e.g. --eval= and --capture= (see docs/desktop-shell.md).
call node_modules\.bin\electron.cmd . %*
