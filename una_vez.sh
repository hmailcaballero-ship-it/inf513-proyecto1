#!/bin/sh
# Para cron:  * * * * * /ruta/helpdesk-mail-grupo10sc/una_vez.sh >> /ruta/helpdesk-mail-grupo10sc/logs/cron.log 2>&1
cd "$(dirname "$0")" || exit 1
exec java -Dfile.encoding=UTF-8 -jar target/helpdesk-mail.jar una-vez