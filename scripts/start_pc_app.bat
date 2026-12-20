@echo off
cd /d "%~dp0..\pc-controller"
if exist "%LOCALAPPDATA%\Python\bin\pythonw.exe" (
  start "" "%LOCALAPPDATA%\Python\bin\pythonw.exe" desktop_app.py %*
) else (
  py -3 desktop_app.py %*
)
