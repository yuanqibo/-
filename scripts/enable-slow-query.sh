#!/usr/bin/env bash
set -euo pipefail

if [[ "${EUID}" -ne 0 ]]; then
  echo "Run this script with sudo: sudo bash scripts/enable-slow-query.sh" >&2
  exit 1
fi

LOG_FILE="${SLOW_LOG_FILE:-/var/log/mysql/asset-portal-slow.log}"

install -d -o mysql -g adm -m 2750 "$(dirname "$LOG_FILE")"

mysql --batch <<SQL
SET PERSIST slow_query_log = ON;
SET PERSIST long_query_time = 2;
SET PERSIST log_output = 'FILE';
SET PERSIST slow_query_log_file = '${LOG_FILE}';
SQL

mysql --batch --raw -e "
SHOW VARIABLES WHERE Variable_name IN (
  'slow_query_log', 'long_query_time', 'log_output', 'slow_query_log_file'
);
"

echo "Slow query log enabled: ${LOG_FILE}"
echo "Tail it with: sudo tail -f ${LOG_FILE}"
