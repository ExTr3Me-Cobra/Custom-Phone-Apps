@echo off
rem DRAFT. Git asks for a password: give the token (username prompts get the account name).
echo %1 | findstr /i "Username" >nul && (echo x-access-token & exit /b 0)
type "C:\LabelRescueRunner\secrets\token"
