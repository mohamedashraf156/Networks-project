@echo off
rem Compiles the server into out\ and starts it. Extra arguments go to chat.Main.
rem -sourcepath lets javac find every class Main and LoadTest need, in all sub-folders.
cd /d "%~dp0"
if not exist out mkdir out
javac -d out -sourcepath server\src server\src\chat\Main.java server\src\chat\perf\LoadTest.java
if errorlevel 1 (
  echo.
  echo Compilation failed - see the error above.
  pause
  exit /b 1
)
java -cp out chat.Main %*
pause
