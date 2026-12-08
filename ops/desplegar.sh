#!/bin/bash
# Despliega un jar nuevo de SaySo sin dejar el sitio caído esperando permisos de la base. Se corre como root en el
# servidor, junto a mariadb-permisos-tablas.sql:
#
#   bash desplegar.sh /opt/sayso/app.jar.nuevo
#
# Orden: respaldo -> migrar la base con el jar nuevo (la versión que corre ni se entera) -> permisos de las
# tablas nuevas -> cambiar el jar y reiniciar -> comprobar la salud. Si la nueva versión no queda arriba en
# 2 minutos, regresa solo al jar anterior (las tablas nuevas se quedan: la versión anterior las ignora).
set -uo pipefail

NUEVO="${1:?Uso: desplegar.sh /ruta/al/jar-nuevo}"
AQUI="$(cd "$(dirname "$0")" && pwd)"
APP=/opt/sayso
SALUD=http://127.0.0.1:8090/api/health

[ -s "$NUEVO" ] || { echo "No encuentro el jar nuevo: $NUEVO"; exit 1; }

echo "1/5 Respaldo de datos y de la base..."
cp -a "$APP/data" "/root/sayso-datos-respaldo-$(date +%Y%m%d-%H%M)"
/usr/local/sbin/sayso-respaldo

echo "2/5 Migraciones de la base (con el jar nuevo, sin parar el sitio)..."
chown sayso:sayso "$NUEVO"
SALIDA=$(cd "$APP" && runuser -u sayso -- /usr/bin/java -Xmx256m -jar "$NUEVO" --solo-migrar 2>&1)
echo "$SALIDA" | grep -E "Migraciones|Sin vozpagos|ERROR|Exception" | head -5
if ! echo "$SALIDA" | grep -q -E "Migraciones aplicadas|Sin vozpagos"; then
    echo "La migración falló; no se cambia nada."; exit 1
fi

echo "3/5 Permisos de las tablas nuevas..."
mariadb < "$AQUI/mariadb-permisos-tablas.sql" || { echo "Los permisos fallaron; no se cambia nada."; exit 1; }

echo "4/5 Cambio de jar y reinicio..."
cp -p "$APP/app.jar" "$APP/app.jar.anterior"
mv "$NUEVO" "$APP/app.jar"
systemctl restart sayso

echo "5/5 Comprobando la salud..."
for i in $(seq 1 24); do
    sleep 5
    if curl -s -m 4 "$SALUD" | grep -q '"status":"UP"'; then
        echo "Listo: la nueva versión está arriba."
        curl -s -m 4 "$SALUD"; echo
        exit 0
    fi
done
echo "La nueva versión no quedó arriba: regreso al jar anterior."
mv "$APP/app.jar.anterior" "$APP/app.jar"
systemctl restart sayso
sleep 30
curl -s -m 4 "$SALUD"; echo
exit 1
