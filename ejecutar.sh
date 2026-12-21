#!/bin/sh
# Demonio: lee el buzon cada INTERVALO_SEGUNDOS. Para dejarlo en segundo plano:
#   nohup ./ejecutar.sh > logs/servicio.out 2>&1 &
cd "$(dirname "$0")" || exit 1
[ -f target/helpdesk-mail.jar ] || ./compilar.sh || exit 1
[ -f .env ] || { echo "Falta .env: cp .env.example .env y complete las contrasenas"; exit 1; }
exec java -Dfile.encoding=UTF-8 -jar target/helpdesk-mail.jar escuchar