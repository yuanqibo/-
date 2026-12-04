#!/usr/bin/env bash
set -euo pipefail

APP_DIR="${APP_DIR:-/opt/asset-portal}"
ENV_FILE="${ENV_FILE:-$APP_DIR/.env}"
ALERT_ENV_FILE="${ALERT_ENV_FILE:-$APP_DIR/db-alert.env}"
STATE_DIR="${STATE_DIR:-$APP_DIR/db-alerts}"
BACKUP_DIR="${BACKUP_DIR:-$APP_DIR/db-backups/mysql}"
LOG_FILE="${LOG_FILE:-$STATE_DIR/alert.log}"

BACKUP_MAX_AGE_HOURS="${BACKUP_MAX_AGE_HOURS:-110}"
MIN_BACKUP_BYTES="${MIN_BACKUP_BYTES:-100000}"
DISK_MAX_PERCENT="${DISK_MAX_PERCENT:-80}"
CONN_MAX_PERCENT="${CONN_MAX_PERCENT:-80}"
SLOW_QUERY_DELTA_WARN="${SLOW_QUERY_DELTA_WARN:-10}"
ALERT_COOLDOWN_MINUTES="${ALERT_COOLDOWN_MINUTES:-30}"
CHECK_INTERVAL_MINUTES="${CHECK_INTERVAL_MINUTES:-5}"
BUFFER_POOL_WAIT_FREE_DELTA_WARN="${BUFFER_POOL_WAIT_FREE_DELTA_WARN:-20}"
BUFFER_POOL_HIT_WARN_PERCENT="${BUFFER_POOL_HIT_WARN_PERCENT:-99}"
BUFFER_POOL_CONSECUTIVE="${BUFFER_POOL_CONSECUTIVE:-2}"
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
TODAY_SLOW_QUERY=""
HOST_CPU_PERCENT=""
HOST_MEM_PERCENT=""
HOST_MEM_USED=""
HOST_MEM_TOTAL=""
MYSQL_CPU_PERCENT=""
MYSQL_MEM_PERCENT=""
MYSQL_MEM_USED=""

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

format_number() {
  local value="$1"
  if [[ ! "$value" =~ ^[0-9]+$ ]]; then
    printf '%s' "$value"
    return 0
  fi
  printf '%s' "$value" | rev | sed 's/\([0-9]\{3\}\)/\1,/g' | sed 's/,$//' | rev
}

count_today_slow_queries() {
  local file="$1"
  local local_start local_now utc_start utc_now
  local_start="$(TZ=Asia/Shanghai date '+%Y-%m-%dT00:00:00')"
  local_now="$(TZ=Asia/Shanghai date '+%Y-%m-%dT%H:%M:%S')"
  utc_start="$(TZ=Asia/Shanghai date -u -d 'today 00:00' '+%Y-%m-%dT%H:%M:%S' 2>/dev/null || true)"
  utc_now="$(date -u '+%Y-%m-%dT%H:%M:%S')"
  [[ -n "$utc_start" ]] || return 0

  awk -v local_start="$local_start" -v local_now="$local_now" \
    -v utc_start="$utc_start" -v utc_now="$utc_now" '
    /^# Time: / {
      ts = $3
      utc = (ts ~ /Z$/)
      ts = substr(ts, 1, 19)
      if (utc) {
        if (ts >= utc_start && ts <= utc_now) count++
      } else if (ts >= local_start && ts <= local_now) {
        count++
      }
    }
    END { print count + 0 }
  ' "$file" 2>/dev/null || true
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

resource_summary() {
  local out=""
  if [[ -n "$HOST_CPU_PERCENT" ]]; then
    out+=$'\n'"主机 CPU: ${HOST_CPU_PERCENT}%"
  fi
  if [[ -n "$HOST_MEM_PERCENT" ]]; then
    out+=$'\n'"主机内存: ${HOST_MEM_PERCENT}%（${HOST_MEM_USED} / ${HOST_MEM_TOTAL}）"
  fi
  if [[ -n "$MYSQL_CPU_PERCENT" ]]; then
    out+=$'\n'"MySQL CPU: ${MYSQL_CPU_PERCENT}%（单核）"
  fi
  if [[ -n "$MYSQL_MEM_PERCENT" ]]; then
    out+=$'\n'"MySQL 内存: ${MYSQL_MEM_USED}（${MYSQL_MEM_PERCENT}%）"
  fi
  printf '%s' "$out"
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
  local now
  now="$(date +%s)"
  local hits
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

flush_notifications() {
  local message item index display_host display_db
  if (( ${#ALERT_ITEMS[@]} == 0 && ${#RECOVERY_ITEMS[@]} == 0 )); then
    log "检查完成"
    return 0
  fi
  collect_resource_metrics
  display_host="${DISPLAY_DB_HOST:-$DB_HOST}"
  [[ -n "$display_host" ]] || display_host="$(hostname)"
  display_db="${DB_NAME:-unknown}"

  message="MySQL 告警"
  message+=$'\n'"时间: $(TZ=Asia/Shanghai date '+%Y-%m-%d %H:%M:%S')"
  message+=$'\n'"主机: ${display_host}:${DB_PORT:-3306}"
  message+=$'\n'"数据库: ${display_db}"
  message+="$(resource_summary)"
  if (( ${#ALERT_ITEMS[@]} > 0 )); then
    message+=$'\n'"异常: ${#ALERT_ITEMS[@]} 项"
    index=0
    for item in "${ALERT_ITEMS[@]}"; do
      index=$((index + 1))
      message+=$'\n\n'"${index}. MySQL 信息: ${item}"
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
  if [[ -n "$TODAY_SLOW_QUERY" && "$TODAY_SLOW_QUERY" =~ ^[0-9]+$ ]]; then
    message+=$'\n\n'"今日慢查询: ${TODAY_SLOW_QUERY} 条"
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
  collect_resource_metrics
  test_message="MySQL 告警"$'\n'"时间: $(TZ=Asia/Shanghai date '+%Y-%m-%d %H:%M:%S')"
  test_message+="$(resource_summary)"
  test_message+=$'\n'"说明: 这是一条测试消息，收到即表示数据库告警通道可用。"
  send_message "$test_message"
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

if ! db_error="$(db_query "SELECT 1" 2>&1)"; then
  first_error="$(printf '%s' "$db_error" | head -n 1)"
  emit_alert "mysql_down" CRITICAL "MySQL 无法连接" "连接 ${DB_HOST}:${DB_PORT}/${DB_NAME} 失败: ${first_error}"
else
  clear_alert "mysql_down" "MySQL 连接已恢复"

  if status="$(db_query "SHOW GLOBAL STATUS WHERE Variable_name IN ('Threads_connected','Slow_queries','Innodb_row_lock_waits')" 2>/dev/null)" \
    && max_conn="$(db_query "SELECT @@max_connections" 2>/dev/null)"; then
    threads="$(awk '$1 == "Threads_connected" { print $2 }' <<< "$status")"
    slow_total="$(awk '$1 == "Slow_queries" { print $2 }' <<< "$status")"
    lock_waits="$(awk '$1 == "Innodb_row_lock_waits" { print $2 }' <<< "$status")"

    if [[ "$threads" =~ ^[0-9]+$ && "$max_conn" =~ ^[0-9]+$ ]] && (( max_conn > 0 )); then
      conn_pct=$(( threads * 100 / max_conn ))
      if (( conn_pct >= CONN_MAX_PERCENT )); then
        emit_alert "connections" WARNING "MySQL 连接数过高" "当前 ${threads}/${max_conn}（${conn_pct}%），阈值 ${CONN_MAX_PERCENT}%"
      else
        clear_alert "connections" "MySQL 连接数已恢复"
      fi
    fi

    if [[ "$slow_total" =~ ^[0-9]+$ ]]; then
      previous_slow=0
      has_previous_slow=0
      if [[ -f "$STATE_DIR/slow_queries.prev" ]]; then
        previous_slow="$(cat "$STATE_DIR/slow_queries.prev" 2>/dev/null || echo 0)"
        has_previous_slow=1
      fi
      if (( has_previous_slow )) && [[ "$previous_slow" =~ ^[0-9]+$ ]] && (( slow_total >= previous_slow )); then
        slow_delta=$(( slow_total - previous_slow ))
        if (( slow_delta >= SLOW_QUERY_DELTA_WARN )); then
          emit_alert "slow_queries" WARNING "MySQL 慢查询突增" "最近一个检查周期新增 ${slow_delta} 条慢查询，累计 ${slow_total} 条"
        else
          clear_alert "slow_queries" "MySQL 慢查询增量已恢复"
        fi
      fi
      if (( ! DRY_RUN )); then
        printf '%s\n' "$slow_total" > "$STATE_DIR/slow_queries.prev"
      fi
    fi

    if [[ "$lock_waits" =~ ^[0-9]+$ ]]; then
      previous_lock=0
      has_previous_lock=0
      if [[ -f "$STATE_DIR/lock_waits.prev" ]]; then
        previous_lock="$(cat "$STATE_DIR/lock_waits.prev" 2>/dev/null || echo 0)"
        has_previous_lock=1
      fi
      if (( has_previous_lock )) && [[ "$previous_lock" =~ ^[0-9]+$ ]] && (( lock_waits >= previous_lock )); then
        lock_delta=$(( lock_waits - previous_lock ))
        if (( lock_delta > 0 )); then
          emit_alert "lock_waits" WARNING "MySQL 出现行锁等待" "最近一个检查周期新增 ${lock_delta} 次行锁等待，累计 ${lock_waits} 次"
        else
          clear_alert "lock_waits" "MySQL 行锁等待已恢复"
        fi
      fi
      if (( ! DRY_RUN )); then
        printf '%s\n' "$lock_waits" > "$STATE_DIR/lock_waits.prev"
      fi
    fi

    slow_log_file="$(db_query "SELECT @@slow_query_log_file" 2>/dev/null || true)"
    if [[ -n "$slow_log_file" ]]; then
      if [[ "$slow_log_file" != /* ]]; then
        datadir="$(db_query "SELECT @@datadir" 2>/dev/null || true)"
        slow_log_file="${datadir%/}/${slow_log_file}"
      fi
      if [[ -r "$slow_log_file" ]]; then
        TODAY_SLOW_QUERY="$(count_today_slow_queries "$slow_log_file")"
      else
        log "WARN 无法读取慢查询日志: $slow_log_file"
      fi
    fi
  fi

  # A high buffer-pool occupancy is the expected steady state: InnoDB fills
  # free pages with hot data. Alert on real pressure instead: pages evicted
  # while waiting for a free slot, or a drop in the logical-read hit rate.
  buffer_status="$(db_query "SHOW GLOBAL STATUS WHERE Variable_name IN ('Innodb_buffer_pool_pages_total','Innodb_buffer_pool_pages_free','Innodb_buffer_pool_pages_data','Innodb_buffer_pool_wait_free','Innodb_buffer_pool_reads','Innodb_buffer_pool_read_requests')" 2>/dev/null || true)"
  if [[ -n "$buffer_status" ]]; then
    pages_total="$(awk '$1 == "Innodb_buffer_pool_pages_total" { print $2 }' <<< "$buffer_status")"
    pages_free="$(awk '$1 == "Innodb_buffer_pool_pages_free" { print $2 }' <<< "$buffer_status")"
    pages_data="$(awk '$1 == "Innodb_buffer_pool_pages_data" { print $2 }' <<< "$buffer_status")"
    wait_free="$(awk '$1 == "Innodb_buffer_pool_wait_free" { print $2 }' <<< "$buffer_status")"
    pool_reads="$(awk '$1 == "Innodb_buffer_pool_reads" { print $2 }' <<< "$buffer_status")"
    pool_read_requests="$(awk '$1 == "Innodb_buffer_pool_read_requests" { print $2 }' <<< "$buffer_status")"
    if [[ "$pages_total" =~ ^[0-9]+$ && "$pages_free" =~ ^[0-9]+$ && "$pages_data" =~ ^[0-9]+$ \
      && "$wait_free" =~ ^[0-9]+$ && "$pool_reads" =~ ^[0-9]+$ && "$pool_read_requests" =~ ^[0-9]+$ ]] \
      && (( pages_total > 0 && pool_read_requests > 0 )); then
      buffer_pct="$(awk -v data="$pages_data" -v total="$pages_total" 'BEGIN { printf "%.2f", data * 100 / total }')"
      hit_pct="$(awk -v reads="$pool_reads" -v requests="$pool_read_requests" 'BEGIN { printf "%.4f", (1 - reads / requests) * 100 }')"

      wait_delta=0
      if [[ -f "$STATE_DIR/buffer_pool_wait_free.prev" ]]; then
        previous_wait="$(cat "$STATE_DIR/buffer_pool_wait_free.prev" 2>/dev/null || echo 0)"
        if [[ "$previous_wait" =~ ^[0-9]+$ ]] && (( wait_free >= previous_wait )); then
          wait_delta=$(( wait_free - previous_wait ))
        fi
      fi
      if (( ! DRY_RUN )); then
        printf '%s\n' "$wait_free" > "$STATE_DIR/buffer_pool_wait_free.prev"
      fi

      buffer_pressure=""
      if (( wait_delta >= BUFFER_POOL_WAIT_FREE_DELTA_WARN )); then
        buffer_pressure="最近一个检查周期新增等待空闲页 ${wait_delta} 次（阈值 ${BUFFER_POOL_WAIT_FREE_DELTA_WARN}）"
      fi
      if (( pool_read_requests >= 10000 )) \
        && awk -v hit="$hit_pct" -v limit="$BUFFER_POOL_HIT_WARN_PERCENT" 'BEGIN { exit !(hit < limit) }'; then
        if [[ -n "$buffer_pressure" ]]; then
          buffer_pressure+="；"
        fi
        buffer_pressure+="命中率 ${hit_pct}% 低于 ${BUFFER_POOL_HIT_WARN_PERCENT}%"
      fi

      if [[ -n "$buffer_pressure" ]]; then
        buffer_hits="$(bump_hits buffer_pool)"
        if (( buffer_hits >= BUFFER_POOL_CONSECUTIVE )); then
          emit_alert "buffer_pool" WARNING \
            "Buffer pool 出现真实压力" \
            "使用率: ${buffer_pct}%（仅作参考，不作为告警条件）
命中率: ${hit_pct}%
${buffer_pressure}
缓存页: 总计 $(format_number "$pages_total") / 空闲 $(format_number "$pages_free") / 数据页 $(format_number "$pages_data")
等待空闲页累计: $(format_number "$wait_free")" \
            "$buffer_hits"
        else
          log "Buffer pool 压力命中 ${buffer_hits}/${BUFFER_POOL_CONSECUTIVE}：${buffer_pressure}"
        fi
      else
        clear_alert "buffer_pool" "Buffer pool 压力已恢复（使用率 ${buffer_pct}%，命中率 ${hit_pct}%，等待空闲页增量 ${wait_delta}）"
      fi
    fi
  fi
fi

disk_pct="$(df -P "$APP_DIR" | awk 'NR == 2 { gsub(/%/, "", $5); print $5 }')"
if [[ "$disk_pct" =~ ^[0-9]+$ ]]; then
  if (( disk_pct >= DISK_MAX_PERCENT )); then
    disk_level=WARNING
    if (( disk_pct >= 90 )); then disk_level=CRITICAL; fi
    emit_alert "disk" "$disk_level" "磁盘使用率过高" "数据盘使用率 ${disk_pct}%，阈值 ${DISK_MAX_PERCENT}%"
  else
    clear_alert "disk" "磁盘使用率已恢复"
  fi
fi

inode_pct="$(df -Pi "$APP_DIR" | awk 'NR == 2 { gsub(/%/, "", $5); print $5 }')"
if [[ "$inode_pct" =~ ^[0-9]+$ ]]; then
  if (( inode_pct >= DISK_MAX_PERCENT )); then
    emit_alert "inode" WARNING "磁盘 inode 使用率过高" "inode 使用率 ${inode_pct}%，阈值 ${DISK_MAX_PERCENT}%"
  else
    clear_alert "inode" "磁盘 inode 使用率已恢复"
  fi
fi

latest_backup="$(find "$BACKUP_DIR" -maxdepth 1 -type f -name 'access_asset-*.sql.gz' -printf '%T@ %p\n' 2>/dev/null | sort -nr | head -n 1 | cut -d' ' -f2- || true)"
if [[ -z "$latest_backup" ]]; then
  emit_alert "backup_missing" CRITICAL "没有可用的数据库备份" "在 ${BACKUP_DIR} 未找到 access_asset-*.sql.gz"
else
  clear_alert "backup_missing" "数据库备份已恢复"
  backup_mtime="$(stat -c %Y "$latest_backup")"
  backup_size="$(stat -c %s "$latest_backup")"
  backup_age_hours=$(( ( $(date +%s) - backup_mtime ) / 3600 ))
  if (( backup_age_hours > BACKUP_MAX_AGE_HOURS )); then
    emit_alert "backup_stale" CRITICAL "数据库备份过期" "最新备份 $(basename "$latest_backup") 已 ${backup_age_hours} 小时，阈值 ${BACKUP_MAX_AGE_HOURS} 小时"
  else
    clear_alert "backup_stale" "数据库备份时间已恢复"
  fi
  if (( backup_size < MIN_BACKUP_BYTES )); then
    emit_alert "backup_size" CRITICAL "数据库备份文件异常偏小" "最新备份 $(basename "$latest_backup") 仅 ${backup_size} 字节"
  else
    clear_alert "backup_size" "数据库备份大小已恢复"
  fi
  if ! gzip -t "$latest_backup" 2>/dev/null; then
    emit_alert "backup_integrity" CRITICAL "数据库备份完整性校验失败" "gzip -t 无法通过: $latest_backup"
  else
    clear_alert "backup_integrity" "数据库备份完整性已恢复"
  fi
fi

if [[ -f "$BACKUP_DIR/backup.log" ]]; then
  cutoff="$(date -u -d '48 hours ago' '+%Y-%m-%dT%H:%M:%SZ')"
  recent_error="$(awk -v cutoff="$cutoff" '$1 >= cutoff && tolower($0) ~ /error/ { line=$0 } END { print line }' "$BACKUP_DIR/backup.log")"
  if [[ -n "$recent_error" ]]; then
    emit_alert "backup_log" CRITICAL "最近 48 小时有备份失败记录" "$recent_error"
  else
    clear_alert "backup_log" "备份日志未发现最近 48 小时的错误"
  fi
fi

health="$(curl -fsS --max-time 5 http://127.0.0.1:5387/actuator/health 2>/dev/null || true)"
if [[ "$health" == *'"status":"UP"'* ]]; then
  clear_alert "app_health" "应用健康检查已恢复"
else
  emit_alert "app_health" WARNING "应用健康检查异常" "http://127.0.0.1:5387/actuator/health 未返回 UP"
fi

flush_notifications
