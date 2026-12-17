@echo off
setlocal
cd /d "%~dp0" || exit /b 1
set "memory="
if exist "CocoHeart-jvm.args" set "memory=@CocoHeart-jvm.args"
java.exe %memory% -jar CocoHeart-26.3-dev.jar --nogui
set "status=%ERRORLEVEL%"
pause
exit /b %status%
