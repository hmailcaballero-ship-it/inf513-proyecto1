@echo off
chcp 65001 >nul
cd /d "%~dp0"
echo Compilando HelpDesk DEDTE via correo...
call mvn -q -DskipTests package
if errorlevel 1 (echo ERROR: no se pudo compilar. Verifique Java 17+ y Maven. & exit /b 1)
echo Listo: target\helpdesk-mail.jar