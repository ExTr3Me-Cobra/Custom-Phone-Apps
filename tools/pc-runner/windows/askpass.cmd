@echo off
rem Git asks for credentials: the user name is the fixed x-access-token, the password is the token.
echo %* | findstr /i "Username" >nul && (echo x-access-token& exit /b 0)
type "C:\LabelRescueRunner\secrets\token"
