@echo off
setlocal
pushd "%~dp0" || exit /b 1
set "FYJAVA=%ProgramFiles%\Android\Android Studio\jbr\bin\java.exe"
if not exist "%FYJAVA%" set "FYJAVA=%JAVA_HOME%\bin\java.exe"
if not exist "%FYJAVA%" set "FYJAVA=java.exe"
echo Fynlo 3.3.47    Recovery - verify and prepare only
echo No install, reset, sync or uninstall is performed.
echo.
"%FYJAVA%" -Dfile.encoding=UTF-8 FynloRecovery.java
set "RESULT=%ERRORLEVEL%"
if not "%RESULT%"=="0" echo If Java could not start, use Android Studio with JDK 17 or newer.
echo.
popd
pause
exit /b %RESULT%
