@echo off
cd /d "%~dp0"
if /i "%~1"=="nogui" goto console
if /i "%~1"=="--nogui" goto console
start "" javaw -jar mcauthd.jar %*
goto :eof
:console
java -jar mcauthd.jar %*
