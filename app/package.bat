@echo off
REM Packages the app for other people: the desktop app in ..\desktop, with the
REM Java engine and a Java runtime of its own inside it.
REM
REM   package.bat            portable folder in dist\
REM   package.bat msi        Windows installer         (requires WiX Toolset 3.x)
REM
REM Whoever you hand it to needs nothing installed - no Java, no Node.
setlocal
cd /d "%~dp0"

where node >nul 2>&1
if errorlevel 1 (
  echo.
  echo   Node.js was not found on PATH - the desktop app is built with it.
  echo   Install it from nodejs.org and open a NEW terminal.
  echo.
  exit /b 1
)

REM The version lives in exactly one place: Version.java. It used to live in
REM two, with a comment on each asking whoever edited it to remember the
REM other, and they drifted anyway - the status bar read 0.2.7 while this
REM said 0.2.8. desktop\scripts\package.js reads the same line for the app and
REM its installer, so none of them can disagree.
REM
REM Must still increase for every build you hand out. Windows only treats an
REM install as an upgrade when the version goes up - reissuing the same one
REM leaves the previous copy in place and offers a repair instead.
for /f tokens^=2^ delims^=^" %%v in ('findstr /c:"String VERSION" src\com\ucm\Version.java') do set "APPVERSION=%%v"

REM A renamed constant or a moved file must not quietly ship a build with no
REM version on it.
if not defined APPVERSION goto :noversion
echo %APPVERSION%| findstr /r "^[0-9][0-9]*\.[0-9]" >nul || goto :noversion
echo Version %APPVERSION%, from src\com\ucm\Version.java

set TYPE=folder
if /i "%~1"=="msi" set TYPE=msi

REM Where latest.json sends people who click Download. A stable address that
REM redirects, not a link straight at a file - this url is baked into every
REM copy already installed, so it has to outlive whatever is hosting the
REM installer this month. Move the redirect behind it, not this.
set DOWNLOAD_URL=https://updates.laddergoat.dev/ucm/download

if exist dist rmdir /s /q dist
mkdir dist

REM The engine (build.bat notests, then a cut-down Java runtime), the Electron
REM app around it, and with msi the installer - see desktop\scripts\package.js.
REM
REM One name for the installer everywhere it appears: in dist\ here, as the
REM object in R2, and as the file a browser saves - UCM-<version>_setup.msi.
REM The copies already installed download it under that name too.
pushd "%~dp0..\desktop"
if not exist node_modules\electron-builder\cli.js (
  echo Installing the desktop app's packages - first run only...
  call npm ci
  if errorlevel 1 goto :npmfailed
)
set OUT=%~dp0dist\UCM-%APPVERSION%_setup.msi
if /i "%TYPE%"=="msi" (
  node scripts\package.js msi --out "%OUT%"
) else (
  node scripts\package.js
)
set BUILT=%errorlevel%
popd
if not "%BUILT%"=="0" goto :fail

if /i "%TYPE%"=="folder" (
  xcopy /e /i /q /y "..\desktop\dist\win-unpacked" "dist\Ultimate Cache Manager" >nul
  if errorlevel 1 goto :fail
)

REM The version is wanted in three places - Version.java, the installer, and
REM the file that tells installed copies an update exists. Only the first is
REM typed; the other two are derived so they cannot drift. Notes come from
REM release-notes.txt beside this script, when there is one.
REM The release tools stay in the private repository: a build from the public
REM one announces nothing, so it ends here with the installer and no feed.
if not exist ..\tools\release\WriteLatest.java goto :nofeed
echo.
echo Writing dist\latest.json ...
if not exist "%TEMP%\ucm-release" mkdir "%TEMP%\ucm-release"
javac -d "%TEMP%\ucm-release" ..\tools\release\WriteLatest.java || goto :nolatest
set NOTES=-
if exist release-notes.txt set NOTES=release-notes.txt
REM The installer is hashed into latest.json, so an installed copy can check
REM what it downloaded before running it. A folder build has no single file to
REM hash, so it publishes none and the app skips the check.
set INSTALLER=-
if /i "%TYPE%"=="msi" set "INSTALLER=%OUT%"
java -cp "%TEMP%\ucm-release" WriteLatest %APPVERSION% "%DOWNLOAD_URL%" "%NOTES%" dist\latest.json "%INSTALLER%" || goto :nolatest

echo.
if /i "%TYPE%"=="folder" (
  echo Built dist\Ultimate Cache Manager\
  echo Zip that folder and hand it over - it runs as it is, with its own
  echo Java runtime inside.
) else (
  echo Built the installer:
  dir /b dist\*.msi 2>nul
  echo.
  echo Send that one file. It installs per-user, so there is no admin prompt,
  echo and it replaces any earlier UCM - the old Swing app included.
)
echo.
echo Upload dist\latest.json to updates.laddergoat.dev/ucm/ to announce it.
echo Until you do, installed copies will not know this build exists.
exit /b 0

:nofeed
echo.
echo Built it in dist\. No update feed was written: the release tools are not
echo in this checkout, so installed copies will not be told about this build.
exit /b 0

:noversion
echo.
echo   Could not read the version from src\com\ucm\Version.java.
echo   Expected a line like:
echo       public static final String VERSION  = "1.2.3";
echo.
echo   That file is the only place the version is written. If the constant
echo   was renamed or moved, update the findstr above to match it.
exit /b 1

:npmfailed
popd
echo.
echo   npm ci failed, so the desktop app could not be built. It printed why.
exit /b 1

:nolatest
echo.
echo   The build succeeded, but dist\latest.json could not be written.
echo   Everything in dist\ is good and can be handed out as it is - only the
echo   file announcing the release is missing, so nobody will be told about
echo   this build automatically.
echo.
echo   Usually javac is not on PATH, or tools\release\WriteLatest.java moved.
exit /b 1

:fail
echo.
echo PACKAGING FAILED.
echo.
echo The step that failed printed why above. For an installer, the usual cause
echo is a missing WiX Toolset: install WiX 3.x and put its bin folder on PATH
echo ^(or set WIX to where it is^), then re-run.
exit /b 1
