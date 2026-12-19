@echo off
setlocal
chcp 65001 >nul
cd /d "%~dp0" || exit /b 1
echo CocoHeart 26.3 - Java 25 - Read-only check
where.exe java.exe >nul 2>&1 || goto :missing
if not exist "CocoHeart-26.3-dev.jar" goto :jar
java.exe -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -jar CocoHeart-26.3-dev.jar --check
set "code=%ERRORLEVEL%"
if "%code%"=="1" echo 自检运行失败，请先用 java -version 确认使用 Java 25，再查看上面的提示。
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
