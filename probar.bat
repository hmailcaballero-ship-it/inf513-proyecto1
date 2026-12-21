@echo off
chcp 65001 >nul
cd /d "%~dp0"
if not exist target\helpdesk-mail.jar call compilar.bat || exit /b 1
java -Dfile.encoding=UTF-8 -jar target\helpdesk-mail.jar probar
pause