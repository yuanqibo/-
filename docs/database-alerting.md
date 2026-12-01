# 资产数据库告警

`scripts/db-alert-check.sh` 每 5 分钟执行一次只读巡检，异常通过飞书群自定义机器人发送。每次巡检把所有需要通知的异常和恢复合并成一条消息；同一告警默认 30 分钟内不重复，恢复时在汇总消息中列出。

## 消息格式

```text
[资产数据库告警] acc-zc | 2 项异常
时间: 2026-12-01 15:45:24 CST

异常:
1. [CRITICAL] 数据库备份过期
   最新备份 access_asset-20261129-183001.sql.gz 已 111 小时，阈值 110 小时
2. [WARNING] 磁盘使用率过高
   数据盘使用率 85%，阈值 80%
```

恢复消息：

```text
[资产数据库告警][恢复] acc-zc | 2 项恢复
时间: 2026-12-01 15:50:02 CST

恢复:
1. 数据库备份时间已恢复
2. 磁盘使用率已恢复
```

## 检查项

- MySQL 无法连接（连续检查失败即告警）
- 连接数超过 `max_connections` 的 80%
- 数据库磁盘使用率超过 80%（90% 升级为紧急）
- 磁盘 inode 使用率超过 80%
- 最新 `access_asset-*.sql.gz` 备份超过 110 小时、文件小于 100KB 或 gzip 校验失败
- 备份日志最近 48 小时出现 ERROR
- 最近一个检查周期新增慢查询达到 10 条
- 最近一个检查周期出现新的 InnoDB 行锁等待
- 应用 `/actuator/health` 未返回 UP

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
```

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
