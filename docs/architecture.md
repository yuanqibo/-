# 项目架构规范

> 文档基线：`b305430`（2026-12-08）。本文档描述当前代码的实际分层和运行机制；部署只发布 JAR，生产机上的历史文档副本不作为依据。

## 标准技术栈

- 前端：Node.js 16.20.2、npm 8.19.4、Vue 3、TypeScript、Vite、Vue Router、Element Plus
- 后端：Java 17、Spring Boot 3、Spring Web、Spring JDBC
- 数据库：MySQL 8.4
- 身份与权限：ECP 前端 SDK 与 Java SDK

Vite 只负责前端开发和构建。业务规则、权限校验和持久化必须由 Java 服务负责，浏览器不能直接访问数据库，也不能把本地存储作为业务数据源。

Node.js 与 npm 版本由 `.nvmrc`、`.node-version`、`package.json`、根目录 `pom.xml` 和 `Dockerfile.build` 共同约束。修改版本时必须一次性同步这些文件，禁止不同构建入口使用不同运行时。

根目录 `pom.xml` 同时是 Maven 父工程和聚合工程。标准发布构建必须按“Vite 生成 `frontend-dist` → Spring Boot 复制静态资源 → JAR 打包 → 复制为根目录 `dist` 文件”的顺序执行，禁止让后端打包依赖工作区里上一次残留的前端产物。

## 前端分层

```text
src/
  core/                 应用级能力，例如登录上下文、路由和启动配置
  shared/               与业务无关的通用能力，例如 HTTP 客户端和基础组件
  features/<domain>/    按业务域组织的 API、composables、components 和页面
  views/                路由页面入口
```

当前业务域包括 `assets`、`approvals`、`dashboard`、`employees`、`organization`、`audit`、`system-settings` 和 `help`。`features/help/SystemManualDialog.vue` 在构建时以 `?raw` 方式内联 `docs/系统操作手册_审阅稿.md`；操作手册不是外部链接，修改文档后必须重新构建并发布 JAR 才能在系统内生效。

业务界面使用 Vue 单文件组件和 Composition API。业务组件通过 `features/<domain>/api` 访问 Java API，通过 composable 管理页面状态；组件内不得散落 `fetch`，不得使用 HTML 字符串、`innerHTML`、`querySelector` 或全局 DOM 事件驱动业务交互。

当前实现状态：

- 所有已配置菜单项均由 Vue SFC 或 ECP SDK 原生工作台承载，业务菜单不再指向通用旧入口。操作日志位于 `/system/audit-logs`，由 `features/audit` 承载。
- 业务域位于 `src/features/assets`、`approvals`、`dashboard`、`employees`、`organization` 和 `system-settings`。
- `src/portal/app.ts`、`PortalView`、`PortalShell` 及临时挂载桥已经删除。
- API 请求统一经过 `src/shared/api/http.ts`，ECP Bearer 会话在该层注入。
- ECP 账号管理 workspace 由 SDK 直接注册 `/workspace` 路由并作为完整页面渲染，不再经过本地页面壳或 iframe 桥接。
- `vue-tsc --noEmit` 同时校验 TypeScript 与 Vue 模板类型。
- 资产列表通过 SSE 信号加增量接口保持同步；命令完成后先更新本地行，再以提交后的快照校准，避免旧快照覆盖新状态。
- 资产编辑命令分为单条 `edit` 和批量 `batch-edit`：`edit` 一次只接受 1 个资产，`batch-edit` 只接受 `company`、`department`、`location`、`custodian`、`category`、`brand`、`ownerCompany`、`purchaseDate`、`purchaseMethod`、`unit`、`note`，避免多选误写名称、型号、序列号、金额、租金和财务系统编码等标识或金额字段。
- 资产编辑/批量修改弹窗使用响应式栅格：宽屏三列，`≤1180px` 两列，`≤560px` 单列；弹窗高度受视口约束，正文独立滚动、底部操作区固定，避免窄屏或侧边栏展开时字段和按钮被截断。
- 标签二维码内容由 `assetLabelScanText` 统一生成，包含资产编码、资产名称、序列号（有值时）和资产位置（有值时）。

## 后端分层

```text
backend/src/main/java/team/acg/access/assets/
  <domain>/Controller    HTTP 参数、响应和权限入口
  <domain>/Service       业务规则与事务边界
  <domain>/Repository    Spring JDBC 和 MySQL 持久化
  approval/              ECP 审批发起、决策、回调幂等和状态校准
  audit/                 请求级操作日志、动作目录、保留清理和 CSV 导出
  feishu/                飞书 H5 签名、动作提醒和盘点提醒
  asset/AssetChangeStream 资产变更 SSE 广播
```

Controller 不直接实现持久化逻辑；Repository 不处理页面展示状态。所有写操作必须经过 Java 权限守卫、输入校验和领域服务。生产数据使用 MySQL，H2 只用于自动化测试。

## 运行时同步与缓存

资产目录读取分为三层：

1. `GET /api/assets` 返回按当前身份裁剪的目录快照和 `version` 修订时间；`AssetResponseCompactor` 去掉不回传给前端的大型历史字段。
2. `GET /api/assets/changes?since=...` 只返回修订时间之后变化的行；非管理员不使用增量，直接重读其可见范围内的快照。
3. `GET /api/assets/events` 是 SSE 信号流，只广播 `assets-changed`，不携带资产数据。`AssetChangeStream` 在事务提交后发布，150ms 去抖合并批量写入，20 秒心跳，连接最长 30 分钟。

前端 `features/assets/composables/useAssets.ts` 以 SSE 为快路径，3 秒增量兜底、10 秒业务数据刷新、60 秒全量对账；命令完成后保留 15 秒本地保护窗口，增量重叠 10 秒避免提交边界漏行。移动端 WebView 隐藏时仍保留 15 秒/30 秒的慢速刷新，并在用户再次交互时立即刷新。请求超过 45 秒未完成视为废弃，避免 WebView 暂停定时器后永久锁死。

ECP 人员和组织目录通过 `EcpSelectableDirectoryService` 缓存快照；过期后返回旧快照并在后台预取，列表渲染不等待远程目录。跨标签页的资产变更通过 `BroadcastChannel` 和 `localStorage` 通知，不能依赖页面可见性事件。

## 审计日志

`AuditLogInterceptor` 对 `/api` 请求统一记录操作人、角色、模块、动作、对象、成功/失败、失败原因、HTTP 状态、耗时、来源 IP、User-Agent、请求方法和路径；`AuditActionCatalog` 负责把方法和路径映射为业务动作。登录和登出由前端显式调用 `/api/system/audit-logs/events/login|logout` 记录。

日志写入失败不得影响业务请求。`AuditLogRetentionScheduler` 默认保留 30 天，每天 03:15 清理；`AuditLogController` 支持筛选、分页、模块列表和最多 50000 行的 CSV 导出。查看权限为 `asset:audit_log:view`。

## 审批路由与预占

审批来源按 OA、ECP、系统内流程的顺序选择：

- `OA_APPROVAL_ENABLED=true` 且请求类型在 `oa-approval.workflows` 中有 `workflow-id` 和 `detail-table` 时走 OA。OA 审批由定时任务轮询，归档状态以 `WorkflowService` 的当前节点和审批日志为准；网关状态滞后时，`OaApprovalStateService` 用已确认的归档结果覆盖旧状态，且不允许后续轮询回退。
- 否则 `APPROVAL_INTEGRATION_ENABLED=true` 时走 ECP；回调按 `eventId` 去重，再用 `approvalNo` 查询平台详情校准。
- 两者都未覆盖时由系统内流程处理；员工自助的即时业务可自动审批。

领用和借用申请提交后会预占资产（`领用审批中`/`借用审批中`），其他申请不能重复选择；驳回、取消或撤回时释放预占。审批通过后只执行本申请预占的资产，避免审批期间资产被其他单据占用。

## 通知

`AssetActionNotificationService` 在事务提交后异步发送飞书动作提醒，覆盖退库、借用、借用归还、交接发起/完成/退回/取消。收件人邮箱优先取业务单据中的使用人/接收人，缺失时从 ECP 目录解析；解析失败只记录日志，不阻塞资产命令。管理员直接从资产列表发起的退库属于台账操作，不发送提醒；只有员工自助退库才通知使用人。

飞书提醒使用应用凭据发送卡片，点击后通过 H5/应用链接进入对应业务页面。动作提醒和盘点提醒的凭据可独立配置，未配置时复用 `FEISHU_H5_APP_ID`/`FEISHU_H5_APP_SECRET`。

动作提醒的收件人由 `AssetCategoryNotifyResolver` 在发送前解析，配置键为 `assetCategoryNotifyConfigV1`，规则结构为 `{ categoryIds[], categoryNames[], recipients[], notifyTypes[], inheritChildren }`；一条规则可同时覆盖多个分类，旧版单分类字段 `categoryId`/`categoryName` 仍可读取。资产记录只保存分类短名称，解析时优先用资产载荷中的 `categoryId`/`catalogId`，缺失时再按名称匹配分类树；因此同名分类不会互相误投。命中本分类后按 `inheritChildren` 沿父级向上查找最近一条规则；完全没有分类规则时保留原有审批/运营管理员兜底，命中规则但 `notifyTypes` 不含当前类型时不发送。一次通知涉及多个分类和收件人时，服务按收件人拆分资产明细，避免把无权限的分类信息发给对方。配置读取或解析失败只记录警告并回退管理员，不阻塞资产命令；员工本人的业务结果通知仍然单独发送。

## 容量与性能边界

- 资产目录总量上限 10000 条；单次导入和全量替换最多 5000 行；单次资产命令最多 500 个资产 ID。
- 资产快照按批写入；`V3__PerformanceIndexes` 为操作、盘点、维修、合同和处置记录增加查询索引。
- 审计日志单次导出最多 50000 条，默认保留 30 天。
- 资产列表大查询走增量；只有删除、撤销入库等会增删目录行的动作需要全量快照。

审批域保持现有前端 API 契约：Java 以业务请求 `id` 作为 `bizNo`，调用 ECP `startByTemplate` 后保存 `approvalNo`；持有 `approvalNo` 的审批决策按该编号提交，启用集成前产生的存量单据继续按原流程完成。ECP 回调是状态同步触发器，不直接信任回调中的审批结果，而是持久化事件后重新查询平台详情。`APPROVED` 只在事务内执行一次现有资产命令，定时校准负责补偿遗漏回调。

## API 约定

- 前端统一使用 `src/shared/api/http.ts`，自动携带 ECP Bearer 会话。
- API 使用 `/api/<domain>` 路径，JSON 字段保持稳定的 TypeScript/Java 类型契约。
- 列表遵循现有 Java API 契约：目录类接口使用服务端查询和分页；资产与业务快照接口返回当前可见范围后，由 Vue composable 完成页面筛选和分页。迁移阶段不得为追求形式统一擅自改变这些契约。
- 非 2xx 响应由统一客户端转换为 `ApiError`，页面必须提供错误和重试状态。
- 权限以 Java 服务端判断为准，前端权限控制只用于交互展示。

## 迁移完成标准

一个业务域只有同时满足以下条件才算完成标准化：

1. 页面由 Vue SFC 渲染，不依赖 `innerHTML` 或 `querySelector` 驱动业务交互。
2. 请求集中在 feature API 层，页面没有散落的 `fetch`。
3. 查询、加载、错误、空数据和分页状态完整。
4. Java API 负责权限、校验和持久化，生产存储为 MySQL。
5. `npm run typecheck`、`npm run validate:authz`、`npm run build` 和 `npm run test:backend` 通过。
