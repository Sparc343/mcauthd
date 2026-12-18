@echo off
rem Needs a JDK 9 or newer on PATH; the result runs on Java 8+.
cd /d "%~dp0"
if exist bin rmdir /s /q bin
mkdir bin
javac --release 8 -encoding UTF-8 -cp lib\gson-2.10.jar -d bin src\mcauthd\*.java || exit /b 1
cd bin
jar xf ..\lib\gson-2.10.jar
rmdir /s /q META-INF
cd ..
xcopy /i /q src\web bin\web >nul
xcopy /i /q licenses bin\licenses >nul
xcopy /i /q src\agent bin\agent >nul
xcopy /i /q src\skin bin\skin >nul
jar cfe mcauthd.jar mcauthd.Main -C bin .
echo Built mcauthd.jar
