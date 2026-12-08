#!/bin/bash
# Instala y asegura MariaDB para SaySo en un Debian 12. Se corre como root en el servidor. Es repetible: si algo
# ya está hecho, lo deja como está. No imprime contraseñas: las genera y las escribe en la configuración de la app.
#
#   bash mariadb-instalar.sh /opt/sayso/config/application.properties
#
# Va en dos tiempos: este script deja la base y los usuarios; tras el primer arranque de la app (que crea las tablas)
# se vuelve a correr y aplica los permisos por tabla (mariadb-permisos-tablas.sql). Es repetible.
set -euo pipefail

CONFIG="${1:?Uso: mariadb-instalar.sh /ruta/a/config/application.properties}"
AQUI="$(cd "$(dirname "$0")" && pwd)"

export DEBIAN_FRONTEND=noninteractive
if ! dpkg -s mariadb-server >/dev/null 2>&1; then
    apt-get update -qq
    apt-get install -y -qq mariadb-server mariadb-client
fi

# --- Configuración: solo escucha en la propia máquina; InnoDB; utf8mb4; transacciones durables --------------------
cat > /etc/mysql/mariadb.conf.d/60-sayso.cnf <<'CNF'
[mysqld]
bind-address                    = 127.0.0.1
skip-name-resolve
local-infile                    = 0
character-set-server            = utf8mb4
collation-server                = utf8mb4_unicode_ci
default-storage-engine          = InnoDB
sql_mode                        = STRICT_ALL_TABLES,NO_ZERO_DATE,NO_ZERO_IN_DATE,ERROR_FOR_DIVISION_BY_ZERO,NO_ENGINE_SUBSTITUTION
# Durabilidad: cada transacción confirmada llega a disco antes de responder. El registro binario permite
# recuperar la base hasta un momento exacto (se conserva una semana).
innodb_flush_log_at_trx_commit  = 1
sync_binlog                     = 1
log_bin                         = /var/lib/mysql/mariadb-bin
binlog_format                   = ROW
binlog_expire_logs_seconds      = 604800
# El servidor es compartido: la base se queda chica.
innodb_buffer_pool_size         = 256M
max_connections                 = 60
CNF
systemctl enable mariadb >/dev/null 2>&1
systemctl restart mariadb

# --- Lo que mysql_secure_installation haría: sin usuarios anónimos, sin base de prueba --------------------------
mariadb -e "DELETE FROM mysql.global_priv WHERE User=''; DROP DATABASE IF EXISTS test; FLUSH PRIVILEGES;"

# --- Contraseñas: se generan una vez y viven en la configuración de la app (permisos 600) -----------------------
tiene() { grep -q "^$1=" "$CONFIG" 2>/dev/null; }
if ! tiene vozpagos.db.password; then
    APP_PW="$(openssl rand -hex 24)"
    MIG_PW="$(openssl rand -hex 24)"
    umask 077
    {
        echo ""
        echo "# Base de datos (MariaDB, solo en 127.0.0.1). Las crea ops/mariadb-instalar.sh."
        echo "vozpagos.db.url=jdbc:mariadb://127.0.0.1:3306/sayso?connectTimeout=5000&socketTimeout=20000"
        echo "vozpagos.db.user=sayso_app"
        echo "vozpagos.db.password=${APP_PW}"
        echo "vozpagos.db.migrate-user=sayso_migrate"
        echo "vozpagos.db.migrate-password=${MIG_PW}"
    } >> "$CONFIG"
    chmod 600 "$CONFIG"
    mariadb -e "CREATE USER IF NOT EXISTS 'sayso_app'@'127.0.0.1' IDENTIFIED BY '${APP_PW}';
                CREATE USER IF NOT EXISTS 'sayso_migrate'@'127.0.0.1' IDENTIFIED BY '${MIG_PW}';"
    unset APP_PW MIG_PW
    echo "Usuarios de la base creados; contraseñas guardadas en ${CONFIG}."
else
    echo "La configuración ya tiene contraseña de la base; no se toca."
fi

mariadb < "${AQUI}/mariadb-permisos.sql"
# Los permisos de la app son por tabla: solo se pueden dar cuando Flyway ya las creó (primer arranque de la app).
if [ "$(mariadb -N -e "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='sayso' AND table_name='accounts'")" = "1" ]; then
    mariadb < "${AQUI}/mariadb-permisos-tablas.sql"
    echo "Permisos de la app aplicados."
else
    echo "Aún no hay tablas: arranca la app una vez (crea las tablas) y vuelve a correr este script."
fi

# --- Respaldo diario: volcado consistente (sin parar la base), 14 días ------------------------------------------
install -d -m 700 /var/backups/sayso
cat > /usr/local/sbin/sayso-respaldo <<'RESPALDO'
#!/bin/bash
set -euo pipefail
destino=/var/backups/sayso
archivo="$destino/sayso-$(date +%Y%m%d-%H%M).sql.gz"
umask 077
mariadb-dump --single-transaction --routines --events --databases sayso | gzip -9 > "$archivo"
find "$destino" -name 'sayso-*.sql.gz' -mtime +14 -delete
RESPALDO
chmod 700 /usr/local/sbin/sayso-respaldo
echo '17 3 * * * root /usr/local/sbin/sayso-respaldo' > /etc/cron.d/sayso-respaldo
chmod 644 /etc/cron.d/sayso-respaldo

echo "MariaDB lista: $(mariadb -N -e 'SELECT VERSION()')"
ss -ltnp | grep -E ':3306 ' || true
