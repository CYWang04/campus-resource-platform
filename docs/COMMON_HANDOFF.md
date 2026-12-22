# D 公共层开发与联调交接

2026-12-13 · `M1` 分支实现，待人工验收和受影响组评审。基线为 `M1@e290586`。前端界面、M2 申请审批、M3 工单流转均沿用原版。参考[需求评审](review/common/README.md)、[机器可读契约](../contracts/foundation.openapi.json)和[前端交接](M1_FRONTEND_HANDOFF.md)。

## 改动范围

| 能力 | 代码位置 | 本次交付 |
| --- | --- | --- |
| D1 身份与权限 | M2 的 [AuthController](../backend/m2/src/main/java/cn/edu/fudan/campus/m2/AuthController.java)、[RoleDirectory](../backend/m2/src/main/java/cn/edu/fudan/campus/m2/RoleDirectory.java) | 自定义角色、权限目录、版本校验、用户授权撤销、同会话生效、维修人员目录和角色审计 |
| D2 空间与座位 | M1 的 [resource](../backend/m1/src/main/java/cn/edu/fudan/campus/m1/resource) | 复用本地资源包。维修取消按工单 ID 留存结构化来源，原预约、申请与工单路由继续可用。M1 通知遇到确定的 400 或 409 时停止无效重放 |
| D3 通知 | M3 的 [NotificationCenter](../backend/m3/src/main/java/cn/edu/fudan/campus/m3/NotificationCenter.java)、[NotificationMailer](../backend/m3/src/main/java/cn/edu/fudan/campus/m3/NotificationMailer.java) | 站内去重、已读、发送领取与超时恢复、失败列表和手工重投。原工单服务仍在本地事务内写入消息 |
| D4 操作审计 | [公共数据结构](../backend/common/src/main/java/cn/edu/fudan/campus/common/AuditTrail.java)、[M1 汇总](../backend/m1/src/main/java/cn/edu/fudan/campus/m1/AuditController.java)、[M2 申请](../backend/m2/src/main/java/cn/edu/fudan/campus/m2/ApplicationAudit.java)、[M3 投递](../backend/m3/src/main/java/cn/edu/fudan/campus/m3/DeliveryAudit.java) | 通过工单、申请、预约编号查时间线。各库保存本地记录，M1 在读完本库后发出至多两次内部 HTTP 请求 |

## 公开接口

公开路径使用 `/api/v1` 前缀和原 Bearer 会话。成功响应沿用 `data` 与 `requestId`，失败读取 `code`、`message` 和 `requestId`。下表的路径省略前缀。现有登录、退出、本人信息和资源读写契约保持兼容。

| 方法和路径 | 所需权限 | 返回及页面注意事项 |
| --- | --- | --- |
| `GET /auth/admin/permissions` | `identity:manage` | 允许配置的权限名。管理权限本身不可二次委派 |
| `GET /auth/admin/users` | `identity:manage` | 用户、院系、启用状态、`roleIds`、`directPermissions`。不含密码、邮箱、令牌 |
| `GET /auth/admin/roles`、`POST /auth/admin/roles` | `identity:manage` | 新建时提交名称和权限集合，返回 ID 及版本。重名 409，未知权限 400 |
| `PUT /auth/admin/roles/{roleId}` | `identity:manage` | 提交完整名称、权限和读取时的 `version`。版本冲突需刷新后再改 |
| `DELETE /auth/admin/roles/{roleId}?version=1` | `identity:manage` | 使用当前版本。角色仍有人使用时返回 `ROLE_IN_USE`，先解除关联 |
| `PUT`、`DELETE /auth/admin/users/{userId}/roles/{roleId}` | `identity:manage` | 授予、撤销均无需请求体，重复操作不会重复记账 |
| `GET /auth/admin/role-audit` | `audit:read` | 最近 100 条角色变更、操作者、目标用户、角色版本与权限快照 |
| `GET /notifications`、`PUT /notifications/{id}/read` | 本人登录 | 保留原列表，重复标记已读返回成功。其他用户的通知与不存在的通知均返回 404 |
| `GET /admin/notifications/failed` | `notifications:manage` | 最近 100 条失败记录。只返回定位编号、状态、错误分类、次数和时间 |
| `POST /admin/notifications/{id}/retry` | `notifications:manage` | 使用通知 ID。仅允许失败邮件，重新排队后为 `PENDING`，不复制站内消息。其他状态 409 |
| `GET /admin/audit-trails/{kind}/{id}` | `audit:read` | `kind` 可取 `WORK_ORDER`、`APPLICATION`、`RESERVATION`。使用相应 UUID，展示返回的每个来源状态 |

### 前端示例

`POST /api/v1/auth/admin/roles` 的请求示例

```json
{"name":"统计查看","permissions":["reservations:stats"]}
```

用返回的角色 ID 授权后，原会话下一次请求重新计算权限。页面通过 `GET /api/v1/auth/me` 刷新权限和菜单。直接授权、多个角色按并集合并，撤销一个角色不移除其他来源。旧演示账号保留原权限，`manager` 获得身份管理与邮件重投权限。角色仅定义操作权限，院系、本人范围和审批资格仍由业务端判定。

### 审计结果怎么读

按工单查受影响的申请和预约。按申请或预约查对应工单时，默认只展开这一笔业务。结果按事件时间升序排列，`at` 是事件时间或任务创建时间，`status` 是读取时的任务状态。用 `reference` 关联发出与接收的回调编号或通知事件键，`requestId` 仅辅助定位调用。回调与消息采用不同编号。接口不返回备注、邮箱、消息正文、现场码、会话或服务凭据。

- `sources` 含 M1、M2、M3。`OK` 有记录，`PARTIAL` 部分关联缺失，`NO_RECORD` 未找到，`NOT_APPLICABLE` 无需查询，`UNAVAILABLE` 来源暂不可用。解释缺失前检查 `missingIds` 和 `truncated`。待审申请、未开工工单可能尚无资源记录。
- 每个工单最多展开 50 笔申请和 50 笔预约，最多查询 100 个通知事件键，每个服务最多 500 个事件。截断时可按具体业务编号缩小范围。不同服务的读取时间有先后，异步处理中可稍后刷新。
- 首次鉴权失败时拒绝整个查询。通过鉴权后，依赖故障允许返回已有片段。下游明确拒绝授权时仍拒绝整个查询。`POST /internal/v1/audit/applications` 和 `POST /internal/v1/audit/delivery` 同时要求服务身份和有审计权限的用户会话，仅在服务网络中传输。受控入口不接受浏览器的直接调用。

## 需要其他模块复核的冲突

| 对接方 | 已有行为和复现方法 | 建议处理及验收 |
| --- | --- | --- |
| M2 申请 | 只授予新角色 `roomapplications:create` 时，创建前还要访问 M1 的可用性接口。缺 `resources:read` 或院系受限时，原调用可能展示 503 | 配置角色时一并检查资源读取权限。建议区分上游 403 与服务中断，申请页面分别显示无权访问和稍后重试。M3 报修存在同类预检 |
| M2 撤销与审批 | 原 `withdraw` 检查申请归属及状态，未单独核对 `roomapplications:withdraw`。审批列表按审批权限放行，未按业务院系细分 | 该撤销权限暂未放入可分配目录。由 M2 确定是否额外要求撤销权限，以及审批人院系范围。尚不能承诺撤权后本人无法撤销 |
| M2 通知任务 | 重用事件编号并改变收件人或正文，D3 返回 `409 NOTIFICATION_EVENT_CONFLICT`。原 `ApplicationNotificationWorker` 对所有投递错误持续重试 | 沿用首次事件原文重试。建议 M2 对 400、409 标记人工核对，保留 5xx 和网络重试。M1 已区分，`FAILED` 可在预约时间线检查。不要绕过去重生成第二笔取消 |
| M3 派单 | 单独授予 `workorders:repair` 后目录可选该用户，但非报修人查看工单仍受 `workorders:read` 限制。此权限现有范围为全量工单 | 优先由 M3 增加“本人受派工单”的读取范围。在范围确认前，避免给任意维修人员自动附加全量读取权限。撤权前先重新分配在办工单 |
| M3 通知 | `WorkOrderController` 中的两个通知路由、`DeliveryWorker` 中的邮件任务已迁至独立通知类。工单直接创建的消息通常没有外部事件键 | 合并时保留单份路由与邮件任务。工单自身消息可在本人收件箱查看。若要从工单审计逐条查派单和升级邮件，业务写入方还需记录稳定的关联键。当前链路覆盖维修取消触发的预约及申请通知 |
| 前端与集成 | 原页面无角色编辑、已读、重投和统一追溯入口。旧代理可能把新审计路径交给 M3 | 按上述接口接入。使用[当前 Nginx 规则](../infra/nginx.conf)将 `/api/v1/admin/audit-trails/` 交给 M1。身份管理沿用 M2 的 `/auth/`，通知走 M3。保留原资源及工单审计接口 |

## 升级及复验

- 三服务共同构建 [common](../backend/common)。新增前向迁移为 [M1 V6](../backend/m1/src/main/resources/db/migration/V6__maintenance_audit_origin.sql)、[M2 V5](../backend/m2/src/main/resources/db/migration/common/V5__identity_roles.sql)、[M3 V4](../backend/m3/src/main/resources/db/migration/V4__notification_delivery.sql)。保留两条 [M2 V3 历史](M2_RECONCILIATION.md)，原迁移未改动。M1 只回填能匹配原工单的标准取消记录。旧邮件没有逐次投递审计时仅提供现存状态。
- 站内消息与邮件分开验收。事件键对一笔通知及收件人唯一，同键同内容成功，同键异内容 409。邮件任务领取有效期 120 秒，失败后 30 秒再试，累计十次失败后转人工。邮件网关接收成功只标 `SENT`。发送成功但数据库确认失败时可能重复投递。
- 本地默认 Mailpit。真实邮件需要由集成方配置发件人 `CAMPUS_MAIL_FROM`、Spring Mail 的主机、端口、认证及加密参数，并使用允许收件的测试地址。不要把密钥写入仓库。演示账号仍使用测试域地址，真实收件尚未验收。
- 在隔离演示环境依次执行 `scripts/maven.sh -o -B verify`、`node --test scripts/test-slots.test.mjs`，按[运行指南](RUNNING.md)启动服务后运行 `node scripts/smoke.mjs`、[公共层回归](../scripts/common-regression.mjs)、`node scripts/m1-regression.mjs`、`node scripts/resilience.mjs`。公共层回归命令为 `node scripts/common-regression.mjs`，会暂时分配并清理测试角色，创建独立教室及业务样例。后两项会停启服务。请勿在共享演示库或生产环境运行。

### 验收记录

本轮为本地后端验收。隔离环境验收后已关闭，原演示环境未替换。待受影响组复核三份迁移、授权边界、跨服务契约和前端展示。

| 检查 | 实际结果 |
| --- | --- |
| Maven 离线 `verify`、时间脚本 | M1 23、M2 39、M3 49，共 111 项通过，无跳过。另有 4 项时间脚本测试通过。两条 M2 历史迁移在 H2 验证 |
| 三服务联调 | 隔离 MySQL 8.4、Mailpit、Nginx 和三个后端。核对运行 JAR 的 SHA-256 与最终构建一致。主流程 181 次、公共层 76 次、M1 专项 94 次检查通过，轮询次数会使计数浮动 |
| 权限与资源 | 空权限测试账号只授予统计后，统计 200、教室列表和审计均 403。撤权后同会话统计 403。个人与整室冲突、下架、按来源解除、旧批准保护通过 |
| 消息与故障 | 同一事件重放 200，改变内容 409。验证 M1 保留失败任务并停止重试，站内原消息未被覆盖。测试发送器连续失败 10 次后转人工。另在隔离库预置已失败 9 次并停掉 Mailpit，实际第 10 次发送失败后恢复邮件服务并通过接口重投，站内仍一条。Mailpit 捕获通过，真实邮箱未验 |
| 审计与恢复 | 三类业务编号均能追到维修。停 M3 后该来源为 `UNAVAILABLE`，M1 和 M2 仍可读。恢复后来源正常。身份中断拒绝访问、服务重启及跨库访问拒绝通过 |

专项停服、无直接权限账号与失败次数预置均为隔离环境补充实验，未加入默认生产配置。未验证已有生产库升级、真实外部 SMTP、前端页面或跨组联合验收。
