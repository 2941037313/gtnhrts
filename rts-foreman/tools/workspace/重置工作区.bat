@echo off
chcp 65001 >nul
python -X utf8 "%~dp0workspace.py" restore
if errorlevel 1 echo 操作未能完成，请查看上方信息。
pause
