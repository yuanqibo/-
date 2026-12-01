#!/usr/bin/env bash
set -euo pipefail

APP_DIR="${APP_DIR:-/opt/asset-portal}"
APP_USER="${APP_USER:-access}"
SERVER_IP="${SERVER_IP:-172.20.230.29}"
DB_NAME="${DB_NAME:-access_asset}"
DB_USER="${DB_USER:-asset}"

if [[ "$(id -u)" -ne 0 ]]; then
  exec sudo env APP_DIR="$APP_DIR" APP_USER="$APP_USER" SERVER_IP="$SERVER_IP" DB_NAME="$DB_NAME" DB_USER="$DB_USER" "$0"
fi

env_file="$APP_DIR/.env"
APP_DB_USER="${APP_DB_USER:-$(sed -n 's/^DATABASE_USER=//p' "$env_file" | tail -n 1)}"
APP_DB_USER="${APP_DB_USER:-asset_portal}"
unit_file="/etc/systemd/system/asset-portal.service"
backup_dir="/var/backups/asset-portal/mysql"
backup_script="/usr/local/sbin/asset-portal-mysql-backup"
mysql_dropin=""

if [[ -d /etc/mysql/mysql.conf.d ]]; then
  mysql_dropin="/etc/mysql/mysql.conf.d/zzz-asset-portal.cnf"
elif [[ -d /etc/my.cnf.d ]]; then
  mysql_dropin="/etc/my.cnf.d/zzz-asset-portal.cnf"
else
  echo "Cannot locate a MySQL configuration include directory." >&2
  exit 1
fi

test -f "$env_file"
if [[ ! -f "$APP_DIR/current.jar" ]]; then
  legacy_jar="$APP_DIR/backend/target/access-assets-server-1.0.0.jar"
  if [[ ! -s "$legacy_jar" ]]; then
    echo "$APP_DIR/current.jar and the legacy production JAR are both missing." >&2
    echo "Deploy a release first, then rerun this script." >&2
    exit 1
  fi
  legacy_sha="$(sha256sum "$legacy_jar" | cut -c1-16)"
  bootstrap_release="$APP_DIR/releases/bootstrap-$legacy_sha"
  install -d -m 0750 -o "$APP_USER" -g "$APP_USER" "$bootstrap_release"
  install -o "$APP_USER" -g "$APP_USER" -m 0640 "$legacy_jar" "$bootstrap_release/app.jar"
  ln -s "$bootstrap_release/app.jar" "$APP_DIR/current.jar"
fi

local_account_count="$(mysql --protocol=socket -NBe "SELECT COUNT(*) FROM mysql.user WHERE user='${APP_DB_USER}' AND host IN ('localhost','127.0.0.1');")"
if [[ "$local_account_count" -eq 0 ]]; then
  echo "Refusing to continue: no local ${APP_DB_USER} account exists for the application." >&2
  echo "Create a local application account first, then rerun this script." >&2
  exit 1
fi

install -d -m 0750 -o "$APP_USER" -g "$APP_USER" "$APP_DIR/releases"

tmp_env="$(mktemp)"
awk '!/^(HOST|LEGACY_ASSET_SYNC_BOOTSTRAP_ENABLED|DB_DRIVER|MYSQL_HOST|MYSQL_PORT|MYSQL_DATABASE|MYSQL_USER|MYSQL_PASSWORD|DATABASE_URL|DATABASE_USER)=/' "$env_file" > "$tmp_env"
cat >> "$tmp_env" <<EOF
HOST=127.0.0.1
DATABASE_URL=jdbc:mysql://127.0.0.1:3306/${DB_NAME}?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=true&requireSSL=true
DATABASE_USER=${APP_DB_USER}
LEGACY_ASSET_SYNC_BOOTSTRAP_ENABLED=false
EOF
install -o "$APP_USER" -g "$APP_USER" -m 0600 "$tmp_env" "$env_file"
rm -f "$tmp_env"

cat > "$unit_file" <<EOF
[Unit]
Description=Asset Portal
After=network-online.target mysql.service
Wants=network-online.target

[Service]
Type=simple
User=$APP_USER
WorkingDirectory=$APP_DIR
EnvironmentFile=$env_file
ExecStart=/usr/bin/java -jar $APP_DIR/current.jar
Restart=always
RestartSec=3
TimeoutStopSec=30
NoNewPrivileges=true
PrivateTmp=true

[Install]
WantedBy=multi-user.target
EOF
chmod 0644 "$unit_file"

install -d -m 0750 "$backup_dir"
cat > "$backup_script" <<EOF
#!/usr/bin/env bash
set -euo pipefail
backup_dir="$backup_dir"
db_name="$DB_NAME"
stamp="\$(date -u +%Y%m%dT%H%M%SZ)"
output="\$backup_dir/\${db_name}-\${stamp}.sql.gz"
umask 077
mysqldump --single-transaction --routines --events --triggers --hex-blob "\$db_name" | gzip -9 > "\$output"
find "\$backup_dir" -type f -name "\${db_name}-*.sql.gz" -mtime +30 -delete
EOF
chmod 0700 "$backup_script"

cat > /etc/systemd/system/asset-portal-mysql-backup.service <<EOF
[Unit]
Description=Backup Asset Portal MySQL database
After=mysql.service

[Service]
Type=oneshot
ExecStart=$backup_script
EOF

cat > /etc/systemd/system/asset-portal-mysql-backup.timer <<'EOF'
[Unit]
Description=Daily Asset Portal MySQL backup

[Timer]
OnCalendar=*-*-* 03:30:00
Persistent=true
RandomizedDelaySec=15m

[Install]
WantedBy=timers.target
EOF

install -d -m 0755 "$(dirname "$mysql_dropin")"
cat > "$mysql_dropin" <<EOF
[mysqld]
bind-address = 127.0.0.1,$SERVER_IP
slow_query_log = 1
long_query_time = 2
log_output = FILE
slow_query_log_file = /var/log/mysql/asset-portal-slow.log
EOF

mysql --protocol=socket -e "ALTER USER '${DB_USER}'@'%' REQUIRE SSL ACCOUNT LOCK; FLUSH PRIVILEGES;"
systemctl daemon-reload
systemctl enable asset-portal.service
systemctl enable asset-portal-mysql-backup.timer
if command -v mysqld >/dev/null 2>&1; then
  mysqld --validate-config
fi
systemctl restart mysql.service
systemctl restart asset-portal.service
systemctl start asset-portal-mysql-backup.timer

for attempt in {1..30}; do
  if curl --fail --silent --show-error http://127.0.0.1:5387/actuator/health >/dev/null; then
    break
  fi
  sleep 2
done
curl --fail --silent --show-error http://127.0.0.1:5387/actuator/health >/dev/null

systemctl is-enabled --quiet asset-portal.service
systemctl is-active --quiet asset-portal.service
systemctl is-enabled --quiet asset-portal-mysql-backup.timer
ss -lnt '( sport = :5387 or sport = :3306 )'
mysql --protocol=socket -NBe "SELECT user, host, account_locked, ssl_type FROM mysql.user WHERE user='${DB_USER}' AND host='%';"
echo "Production hardening completed for $DB_NAME. The % account remains locked until its password is set explicitly."
