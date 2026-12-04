# 资产数据库告警

`scripts/db-alert-check.sh` 每 5 分钟执行一次只读巡检，异常通过飞书群自定义机器人发送。每次巡检把所有需要通知的异常和恢复合并成一条消息；同一告警默认 30 分钟内不重复，恢复时在汇总消息中列出。Buffer pool 使用率需要连续 2 次超过阈值才告警，避免瞬时抖动误报。

## 消息格式

```text
MySQL 告警
时间: 2026-12-01 15:45:24
主机: 172.20.230.29:3306
数据库: access_asset
主机 CPU: 12.3%
主机内存: 39.7%（6.2 GB / 15.6 GB）
MySQL CPU: 1.8%（单核）
MySQL 内存: 512.0 MB（3.2%）
异常: 2 项

1. MySQL 信息: Buffer pool 使用率连续 2 次超过 85%
当前使用率: 86.32%
告警阈值: 85%
连续命中: 2 次（约 10 分钟）
缓存页: 总计 8,192 / 空闲 1,120 / 数据页 7,072

2. MySQL 信息: 磁盘使用率过高
数据盘使用率 85%，阈值 80%
连续命中: 1 次（约 5 分钟）

今日慢查询: 42 条
```

恢复消息：

```text
MySQL 告警
时间: 2026-12-01 15:50:02
主机: 172.20.230.29:3306
数据库: access_asset
主机 CPU: 8.1%
主机内存: 38.9%（6.1 GB / 15.6 GB）
MySQL CPU: 0.6%（单核）
MySQL 内存: 510.2 MB（3.2%）
恢复: 2 项

1. Buffer pool 使用率已恢复（当前 72.96%）
2. 磁盘使用率已恢复

今日慢查询: 42 条
```

## 检查项

- MySQL 无法连接（连续检查失败即告警）
- 连接数超过 `max_connections` 的 80%
- InnoDB Buffer pool 使用率连续 2 次达到 85%（按数据页 / 总页数计算）
- 数据库磁盘使用率超过 80%（90% 升级为紧急）
- 磁盘 inode 使用率超过 80%
- 最新 `access_asset-*.sql.gz` 备份超过 110 小时、文件小于 100KB 或 gzip 校验失败
- 备份日志最近 48 小时出现 ERROR
- 最近一个检查周期新增慢查询达到 10 条
- 最近一个检查周期出现新的 InnoDB 行锁等待
- 应用 `/actuator/health` 未返回 UP

消息末尾的“今日慢查询”按北京时间当天统计慢查询日志中的 `# Time:` 条目，仅用于展示，不单独触发告警；慢查询突增仍以上一检查周期的 `Slow_queries` 增量为准。

主机 CPU 和 MySQL CPU 使用 1 秒采样计算；MySQL CPU 是 `mysqld` 进程占单个核心的百分比，可能超过 100%。MySQL 内存取 `mysqld` 进程的 RSS。资源指标只随告警消息展示，不额外触发告警。

当前备份是每周日/周三各一次，正常最长间隔 96 小时，因此 `BACKUP_MAX_AGE_HOURS` 默认 110，留出余量；改成每日备份后应收紧到 30 左右。

## 配置飞书

1. 在目标飞书群添加“自定义机器人”，复制 Webhook 地址。
2. 在服务器创建 `/opt/asset-portal/db-alert.env`，权限 600：

```bash
install -m 600 /dev/null /opt/asset-portal/db-alert.env
vi /opt/asset-portal/db-alert.env
```

填入：

```text
FEISHU_WEBHOOK_URL='https://open.feishu.cn/open-apis/bot/v2/hook/...'
FEISHU_WEBHOOK_SECRET=
BACKUP_MAX_AGE_HOURS=110
MIN_BACKUP_BYTES=100000
DISK_MAX_PERCENT=80
CONN_MAX_PERCENT=80
SLOW_QUERY_DELTA_WARN=10
ALERT_COOLDOWN_MINUTES=30
CHECK_INTERVAL_MINUTES=5
BUFFER_POOL_WARN_PERCENT=85
BUFFER_POOL_CONSECUTIVE=2
DISPLAY_DB_HOST=
```

`DISPLAY_DB_HOST` 只影响告警消息里的“主机”展示，实际连接仍使用 `DATABASE_URL`。留空时自动取本机第一个内网 IP；如果 MySQL 只监听 `127.0.0.1`，告警中的地址仅用于定位服务器，不代表数据库端口对外开放。

3. 干跑和测试：

```bash
/opt/asset-portal/scripts/db-alert-check.sh --dry-run
/opt/asset-portal/scripts/db-alert-check.sh --test
```

如果机器人启用了“签名校验”，把签名密钥填入 `FEISHU_WEBHOOK_SECRET`；如果未启用则留空。Webhook 地址建议用单引号包住。

4. 安装每 5 分钟任务：

```bash
/opt/asset-portal/scripts/db-alert-check.sh --install-cron
crontab -l | grep db-alert-check
```

## 日志和状态

- `db-alerts/alert.log`：检查与告警记录
- `db-alerts/cron.log`：cron 输出
- `db-alerts/state/`：告警去重和恢复状态

告警脚本只执行 `SELECT 1`、`SHOW GLOBAL STATUS`、`df`、读取备份和 `curl` 健康检查，不写数据库、不锁表。
