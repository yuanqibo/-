# 资产数据库告警

`scripts/db-alert-check.sh` 每 5 分钟执行一次只读巡检，只监控主机和 MySQL 的资源使用情况。异常和恢复会合并成一条飞书消息；同一指标连续 2 次超过阈值才告警，避免瞬时抖动。

## 检查项

| 指标 | 默认阈值 | 说明 |
|------|---------:|------|
| 主机 CPU | 85% | 1 秒采样 |
| 主机内存 | 80% | 按 `MemAvailable` 计算 |
| MySQL CPU | 80% | `mysqld` 进程占单核的百分比 |
| MySQL 内存 | 60% | `mysqld` 进程 RSS 占总内存 |
| 磁盘使用率 | 80% | 应用所在分区 |
| Buffer pool 使用率 | 85% | 数据页 / 总页数 |
| MySQL 连接 | — | 无法连接时立即告警 |

默认连续 2 次（约 10 分钟）超过阈值才发送告警；指标恢复后发送恢复消息。

## 消息格式

异常示例：

```text
MySQL 告警
时间: 2026-12-04 10:30:00
主机: 172.20.230.29:3306
数据库: access_asset
异常: 2 项

1. 主机 CPU 使用率过高
当前: 86.2%
阈值: 85%
连续命中: 2 次（约 10 分钟）

2. Buffer pool 使用率过高
当前: 91.3%
阈值: 85%
连续命中: 2 次（约 10 分钟）
```

恢复示例：

```text
MySQL 告警
时间: 2026-12-04 10:40:00
主机: 172.20.230.29:3306
数据库: access_asset
恢复: 2 项

1. 主机 CPU 使用率已恢复（当前 42.1%）
2. Buffer pool 使用率已恢复（当前 43.7%）
```

## 阈值取值

当前服务器为 2 核 CPU、3.9GB 内存、97GB 磁盘；日常负载约为 CPU 1.5%、内存 48%、Buffer pool 使用率 44%。默认阈值在此基线上预留了余量：

- 主机 CPU 85%、MySQL CPU 80%（单核）：批量导入时可能短时升高，连续 2 次可以过滤瞬时峰值。
- 主机内存 80%、MySQL 内存 60%：单机内存较小，80% 时仍保留约 780MB 可用内存。
- 磁盘 80%：当前 25%，剩余约 19GB 时预警。
- Buffer pool 85%：当前 44%，用于提示缓存容量接近上限。

所有阈值都可以在 `db-alert.env` 中调整。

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
HOST_CPU_WARN_PERCENT=85
HOST_MEM_WARN_PERCENT=80
MYSQL_CPU_WARN_PERCENT=80
MYSQL_MEM_WARN_PERCENT=60
DISK_MAX_PERCENT=80
BUFFER_POOL_WARN_PERCENT=85
ALERT_CONSECUTIVE=2
ALERT_COOLDOWN_MINUTES=30
CHECK_INTERVAL_MINUTES=5
DISPLAY_DB_HOST=
```

`DISPLAY_DB_HOST` 只影响告警消息里的“主机”展示，实际连接仍使用 `DATABASE_URL`。留空时自动取本机第一个内网 IP。

3. 干跑和测试：

```bash
/opt/asset-portal/scripts/db-alert-check.sh --dry-run
/opt/asset-portal/scripts/db-alert-check.sh --test
```

如果机器人启用了“签名校验”，把签名密钥填入 `FEISHU_WEBHOOK_SECRET`；如果未启用则留空。

4. 安装每 5 分钟任务：

```bash
/opt/asset-portal/scripts/db-alert-check.sh --install-cron
crontab -l | grep db-alert-check
```

## 日志和状态

- `db-alerts/alert.log`：检查与告警记录
- `db-alerts/cron.log`：cron 输出
- `db-alerts/state/`：告警去重和恢复状态

告警脚本只读取 `/proc`、`df` 和 MySQL 状态变量，不写数据库、不锁表。
