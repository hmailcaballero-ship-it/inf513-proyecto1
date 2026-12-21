#!/bin/sh
cd "$(dirname "$0")" || exit 1
mvn -q -DskipTests package && echo "Listo: target/helpdesk-mail.jar"