@echo off
chcp 65001 >nul
cd /d "%~dp0"
if not exist target\helpdesk-mail.jar call compilar.bat || exit /b 1
if not exist .env (echo Falta el archivo .env: copie .env.example a .env y complete las contrasenas. & exit /b 1)
echo HelpDesk DEDTE: leyendo el buzon grupo10sc@tecnoweb.org.bo. Ctrl+C para detener.
java -Dfile.encoding=UTF-8 -jar target\helpdesk-mail.jar escuchar