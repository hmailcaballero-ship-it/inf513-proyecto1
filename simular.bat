@echo off
rem Uso: simular.bat correo@remitente [--adjunto archivo]
rem El simulador pide el ASUNTO y el CUERPO por teclado y guarda la respuesta en salida\ultima_respuesta.html
chcp 65001 >nul
cd /d "%~dp0"
if "%~1"=="" (echo Uso: simular.bat correo@remitente [--adjunto archivo] & exit /b 1)
if not exist target\helpdesk-mail.jar call compilar.bat || exit /b 1
java -Dfile.encoding=UTF-8 -Dstdin.encoding=UTF-8 -jar target\helpdesk-mail.jar simular %*
if exist salida\ultima_respuesta.html start "" salida\ultima_respuesta.html