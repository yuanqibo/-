#!/usr/bin/env bash
set -euo pipefail

APP_DIR="${APP_DIR:-/opt/asset-portal}"
ENV_FILE="${ENV_FILE:-$APP_DIR/.env}"
ALERT_ENV_FILE="${ALERT_ENV_FILE:-$APP_DIR/db-alert.env}"
STATE_DIR="${STATE_DIR:-$APP_DIR/db-alerts}"
LOG_FILE="${LOG_FILE:-$STATE_DIR/alert.log}"

HOST_CPU_WARN_PERCENT="${HOST_CPU_WARN_PERCENT:-85}"
HOST_MEM_WARN_PERCENT="${HOST_MEM_WARN_PERCENT:-80}"
MYSQL_CPU_WARN_PERCENT="${MYSQL_CPU_WARN_PERCENT:-80}"
MYSQL_MEM_WARN_PERCENT="${MYSQL_MEM_WARN_PERCENT:-60}"
DISK_MAX_PERCENT="${DISK_MAX_PERCENT:-80}"
BUFFER_POOL_WARN_PERCENT="${BUFFER_POOL_WARN_PERCENT:-85}"
ALERT_CONSECUTIVE="${ALERT_CONSECUTIVE:-2}"
ALERT_COOLDOWN_MINUTES="${ALERT_COOLDOWN_MINUTES:-30}"
CHECK_INTERVAL_MINUTES="${CHECK_INTERVAL_MINUTES:-5}"
FEISHU_WEBHOOK_URL="${FEISHU_WEBHOOK_URL:-}"
FEISHU_WEBHOOK_SECRET="${FEISHU_WEBHOOK_SECRET:-}"
DISPLAY_DB_HOST="${DISPLAY_DB_HOST:-}"

DB_HOST=""
DB_PORT="3306"
DB_NAME=""

if [[ -f "$ALERT_ENV_FILE" ]]; then
  set -a
  # shellcheck disable=SC1090
  . "$ALERT_ENV_FILE"
  set +a
fi

mkdir -p "$STATE_DIR/state"
chmod 750 "$STATE_DIR" 2>/dev/null || true

declare -a ALERT_ITEMS=()
declare -a RECOVERY_ITEMS=()
declare -a PENDING_STATES=()

HOST_CPU_PERCENT=""
HOST_MEM_PERCENT=""
HOST_MEM_USED=""
HOST_MEM_TOTAL=""
MYSQL_CPU_PERCENT=""
MYSQL_MEM_PERCENT=""
MYSQL_MEM_USED=""
DISK_PERCENT=""
BUFFER_POOL_PERCENT=""

MODE=check
DRY_RUN=0
for arg in "$@"; do
  case "$arg" in
    --dry-run) DRY_RUN=1 ;;
    --test) MODE=test ;;
    --install-cron)
      script_path="$(readlink -f "$0")"
      cron_line="*/5 * * * * $script_path >> $STATE_DIR/cron.log 2>&1"
      tmp_cron="$(mktemp)"
      (crontab -l 2>/dev/null || true) | grep -v 'db-alert-check.sh' > "$tmp_cron" || true
      printf '%s\n' "$cron_line" >> "$tmp_cron"
      crontab "$tmp_cron"
      rm -f "$tmp_cron"
      echo "Installed cron: $cron_line"
      exit 0
      ;;
    --help|-h)
      cat <<'USAGE'
Usage: db-alert-check.sh [--dry-run|--test|--install-cron]
  --dry-run       Print checks without sending alerts or changing state.
  --test          Send one Feishu test message using FEISHU_WEBHOOK_URL.
  --install-cron  Install or replace the 5-minute cron entry.
USAGE
      exit 0
      ;;
    *)
      echo "Unknown argument: $arg" >&2
      exit 1
      ;;
  esac
done

log() {
  local line
  line="$(TZ=Asia/Shanghai date '+%Y-%m-%d %H:%M:%S %Z') $*"
  printf '%s\n' "$line" >> "$LOG_FILE"
  printf '%s\n' "$line"
}

env_value() {
  grep -m1 "^$1=" "$ENV_FILE" | cut -d= -f2- || true
}

state_file() {
  printf '%s/state/%s.state' "$STATE_DIR" "$1"
}

read_state() {
  local file
  file="$(state_file "$1")"
  STATUS=OK
  LAST_SENT=0
  if [[ -f "$file" ]]; then
    read -r STATUS LAST_SENT < "$file" || true
  fi
}

write_state() {
  printf '%s %s\n' "$2" "$3" > "$(state_file "$1")"
}

bump_hits() {
  local key="$1" file count=0
  file="$STATE_DIR/hits-$key"
  if [[ -f "$file" ]]; then
    count="$(cat "$file" 2>/dev/null || echo 0)"
  fi
  [[ "$count" =~ ^[0-9]+$ ]] || count=0
  count=$((count + 1))
  if (( ! DRY_RUN )); then
    printf '%s\n' "$count" > "$file"
  fi
  printf '%s' "$count"
}

reset_hits() {
  if (( ! DRY_RUN )); then
    rm -f "$STATE_DIR/hits-$1" 2>/dev/null || true
  fi
}

human_kb() {
  awk -v kb="$1" 'BEGIN {
    if (kb >= 1048576) printf "%.1f GB", kb / 1048576;
    else if (kb >= 1024) printf "%.1f MB", kb / 1024;
    else printf "%d KB", kb;
  }'
}

cpu_sample() {
  awk '/^cpu / {
    total = 0
    for (i = 2; i <= 9; i++) total += $i
    idle = $5 + $6
    print total, idle
  }' /proc/stat 2>/dev/null || true
}

proc_cpu_ticks() {
  local pid="$1" line rest
  [[ -r "/proc/$pid/stat" ]] || return 1
  line="$(cat "/proc/$pid/stat" 2>/dev/null)" || return 1
  rest="${line##*) }"
  awk '{ print $12 + $13 }' <<< "$rest"
}

collect_resource_metrics() {
  local t1="" i1="" t2="" i2="" host_dt host_di
  local pid="" ticks1="" ticks2="" tick_hz interval=1
  local mem_total_kb="" mem_avail_kb="" rss_kb=""

  read -r t1 i1 < <(cpu_sample) || true
  pid="$(pgrep -x mysqld 2>/dev/null | head -n 1 || true)"
  if [[ -n "$pid" ]]; then
    ticks1="$(proc_cpu_ticks "$pid" 2>/dev/null || true)"
  fi
  sleep "$interval"
  read -r t2 i2 < <(cpu_sample) || true

  if [[ "$t1" =~ ^[0-9]+$ && "$i1" =~ ^[0-9]+$ && "$t2" =~ ^[0-9]+$ && "$i2" =~ ^[0-9]+$ ]]; then
    host_dt=$((t2 - t1))
    host_di=$((i2 - i1))
    if (( host_dt > 0 )); then
      HOST_CPU_PERCENT="$(awk -v dt="$host_dt" -v di="$host_di" 'BEGIN { printf "%.1f", (dt - di) * 100 / dt }')"
    fi
  fi

  if [[ -n "$pid" && "$ticks1" =~ ^[0-9]+$ && -r "/proc/$pid/stat" ]]; then
    ticks2="$(proc_cpu_ticks "$pid" 2>/dev/null || true)"
    tick_hz="$(getconf CLK_TCK 2>/dev/null || echo 100)"
    if [[ "$ticks2" =~ ^[0-9]+$ && "$tick_hz" =~ ^[0-9]+$ ]] && (( ticks2 >= ticks1 && tick_hz > 0 )); then
      MYSQL_CPU_PERCENT="$(awk -v d="$((ticks2 - ticks1))" -v hz="$tick_hz" -v sec="$interval" 'BEGIN { printf "%.1f", d * 100 / hz / sec }')"
    fi
  fi

  mem_total_kb="$(awk '/^MemTotal:/ { print $2 }' /proc/meminfo 2>/dev/null || true)"
  mem_avail_kb="$(awk '/^MemAvailable:/ { print $2 }' /proc/meminfo 2>/dev/null || true)"
  if [[ "$mem_total_kb" =~ ^[0-9]+$ && "$mem_avail_kb" =~ ^[0-9]+$ ]] && (( mem_total_kb > 0 )); then
    HOST_MEM_PERCENT="$(awk -v total="$mem_total_kb" -v avail="$mem_avail_kb" 'BEGIN { printf "%.1f", (total - avail) * 100 / total }')"
    HOST_MEM_USED="$(human_kb "$((mem_total_kb - mem_avail_kb))")"
    HOST_MEM_TOTAL="$(human_kb "$mem_total_kb")"
  fi

  if [[ -n "$pid" && -r "/proc/$pid/status" ]]; then
    rss_kb="$(awk '/^VmRSS:/ { print $2 }' "/proc/$pid/status" 2>/dev/null || true)"
    if [[ "$rss_kb" =~ ^[0-9]+$ ]]; then
      MYSQL_MEM_USED="$(human_kb "$rss_kb")"
      if [[ "$mem_total_kb" =~ ^[0-9]+$ ]] && (( mem_total_kb > 0 )); then
        MYSQL_MEM_PERCENT="$(awk -v rss="$rss_kb" -v total="$mem_total_kb" 'BEGIN { printf "%.1f", rss * 100 / total }')"
      fi
    fi
  fi
}

send_message() {
  local text="$1"
  log "$text"
  if (( DRY_RUN )); then
    return 0
  fi
  if [[ -z "$FEISHU_WEBHOOK_URL" ]]; then
    log "WARN FEISHU_WEBHOOK_URL 未配置，告警仅写入本地日志"
    return 0
  fi
  local payload response
  payload="$(printf '%s' "$text" | FEISHU_SECRET="$FEISHU_WEBHOOK_SECRET" python3 -c '
import base64, hashlib, hmac, json, os, sys, time
text = sys.stdin.read()
payload = {"msg_type": "text", "content": {"text": text}}
secret = os.environ.get("FEISHU_SECRET", "")
if secret:
    timestamp = str(int(time.time()))
    sign = base64.b64encode(hmac.new(f"{timestamp}\n{secret}".encode(), digestmod=hashlib.sha256).digest()).decode()
    payload["timestamp"] = timestamp
    payload["sign"] = sign
print(json.dumps(payload))
')"
  response="$(curl -sS --max-time 10 -H 'Content-Type: application/json' -d "$payload" "$FEISHU_WEBHOOK_URL" 2>&1 || true)"
  if [[ "$response" == *'"code":0'* || "$response" == *'"StatusCode":0'* ]]; then
    log "飞书告警已发送"
  else
    log "ERROR 飞书告警发送失败: $response"
    return 1
  fi
}

queue_state() {
  PENDING_STATES+=("$1|$2|$3")
}

apply_pending_states() {
  local entry key status epoch
  for entry in "${PENDING_STATES[@]}"; do
    IFS='|' read -r key status epoch <<< "$entry"
    write_state "$key" "$status" "$epoch"
  done
  PENDING_STATES=()
}

emit_alert() {
  local key="$1" level="$2" title="$3" detail="$4"
  local hit_override="${5:-}"
  read_state "$key"
  local now hits
  now="$(date +%s)"
  if [[ -n "$hit_override" ]]; then
    hits="$hit_override"
    if (( ! DRY_RUN )); then
      printf '%s\n' "$hits" > "$STATE_DIR/hits-$key"
    fi
  else
    hits="$(bump_hits "$key")"
  fi
  local full_detail="${detail}"$'\n'"连续命中: ${hits} 次（约 $((hits * CHECK_INTERVAL_MINUTES)) 分钟）"
  if (( DRY_RUN )); then
    ALERT_ITEMS+=("${title}"$'\n'"${full_detail}")
    return 0
  fi
  if [[ "$STATUS" != FIRING ]]; then
    ALERT_ITEMS+=("${title}"$'\n'"${full_detail}")
    queue_state "$key" FIRING "$now"
  elif (( now - LAST_SENT >= ALERT_COOLDOWN_MINUTES * 60 )); then
    ALERT_ITEMS+=("${title}（持续）"$'\n'"${full_detail}")
    queue_state "$key" FIRING "$now"
  fi
}

clear_alert() {
  local key="$1" message="$2"
  read_state "$key"
  reset_hits "$key"
  if (( DRY_RUN )); then
    if [[ "$STATUS" == FIRING ]]; then
      RECOVERY_ITEMS+=("$message")
    fi
    return 0
  fi
  if [[ "$STATUS" == FIRING ]]; then
    RECOVERY_ITEMS+=("$message")
    queue_state "$key" OK "$(date +%s)"
  fi
}

check_metric() {
  local key="$1" title="$2" value="$3" limit="$4" detail="$5" recovery="$6"
  if [[ -z "$value" || ! "$value" =~ ^[0-9]+([.][0-9]+)?$ ]]; then
    return 0
  fi
  if [[ ! "$limit" =~ ^[0-9]+([.][0-9]+)?$ ]]; then
    log "WARN 阈值配置无效: $key=$limit"
    return 0
  fi
  if awk -v v="$value" -v l="$limit" 'BEGIN { exit !(v >= l) }'; then
    local hits
    hits="$(bump_hits "$key")"
    if (( hits >= ALERT_CONSECUTIVE )); then
      emit_alert "$key" WARNING "$title" "$detail" "$hits"
    else
      log "$title 当前 ${value}，连续命中 ${hits}/${ALERT_CONSECUTIVE}，未达告警条件"
    fi
  else
    clear_alert "$key" "$recovery"
  fi
}

flush_notifications() {
  local message item index display_host display_db
  if (( ${#ALERT_ITEMS[@]} == 0 && ${#RECOVERY_ITEMS[@]} == 0 )); then
    log "检查完成"
    return 0
  fi
  display_host="${DISPLAY_DB_HOST:-$DB_HOST}"
  [[ -n "$display_host" ]] || display_host="$(hostname)"
  display_db="${DB_NAME:-unknown}"

  message="MySQL 告警"
  message+=$'\n'"时间: $(TZ=Asia/Shanghai date '+%Y-%m-%d %H:%M:%S')"
  message+=$'\n'"主机: ${display_host}:${DB_PORT:-3306}"
  message+=$'\n'"数据库: ${display_db}"
  if (( ${#ALERT_ITEMS[@]} > 0 )); then
    message+=$'\n'"异常: ${#ALERT_ITEMS[@]} 项"
    index=0
    for item in "${ALERT_ITEMS[@]}"; do
      index=$((index + 1))
      message+=$'\n\n'"${index}. ${item}"
    done
  fi
  if (( ${#RECOVERY_ITEMS[@]} > 0 )); then
    message+=$'\n'"恢复: ${#RECOVERY_ITEMS[@]} 项"
    index=0
    for item in "${RECOVERY_ITEMS[@]}"; do
      index=$((index + 1))
      message+=$'\n\n'"${index}. ${item}"
    done
  fi
  if send_message "$message"; then
    apply_pending_states
  else
    log "WARN 状态未更新，下个检查周期会重试"
  fi
  log "检查完成"
}

if [[ "$MODE" == test ]]; then
  if [[ -z "$FEISHU_WEBHOOK_URL" ]]; then
    echo "FEISHU_WEBHOOK_URL 未配置，请先填写 $ALERT_ENV_FILE" >&2
    exit 2
  fi
  send_message "MySQL 告警
时间: $(TZ=Asia/Shanghai date '+%Y-%m-%d %H:%M:%S')
说明: 这是一条测试消息，收到即表示数据库告警通道可用。"
  exit 0
fi

exec 9>"$STATE_DIR/.lock"
if ! flock -n 9; then
  exit 0
fi

DB_URL="$(env_value DATABASE_URL)"
DB_USER="$(env_value DATABASE_USER)"
DB_PASS="$(env_value DATABASE_PASSWORD)"

if [[ -z "$DB_URL" || -z "$DB_USER" || -z "$DB_PASS" ]]; then
  emit_alert "config" CRITICAL "数据库告警配置不完整" "无法从 $ENV_FILE 读取 DATABASE_URL/DATABASE_USER/DATABASE_PASSWORD"
  flush_notifications
  exit 1
fi

rest="${DB_URL#jdbc:mysql://}"
hostport="${rest%%/*}"
dbpart="${rest#*/}"
DB_NAME="${dbpart%%\?*}"
DB_HOST="${hostport%%:*}"
DB_PORT="${hostport##*:}"
if [[ ! "$DB_PORT" =~ ^[0-9]+$ ]]; then
  DB_PORT=3306
fi

if [[ -z "$DISPLAY_DB_HOST" ]]; then
  DISPLAY_DB_HOST="$(hostname -I 2>/dev/null | awk '{ print $1 }')"
fi
[[ -n "$DISPLAY_DB_HOST" ]] || DISPLAY_DB_HOST="$DB_HOST"

db_query() {
  MYSQL_PWD="$DB_PASS" mysql --protocol=TCP -h "$DB_HOST" -P "$DB_PORT" -u "$DB_USER" "$DB_NAME" \
    --batch --skip-column-names --connect-timeout=3 --default-character-set=utf8mb4 -e "$1"
}

mysql_ok=0
if ! db_error="$(db_query "SELECT 1" 2>&1)"; then
  first_error="$(printf '%s' "$db_error" | head -n 1)"
  emit_alert "mysql_down" CRITICAL "MySQL 无法连接" "连接 ${DB_HOST}:${DB_PORT}/${DB_NAME} 失败: ${first_error}"
else
  mysql_ok=1
  clear_alert "mysql_down" "MySQL 连接已恢复"
fi

collect_resource_metrics

check_metric "host_cpu" "主机 CPU 使用率过高" "$HOST_CPU_PERCENT" "$HOST_CPU_WARN_PERCENT" \
  "当前: ${HOST_CPU_PERCENT}%
阈值: ${HOST_CPU_WARN_PERCENT}%" \
  "主机 CPU 使用率已恢复（当前 ${HOST_CPU_PERCENT}%）"

if [[ -n "$HOST_MEM_PERCENT" ]]; then
  check_metric "host_mem" "主机内存使用率过高" "$HOST_MEM_PERCENT" "$HOST_MEM_WARN_PERCENT" \
    "当前: ${HOST_MEM_PERCENT}%（${HOST_MEM_USED} / ${HOST_MEM_TOTAL}）
阈值: ${HOST_MEM_WARN_PERCENT}%" \
    "主机内存使用率已恢复（当前 ${HOST_MEM_PERCENT}%）"
fi

if [[ -n "$MYSQL_CPU_PERCENT" ]]; then
  check_metric "mysql_cpu" "MySQL CPU 使用率过高" "$MYSQL_CPU_PERCENT" "$MYSQL_CPU_WARN_PERCENT" \
    "当前: ${MYSQL_CPU_PERCENT}%（单核）
阈值: ${MYSQL_CPU_WARN_PERCENT}%" \
    "MySQL CPU 使用率已恢复（当前 ${MYSQL_CPU_PERCENT}%）"
fi

if [[ -n "$MYSQL_MEM_PERCENT" ]]; then
  check_metric "mysql_mem" "MySQL 内存使用率过高" "$MYSQL_MEM_PERCENT" "$MYSQL_MEM_WARN_PERCENT" \
    "当前: ${MYSQL_MEM_USED}（${MYSQL_MEM_PERCENT}%）
阈值: ${MYSQL_MEM_WARN_PERCENT}%" \
    "MySQL 内存使用率已恢复（当前 ${MYSQL_MEM_USED}，${MYSQL_MEM_PERCENT}%）"
fi

DISK_PERCENT="$(df -P "$APP_DIR" 2>/dev/null | awk 'NR == 2 { gsub(/%/, "", $5); print $5 }' || true)"
if [[ "$DISK_PERCENT" =~ ^[0-9]+$ ]]; then
  check_metric "disk" "磁盘使用率过高" "$DISK_PERCENT" "$DISK_MAX_PERCENT" \
    "当前: ${DISK_PERCENT}%
阈值: ${DISK_MAX_PERCENT}%" \
    "磁盘使用率已恢复（当前 ${DISK_PERCENT}%）"
fi

if (( mysql_ok )); then
  buffer_status="$(db_query "SHOW GLOBAL STATUS WHERE Variable_name IN ('Innodb_buffer_pool_pages_total','Innodb_buffer_pool_pages_free','Innodb_buffer_pool_pages_data')" 2>/dev/null || true)"
  if [[ -n "$buffer_status" ]]; then
    pages_total="$(awk '$1 == "Innodb_buffer_pool_pages_total" { print $2 }' <<< "$buffer_status")"
    pages_free="$(awk '$1 == "Innodb_buffer_pool_pages_free" { print $2 }' <<< "$buffer_status")"
    pages_data="$(awk '$1 == "Innodb_buffer_pool_pages_data" { print $2 }' <<< "$buffer_status")"
    if [[ "$pages_total" =~ ^[0-9]+$ && "$pages_free" =~ ^[0-9]+$ && "$pages_data" =~ ^[0-9]+$ ]] && (( pages_total > 0 )); then
      BUFFER_POOL_PERCENT="$(awk -v data="$pages_data" -v total="$pages_total" 'BEGIN { printf "%.2f", data * 100 / total }')"
      check_metric "buffer_pool" "Buffer pool 使用率过高" "$BUFFER_POOL_PERCENT" "$BUFFER_POOL_WARN_PERCENT" \
        "当前: ${BUFFER_POOL_PERCENT}%
阈值: ${BUFFER_POOL_WARN_PERCENT}%" \
        "Buffer pool 使用率已恢复（当前 ${BUFFER_POOL_PERCENT}%）"
    fi
  fi
fi

flush_notifications
