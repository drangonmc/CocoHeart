@echo off
setlocal DisableDelayedExpansion
chcp 65001 >nul
set "inputLog=%~f1"
cd /d "%~dp0" || exit /b 1
where.exe java.exe >nul 2>&1 || goto :missing
if not exist "CocoHeart-26.3-dev.jar" goto :jar
if not defined inputLog (
    java.exe -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -jar CocoHeart-26.3-dev.jar --diagnose
) else (
    java.exe -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -jar CocoHeart-26.3-dev.jar --diagnose "%inputLog%"
)
set "code=%ERRORLEVEL%"
goto :end
:missing
echo 没找到 Java，请安装 Java 25 并检查 PATH。
goto :fail
:jar
echo 这个目录中没有 CocoHeart-26.3-dev.jar。
:fail
set "code=1"
:end
pause
exit /b %code%
