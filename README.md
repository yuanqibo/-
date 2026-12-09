# Asset Platform

企业资产管理平台，采用 Vue 3 + Vite 前端和 Spring Boot Java 后端。Java 服务负责 ECP 身份与权限、资产生命周期命令、审批、盘点、耗材、维修、合同、配置校验和数据持久化；前端负责页面展示与交互。

> 文档基线：`b305430`（2026-12-08）。本文档与代码同版本维护。生产部署只发布 JAR，服务器目录中的历史 README 和 `frontend-dist` 不作为当前版本或配置依据。

## 环境要求

- Node.js 16.20.2、npm 8.19.4（本地、Maven 与 Docker 前端构建统一版本）
- Java 17
- Maven 3.9
- MySQL 8.4（生产环境）

公司 ECP 前端与 Java SDK 制品保存在 `vendor/`，构建时不依赖浏览器登录态或外部 Nexus 凭据。

仓库根目录的 `pom.xml` 用于公司 GitLab Maven 发布模板。Maven 在 `package` 阶段生成前端 `frontend-dist/`，将其打入 Spring Boot JAR，并把最终可执行 JAR 复制为仓库根目录的 `dist` 文件，以兼容公司发布平台的默认目标文件。后端工程位于 `backend/pom.xml`，生产 Dockerfile 使用公司 Java 17 运行镜像加载该文件。

GitLab 项目变量需要与公司 Maven 模板匹配：

```text
JDK_VERSION=17.0.10
ARTIFACT_PATH=dist
```

如果 Runner 仍固定为 JDK 8，Spring Boot 3 / Java 17 后端无法在 Maven 阶段编译。

## 本地运行

```bash
nvm use
npm ci
npm run build:all
npm run start:dev
```

访问 [http://127.0.0.1:5387](http://127.0.0.1:5387)。`start:dev` 与生产环境一样启用 ECP，并要求从环境变量提供 ECP 密钥；启动前还需配置可访问的 MySQL 数据库。仅自动化测试可使用显式的 `ALLOW_UNAUTHENTICATED_TEST_MODE=true`，该模式不得用于共享环境。

单独运行前端开发服务器：

```bash
npm run dev
```

## 验证

首次运行 Playwright 前安装项目锁定版本对应的 Chromium：

```bash
npx playwright install chromium
```

完整质量验收命令：

```bash
npm run typecheck
npm run validate:authz
npm run build
npm run test:unit
npm run test:e2e
npm run test:backend
```

`npm run test:frontend` 会依次执行 Vitest 单元测试和 Playwright 桌面端、移动端回归测试。

## 生产配置

复制 `.env.example` 并通过部署系统注入实际密钥。生产环境必须启用 ECP SDK：

```text
ECP_SDK_ENABLED=true
ECP_APP_SECRET=...
# Enable native Feishu mobile scanning. The app secret is server-only; never use VITE_ for it.
FEISHU_H5_ENABLED=true
FEISHU_H5_APP_ID=cli_...
FEISHU_H5_APP_SECRET=...
# 当前生产不使用 ECP 原生审批；仅当未配置 OA 的类型需要走 ECP 审批时再开启
APPROVAL_INTEGRATION_ENABLED=false
APPROVAL_TEMPLATE_CODE=
# 当前生产使用 OA 审批：资产领用、资产处置在 OA 发起并轮询归档状态。
# OA 支持的类型优先走 OA；未配置 OA 的类型才会回退到 ECP 原生审批或系统内审批。
OA_APPROVAL_ENABLED=true
OA_APPROVAL_WORKFLOW_ID=602
OA_APPROVAL_DETAIL_TABLE=formtable_main_38_dt1
OA_APPROVAL_DISPOSAL_WORKFLOW_ID=1028
OA_APPROVAL_DISPOSAL_DETAIL_TABLE=formtable_main_40_dt1
PUBLIC_BASE_URL=https://assets.example.com
# 可选；不配置时使用 PUBLIC_BASE_URL + /api/ecp/approval/callback
APPROVAL_CALLBACK_URL=
ECP_SDK_PERMISSION_ENABLED=false
ASSET_PORTAL_SYSTEM_CONFIG_ENCRYPTION_KEY=...
# 操作日志保留天数，默认 30；每天 03:15 清理过期记录
AUDIT_LOG_RETENTION_DAYS=30
# 飞书动作提醒（退库、借用、借用归还、交接等）；留空时复用 FEISHU_H5 应用凭据
FEISHU_ACTION_NOTIFY_ENABLED=true
FEISHU_ACTION_NOTIFY_APP_ID=
FEISHU_ACTION_NOTIFY_APP_SECRET=
# 盘点提醒；留空时复用 FEISHU_H5 应用凭据
FEISHU_STOCKTAKE_NOTIFY_ENABLED=true
FEISHU_STOCKTAKE_NOTIFY_APP_ID=
FEISHU_STOCKTAKE_NOTIFY_APP_SECRET=
# 已与 AMS 切断关联；以下兼容开关必须保持 false
LEGACY_ASSET_SYNC_ENABLED=false
LEGACY_ASSET_OPERATION_PROXY_ENABLED=false
DATABASE_URL=jdbc:mysql://127.0.0.1:3306/access_asset?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=true&requireSSL=true
DATABASE_USER=asset
DATABASE_PASSWORD=...
```

移动端在飞书内使用“扫码查资产”时，后端会为当前 `PUBLIC_BASE_URL` 页面生成 H5 JSSDK 签名，并仅授权 `scanCode`。飞书开放平台应用中必须将该生产域名登记为可信域名；`PUBLIC_BASE_URL` 必须与手机实际访问的协议、域名和端口一致。`FEISHU_H5_APP_SECRET` 只配置在服务器 `/opt/asset-portal/.env`，不能提交到 Git，也不能定义为 `VITE_*` 变量。

`ASSET_PORTAL_SYSTEM_CONFIG_ENCRYPTION_KEY` 用于 Java 后端加密系统对接凭据，必须是 Base64 编码的 32 字节随机值。首次部署可用 `openssl rand -base64 32` 生成，后续必须保持不变并通过密钥管理系统注入，不能提交到 Git。

AMS 同步已停用：`LEGACY_ASSET_SYNC_ENABLED` 与 `LEGACY_ASSET_OPERATION_PROXY_ENABLED` 在生产环境均保持 `false`，系统不会定时拉取 AMS，也不会把领用、借用、归还或交接命令转发给 AMS。资产基础资料、生命周期命令、审批和操作履历全部由本系统维护。历史同步类配置仅为兼容保留，不需要配置 AMS 应用凭据。

资产位置只保存叶子节点短名称，例如 `19幢5楼`，不保存 `杭州公司 / 19幢5楼` 这类完整路径。位置目录树仍保留完整层级用于管理和选择；提交完整路径时系统会自动转换为唯一叶子短名称，未知位置或同名歧义位置会被拒绝。

`ECP_TENANT_ID` 是可选租户白名单；配置后 Java 会拒绝其他租户的有效令牌，不配置则按 ECP 会话本身解析用户与权限。`ECP_SDK_PERMISSION_SNAPSHOT_SIGNING_SECRET` 只在显式开启 `ECP_SDK_PERMISSION_ENABLED=true`、需要 SDK 签名快照权限切面时提供。默认生产模式使用 Java 后端基于 ECP session context 的 Bearer 权限守卫。

审批接入有三种来源，按以下顺序选择：OA 审批、ECP 原生审批、系统内审批。`OA_APPROVAL_ENABLED=true` 且请求类型已配置 `workflows` 时走 OA；否则在 `APPROVAL_INTEGRATION_ENABLED=true` 时走 ECP；两者都未覆盖时由系统内流程处理。OA 侧领用默认使用流程 `602`、明细表 `formtable_main_38_dt1`，处置默认使用流程 `1028`、明细表 `formtable_main_40_dt1`；新增其他类型必须在 `application.yml` 的 `oa-approval.workflows` 中显式配置，只有字段映射不会路由到 OA。

OA 审批由系统主动轮询，不依赖 OA 回调。归档状态以 OA `WorkflowService` 返回的节点和审批日志为准；网关状态滞后时，系统会以归档结果校准本地审批单，审批通过后才执行资产领域命令。ECP 原生审批启用时，Vue 仍调用原有 `/api/business-data` 接口，Java 使用 ECP SDK 发起和处理审批；`APPROVAL_TEMPLATE_CODE` 必须对应已发布模板，模板主表编码默认是 `MAIN`，可通过 `APPROVAL_MAIN_TABLE_CODE` 修改。回调地址必须能被 ECP 访问；回调先按 `eventId` 持久化去重，再以 `approvalNo` 查询平台详情校准状态。

## 审计与通知

操作日志位于 **系统 > 操作日志**，由 Java 拦截器统一记录登录、登出、资产、审批、盘点、处置、耗材、维修、合同和系统设置操作，并记录失败原因、来源 IP、耗时和请求路径。列表支持时间、模块、操作人、关键字和成功/失败筛选，默认每 10 秒自动刷新；导出为 CSV，单次最多 50000 条。默认保留 30 天，可用 `AUDIT_LOG_RETENTION_DAYS` 调整，清理任务每天 03:15 执行。权限码为 `asset:audit_log:view`，应用管理员和应用审计员默认具备。

飞书动作提醒在事务提交后异步发送，覆盖退库、借用、借用归还、交接发起/完成/退回/取消等场景；管理员直接从资产列表发起的退库不发送提醒，只有员工自助退库才通知使用人。盘点任务可按创建时的设置向参与员工发送站内和飞书提醒。`FEISHU_ACTION_NOTIFY_*` 与 `FEISHU_STOCKTAKE_NOTIFY_*` 未单独配置应用凭据时复用 `FEISHU_H5_APP_ID` / `FEISHU_H5_APP_SECRET`。提醒以飞书卡片发送，点击后进入应用内对应页面。

动作提醒的接收人可按资产分类配置：在 **资产 > 资产设置 > 资产分类** 点击 **飞书提醒设置**，为分类指定接收人、提醒范围和是否允许子分类继承。资产未命中本分类规则时，沿分类树向上取最近一级开启“子分类继承”的规则；没有任何分类规则时，继续发送给现有资产审批/运营管理员。分类规则存在但未勾选当前提醒类型时，该资产不发送提醒。同一批资产涉及多个分类时按收件人拆分，每人只看到自己负责分类下的资产明细。员工本人应收到的“申请已通过、请按时归还、交接完成”等结果通知不受影响。配置保存在系统配置 `assetCategoryNotifyConfigV1`，查看需 `asset:category_settings:view`，修改需 `asset:category_settings:update`。

## 实时同步与容量边界

资产目录变更通过 `/api/assets/events`（SSE）向在线客户端广播“已变更”信号，客户端再按自己的权限拉取 `/api/assets/changes` 增量；SSE 不携带资产数据，不会绕过可见范围。前端每 3 秒做一次增量兜底，每 60 秒全量对账；断线时指数退避重连。命令完成后本地状态保留 15 秒保护窗口，避免较早的目录快照把新状态覆盖回去。非管理员的可见范围变化较复杂，仍使用按权限裁剪的目录快照。

资产目录总量上限为 10000 条；单次导入、单次全量替换最多 5000 行；除导入类命令外，单次资产命令最多 500 个资产 ID。资产快照按批写入，Flyway `V3__PerformanceIndexes` 为操作、盘点、维修、合同和处置记录补充了查询索引。数据库资源告警与检查方法见 [数据库告警说明](docs/database-alerting.md)。

## 直接启动

直接启动：

```bash
npm run build:all
java -jar backend/target/access-assets-server-1.0.0.jar
```

健康检查：

```text
GET /actuator/health
```

## Docker

```bash
docker compose up -d --build
```

Compose 使用根目录的 `dist` 可执行 JAR 构建应用镜像，不会在服务器重复执行前端和 Maven 编译。服务器版 Compose 使用 host 网络连接 `DATABASE_URL` 指向的现有 MySQL，避免创建空数据库或迁移数据卷；Java 服务会在首次启动时自动创建缺失的业务表。生产部署必须在 `.env` 中提供数据库、ECP 和系统配置加密密钥。

## 目录

```text
backend/                 Spring Boot 服务、领域命令和测试
src/                     Vue 前端
authz/                   ECP 菜单、角色、权限和功能清单
public/assets/           页面使用的图片与导入模板
vendor/ecp-sdk/          ECP 前端 npm 制品
vendor/ecp-sdk-java/     ECP Java Maven 制品
scripts/                 SDK 安装、部署和更新脚本
```

前端按 `core/shared/features/views` 分层，所有业务路由由 Vue Router / ECP 菜单直接加载 Vue SFC。业务域请求集中在各自 `features/<domain>/api`，并统一经过 `src/shared/api/http.ts`；页面状态由 Composition API composable 管理。详细边界与 API 约定见 [项目架构规范](docs/architecture.md)。

Vue 标准化迁移已完成。首页、资产、入库、领用退库、借用归还、盘点、资产设置、审批、员工信息、组织架构、员工自助、系统对接和表单管理均已迁移到 Vue SFC，账号管理由 ECP SDK 原生 workspace 承载。资产导入、目录工作簿、批量操作、打印、盘点更新和员工自助签字配置也由 Vue/Element Plus 承载。历史 `src/portal/app.ts`、`PortalView`、`PortalShell` 和临时挂载桥已删除，不再保留原生 DOM 业务实现。

生产构建按 Vue、Element Plus、ECP SDK 和业务路由拆分。ECP 账号管理 workspace 自带的预构建 Web Component 仅在 `/workspace` 被访问时延迟加载，不进入普通业务页面的首屏包。

## 权限边界

- 生产身份与管理角色由 Java 根据 ECP 会话解析。
- Java 业务接口在 ECP 未启用时默认拒绝访问，不再以本地账号或环境变量授予管理员权限。
- 资产新增、导入、领用、退库、借用、归还、交接、编辑、删除及履历由 Java 命令执行。
- 用户和角色配置要求 `authz:app_role:assign`。
- 分类、位置、耗材、维修、合同及业务设置使用各自的细粒度 ECP 权限码。
- 资产日常写入只开放领域命令接口，不提供客户端整表覆盖接口。

## 部署脚本

首次安装 systemd 服务：

```bash
DATABASE_PASSWORD='...' \
ECP_APP_SECRET='...' \
ASSET_PORTAL_SYSTEM_CONFIG_ENCRYPTION_KEY='...' \
LEGACY_ASSET_SYNC_ENABLED=false \
LEGACY_ASSET_OPERATION_PROXY_ENABLED=false \
bash scripts/setup-server.sh
```

首次部署完成后，在服务器上执行一次生产加固（不会设置或输出数据库密码）：

```bash
SERVER_IP=172.20.230.29 bash scripts/harden-production.sh
```

发布使用当前干净提交构建的不可变 JAR；脚本会在本地运行授权校验、单元测试、E2E 和后端测试，然后原子切换服务器上的 `current.jar`：

```bash
scripts/deploy.sh 172.20.230.29
```

生产环境不再从 Git 拉取源码或在服务器上编译。数据库 schema 由 Flyway 管理；已有 `access_asset` 会自动 baseline，新数据库从 `V1__baseline_schema.sql` 创建。

线上前端资源打包在 JAR 的 `BOOT-INF/classes/static` 中，`application.yml` 的静态资源顺序为 `classpath:/static/,file:./frontend-dist/`，classpath 优先。因此判断线上页面版本应检查 `current.jar` 内的资源和 `git.properties`，不要依赖 `/opt/asset-portal/frontend-dist`；该目录可能保留旧构建产物。`scripts/deploy.sh` 只上传 JAR 并切换 `current.jar`，不会同步 `docs/`，生产机上的文档副本可能落后。
