@echo off
schtasks /Run /TN "Express Killer" && echo Started. Log: %LOCALAPPDATA%\ExpressKiller\log.txt
pause
