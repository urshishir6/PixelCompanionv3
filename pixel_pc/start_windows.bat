@echo off
cd /d "%~dp0"
where py >nul 2>nul && (py -3 pixel_server.py) || (python pixel_server.py)
pause
