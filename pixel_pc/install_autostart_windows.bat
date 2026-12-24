@echo off
cd /d "%~dp0"
echo Making the Pixel server start automatically when you log in to Windows...
where py >nul 2>nul && (py -3 pixel_server.py --install-startup) || (python pixel_server.py --install-startup)
echo.
echo Done. To see your address and pairing code any time run:  python pixel_server.py --show-info
pause
