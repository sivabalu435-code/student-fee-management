@echo off
setlocal
cd /d "%~dp0"
if not defined PORT set PORT=8080
if not defined HOST set HOST=127.0.0.1
if not exist build\classes mkdir build\classes
javac --add-modules jdk.httpserver -encoding UTF-8 -d build\classes backend\Main.java
if errorlevel 1 exit /b 1
java --add-modules jdk.httpserver -Dhost=%HOST% -Dport=%PORT% -cp build\classes feeapp.Main
