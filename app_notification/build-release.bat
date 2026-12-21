@echo off
rem Builds the release APK. Needs no internet: uses offline-repo and the bundled Gradle.
setlocal
cd /d "%~dp0"
if not defined JAVA_HOME if exist "C:\Program Files\Android\Android Studio\jbr" set "JAVA_HOME=C:\Program Files\Android\Android Studio\jbr"
rem No local.properties (fresh copy): point Gradle at the default Android SDK folder.
if not exist local.properties if not defined ANDROID_HOME if exist "%LOCALAPPDATA%\Android\Sdk" set "ANDROID_HOME=%LOCALAPPDATA%\Android\Sdk"
rem In the git copy, Gradle's zip is stored in two parts (GitHub refuses files over 100 MB): join them once.
if not exist gradle\wrapper\gradle-9.1.0-bin.zip if exist gradle\wrapper\gradle-9.1.0-bin.zip.part1 copy /b gradle\wrapper\gradle-9.1.0-bin.zip.part1+gradle\wrapper\gradle-9.1.0-bin.zip.part2 gradle\wrapper\gradle-9.1.0-bin.zip >nul
call "%~dp0gradlew.bat" --offline assembleRelease || exit /b 1
echo.
echo APK folder: %~dp0app\build\outputs\apk\release
