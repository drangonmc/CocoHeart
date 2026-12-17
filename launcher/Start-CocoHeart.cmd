@echo off
setlocal
chcp 65001 >nul
cd /d "%~dp0" || goto :folder
if not exist "CocoHeart-26.3-dev.jar" goto :missing
where.exe java.exe >nul 2>&1 || goto :java
echo CocoHeart 26.3 - 启动诊断，使用当前目录的核心。建议 Java 25。
powershell.exe -NoProfile -Command "$enc=[Text.UTF8Encoding]::new($false); [Console]::OutputEncoding=$enc; $file='CocoHeart-start-'+(Get-Date -Format yyyyMMdd-HHmmss-fff)+'.log'; $log=[IO.StreamWriter]::new([IO.Path]::GetFullPath($file),$false,$enc); $log.AutoFlush=$true; $code=1; try { Write-Host ('启动日志  '+$file); $style=if($env:WT_SESSION){'color'}else{'plain'}; $argsList=@(); if(Test-Path -LiteralPath 'CocoHeart-jvm.args'){$argsList+='@CocoHeart-jvm.args'}; $argsList+=@('-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8',('-Dcocoheart.banner='+$style),'-jar','CocoHeart-26.3-dev.jar','--nogui'); & java.exe @argsList 2>&1 | ForEach-Object { $line=$_.ToString(); [Console]::WriteLine($line); if($log){$log.WriteLine(($line -replace '\x1b\[[0-9;]*m','')); if(($line -replace '\x1b\[[0-9;]*m','') -match '^\s*\[\d\d:\d\d:\d\d INFO\]: Done \(\d+(?:[.,]\d+)?s\)!'){$log.Dispose();$log=$null}} }; $code=$LASTEXITCODE } finally {if($log){$log.Dispose()}}; exit $code"
set "code=%ERRORLEVEL%"
if not "%code%"=="0" goto :error
if not exist "eula.txt" goto :check
findstr.exe /I /R /C:"^eula *= *true" eula.txt >nul || goto :agreement
echo 服务器进程已结束。若未出现 Done，请检查刚才的启动日志。
goto :done
:agreement
echo 尚未确认 Minecraft 使用协议。请先阅读 https://www.minecraft.net/zh-hans/eula
echo 如果同意，请将此目录的 eula.txt 中 eula=false 改为 eula=true 后再次启动。
goto :done
:check
echo 进程已退出，尚未生成 eula.txt。请查看启动日志中的下载、磁盘或 Java 提示。
goto :done
:error
echo 启动进程退出，退出码 %code%。请查看本目录最新的 CocoHeart-start-*.log。
goto :done
:missing
echo 未找到同文件夹内的 CocoHeart-26.3-dev.jar。
goto :fail
:java
echo 未找到 Java，请检查 Java 25 的安装与 PATH。
goto :fail
:folder
echo 无法进入脚本所在文件夹。
:fail
set "code=1"
:done
echo 按任意键关闭窗口。
pause >nul
exit /b %code%
