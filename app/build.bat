@echo off
REM Builds the launcher with nothing but a JDK. No Maven, no Gradle, no downloads.
REM
REM   build.bat            everything, tests included - what test.bat wants
REM   build.bat notests    app only, for a build that gets handed to someone
setlocal enabledelayedexpansion
cd /d "%~dp0"

REM The suites live in src\com\ucm\test and are compiled like anything else,
REM which is what test.bat runs them from. They have no business inside an
REM installer though: 35 classes of scaffolding shipped to every user, none of
REM it reachable from the app. package.bat asks for a build without them.
set "SKIPTESTS="
if /i "%~1"=="notests" set "SKIPTESTS=1"

where javac >nul 2>&1
if errorlevel 1 (
  echo.
  echo   javac was not found on PATH.
  echo   You need a JDK, not just a JRE. Check with:  javac -version
  echo   Add the JDK's bin folder to PATH and open a NEW terminal.
  echo.
  exit /b 1
)

if exist out rmdir /s /q out
mkdir out

REM javac @argfiles treat backslash as an escape character, so C:\Users becomes
REM C:Users and every path fails to resolve. Write the list with forward
REM slashes - javac accepts those on Windows.
for /r "%CD%\src" %%f in (*.java) do (
  set "p=%%f"
  set "p=!p:\=/!"
  REM Substring test by substitution rather than findstr: this runs once per
  REM source file, and spawning a process for each is the slow way to ask.
  set "trimmed=!p:/com/ucm/test/=!"
  if defined SKIPTESTS if not "!trimmed!"=="!p!" set "p="
  if defined p >>"out\sources.txt" echo !p!
)

if not exist "out\sources.txt" (
  echo No .java files found under src\ - is the source tree missing?
  exit /b 1
)

echo Compiling...
REM Third-party jars live in ..\lib - see lib\README.txt for what and why.
javac -encoding UTF-8 -cp "..\lib\*" -d out @out/sources.txt
if errorlevel 1 goto :fail

if not exist "out\com\ucm\engine\Engine.class" (
  echo BUILD FAILED - javac reported success but produced no classes.
  exit /b 1
)

REM Checked rather than assumed. The exclusion is a string match on a path, and
REM a suite moved or added somewhere else would slip past it silently - which is
REM exactly how the scaffolding got into the last installer.
if defined SKIPTESTS if exist "out\com\ucm\test" (
  echo BUILD FAILED - test classes were compiled into a shipping build.
  echo Expected nothing under out\com\ucm\test when called with notests.
  exit /b 1
)

REM Non-class files the app loads off the classpath - the window icons. javac
REM only ever writes .class files, so without this copy the jar ships without
REM them and the app silently falls back to the default Java icon.
if exist "resources" xcopy /e /i /y /q resources out >nul

REM The release notes ship inside the jar so the app can show what changed in
REM the build that is running, offline. Copied from the one file rather than
REM kept as a second copy under resources\ - package.bat reads the same file to
REM write latest.json, and two of them would drift.
if exist "release-notes.txt" copy /y release-notes.txt out\com\ucm\release-notes.txt >nul

if not exist "out\com\ucm\icon-32.png" (
  echo BUILD FAILED - the window icons are missing from out\com\ucm\.
  echo Expected app\resources\com\ucm\icon-*.png; regenerate them with:
  echo   java tools\icons\IconBuilder.java assets\logo-master.png .
  exit /b 1
)

REM Same reasoning as the icons: a missing logo just leaves the Home header
REM looking plain, with nothing at runtime to say why.
if not exist "out\com\ucm\logo-wide.png" (
  echo BUILD FAILED - the Home header logo is missing from out\com\ucm\.
  echo Expected app\resources\com\ucm\logo-wide.png; regenerate it with:
  echo   java tools\icons\IconBuilder.java assets\logo-master.png .
  exit /b 1
)

REM The jars in lib travel next to ucm.jar (package.bat stages them there), and
REM the manifest is how the installed app finds them - it is started from
REM ucm.jar alone and knows nothing about ..\lib.
set "LIBCP="
for %%j in ("..\lib\*.jar") do set "LIBCP=!LIBCP! %%~nxj"
>"out\manifest.txt" echo Main-Class: com.ucm.engine.Engine
if defined LIBCP >>"out\manifest.txt" echo Class-Path:!LIBCP!
jar cfm ucm.jar out\manifest.txt -C out com
if errorlevel 1 goto :fail

echo Built ucm.jar
exit /b 0

:fail
echo.
echo BUILD FAILED - see the javac output above.
exit /b 1
