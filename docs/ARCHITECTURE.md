# 总体架构与公共层设计草案

2026-12-12 在 `M1` 分支落实公共资源层，评审图基线为 `main@0231e77`。从“统一技术方案”起保留 2026-10-21 的目标架构。实现范围和待定事项见 [公共层与 M1 评审说明](review/README.md) 与 [DECISIONS](DECISIONS.md)。

## 目标与运行结构

一个仓库、一个 Vue 前端、三个 Spring Boot 应用。M1 负责人认领座位预约与完整 D 公共层，M2、M3 分别承担整教室申请和工单业务。公共层沿用现有运行位置，不增加第四个服务。

![三个业务入口共用 M1 承载的 D2，整室占用、维修限制和取消回调通过内部接口协作](review/common/01-resource-layer.svg)

D2 公共资源层位于 M1 的 [resource 包](../backend/m1/src/main/java/cn/edu/fudan/campus/m1/resource)，沿用 M1 进程和数据库连接。个人预约和外部占用在 M1 的教室锁下检查冲突。M2 和 M3 经服务接口改变各自来源，各服务只访问自己的数据库。三个库在同一 MySQL 实例，账号隔离。`backend/common` 随服务构建，不存储资源状态。

[D1 身份与权限](review/common/14-identity.svg)运行在 M2 服务，[D3 通知](review/common/15-notifications.svg)运行在 M3 服务。[D4 操作审计](review/common/16-audit.svg)由各模块本库留痕。本地后端已补齐自定义角色和跨服务追溯查询，参见[D 公共层交接](COMMON_HANDOFF.md)。后续 Agent 也只能以当前用户权限访问公开 API。详见[公共层流程](review/common/FLOWS.md)、[跨模块交互](review/integration/FLOWS.md)与[接口、失败处理和验收](review/CONTRACTS.md)。

### M1 公共资源层的调用边界

| 入口 | 负责的操作 | 不变量 |
| --- | --- | --- |
| [ResourceCatalog](../backend/m1/src/main/java/cn/edu/fudan/campus/m1/resource/ResourceCatalog.java) | 教室和座位登记、编辑、启停 | 座位不可迁移。影响有效占用的变更拒绝。仅改教室名称或楼宇不推进资源版本 |
| [ResourceAvailability](../backend/m1/src/main/java/cn/edu/fudan/campus/m1/resource/ResourceAvailability.java) | 按楼宇、插座、时段查教室和座位，读即时限制，复核写入冲突 | 查询不锁座。点查询包含开始时刻，时段为 `[开始, 结束)`。教室即时接口只回答房间限制，不承诺有空座 |
| [RoomRules](../backend/m1/src/main/java/cn/edu/fudan/campus/m1/resource/RoomRules.java) 和 [BookingPolicy](../backend/m1/src/main/java/cn/edu/fudan/campus/m1/resource/BookingPolicy.java) | 院系、启用状态、上海开放时间、个人预约时长和提前范围 | 个人查询和提交复用策略。整室申请另按审批规则核验，不能套用个人时长上限 |
| [ResourceAllocation](../backend/m1/src/main/java/cn/edu/fudan/campus/m1/resource/ResourceAllocation.java) | 个人占座、取消、未签到释放，M2 整室占用和 M3 维修限制 | 新占用在 [ResourceStore](../backend/m1/src/main/java/cn/edu/fudan/campus/m1/resource/ResourceStore.java) 锁住教室行后复核。限制只按来源解除。获批申请若已因维修取消，旧响应不能使其恢复 |
| [ResourceAuditLog](../backend/m1/src/main/java/cn/edu/fudan/campus/m1/resource/ResourceAuditLog.java) 和 [ResourceOutbox](../backend/m1/src/main/java/cn/edu/fudan/campus/m1/resource/ResourceOutbox.java) | 资源审计、预约通知和整室取消回调任务 | 业务写入与任务同事务提交，发送失败后仍用原任务编号重试 |

**调用顺序**　HTTP 入口校验身份、权限或内部调用凭据。M1 个人预约和再约先查本人幂等记录，再调用 `reserveSeat`。个人预约写入、审计和命令结果同事务保存。M2、M3 使用现有 `PUT /internal/v1/resource-effects/{sourceType}/{sourceId}`，不直接依赖 Java 包。`apply` 在教室锁内先查操作指纹，再对新请求检查来源版本。个人预约不增加教室版本，批准整室时始终复查该时段所有座位。

**并发与故障**　新增占用和资源编辑先锁教室，再读取所需的座位、预约或来源。仅变更已有预约的签到和释放使用预约行锁，不反向申请教室锁。维修取消覆盖仍有效的待签到、已签到及整室记录。外部回调和邮件均在提交后由后台任务投递，资源层不依赖控制器、定时任务或 HTTP 客户端。若回调失败，可查 [任务接口与复验入口](review/CONTRACTS.md#代码与复验入口)。

## 统一技术方案

| 部分 | 目标选择 | 状态/约束 |
| --- | --- | --- |
| 前端 | Vue 3、TypeScript、Vite | Vue/TS 方向已确认；组件和工具细节待评审 |
| 页面与状态 | Element Plus、Vue Router、Pinia、Axios | 统一布局、样式、请求与错误展示；不各组单独搭一套前端 |
| 前端工程 | Node.js 24、npm、ESLint、Prettier | 固定运行时和依赖锁，TS 严格检查，Composition API/script setup |
| 后端 | Java 21、Spring Boot 3.5 系列、Maven Wrapper | Java/Spring Boot 方向已确认；统一父工程管理依赖 |
| 数据与权限 | Spring Data JPA、Spring Security、MySQL 8.4、InnoDB、Flyway | 禁用自动修改表结构，复杂查询和锁操作可使用 SQL |
| 接口 | OpenAPI 3.0.3、JSON/HTTP | 已创建前期 OpenAPI 子集；完整契约及团队冻结待推进 |
| 测试 | JUnit、Spring Boot Test、Testcontainers、Vitest、Playwright | MySQL 验证持久化及并发，关键流程连接真实服务 |
| 交付 | Docker Compose、Nginx、课程要求的 CodeArts | GitHub 分享与 CodeArts 配合待核实 |
| 附加项 | TypeScript DSH 插件 | 不在业务后端再建一套 Agent 业务逻辑 |

这些是既有设计建议，不是本次重新核验的最新版本清单。F02 初始化时按官方兼容要求锁定精确版本，并记录依据，之后全组统一升级。首版不用 Redis、消息队列、注册中心或 Kubernetes；新增基础设施须说明具体需求与成本。

## 公共能力归属提案

D1～D4 由 M1 负责人统一开发。表中运行位置说明部署和数据边界，公共前端及流水线仍按工程任务分工。

| 能力 | 运行位置或协作方 | 数据和接口边界 |
| --- | --- | --- |
| D1 身份与权限 | M2 服务 | 提供账号、会话、院系和权限。身份管理可配置角色，业务模块校验操作范围 |
| D2 空间与座位 | M1 服务 | 维护教室与座位、开放规则、冲突、按来源占用和释放。M2、M3 经服务接口提交变更 |
| D3 通知服务 | M3 服务 | 业务模块决定收件人与消息内容。通知服务保存站内消息、按事件去重和重试邮件 |
| D4 操作审计 | 各服务本库 | 原始记录随业务保存，M1 经双重鉴权的 HTTP 接口聚合。禁止跨库读写 |
| 后台任务基础 | 公共组件，各业务所有者使用 | 提供持久化、重试及去重机制；到期业务动作由所属模块执行 |
| 公共前端 | 前端公共负责人，待认领 | 登录、布局、导航、请求、全局错误、公共表单和通知入口 |
| 迁移、环境和流水线 | 工程负责人，待认领 | 负责统一编排；每组提交自身脚本、配置、测试和健康检查 |

个人认领已确认。F01 仍需复核工作量、契约和故障协作安排，见[决策记录](DECISIONS.md)。

## 业务数据与完整工作范围

| 模块 | 自己拥有的数据 | 后续完整功能 |
| --- | --- | --- |
| M1 | 教室、座位、开放规则、预约、签到、违约、资源限制、资源操作结果 | 条件查询、预约与取消、历史复用、每日教室签到码、提醒与逾期任务、运营统计 |
| M2 | 用户、院系、角色权限、会话、申请、审批步骤和历史 | 资格、多级审批、驳回、超时、撤销、资源同步 |
| M3 | 工单、派单、维修、验收、评价、通知、工单审计 | 报修、派单、维修、超时升级、验收及评价 |

跨服务关联保存字符串 UUID。名称可以保留展示快照，但不能用快照绕过实时资格、权限或资源检查。完整表结构、索引、迁移编号尚未设计完成，不能据此假定已有数据库模型。

## 身份与服务鉴权提案

演示账号覆盖学生、院系审批人、资源管理员、派单员、维修人员与系统管理员。角色可新增并配置操作权限，数据范围分本人、本院系、全校；界面菜单隐藏不能替代后端权限检查。

P04 提案使用随机 Bearer 会话令牌，M2 保存摘要、支持注销和禁用，有效期默认 8 小时。前端仅内存保存，刷新后重新登录；M1/M3 使用内部接口校验令牌与当前权限。M2 不可用时返回服务不可用，不放行受保护操作。这里的有效期和存储方式仍需评审。

内部写接口另校验服务凭证和来源权限，来源用户由原服务已验证身份生成。公共入口不暴露内部接口。定时任务使用服务身份并保留原业务操作者/系统原因；后台重试不依赖用户登录令牌长期有效。

## 通知、审计、定时任务

业务状态、审计原始记录、待同步/待发送任务在所属数据库的同一本地事务内落库。后台再调用 M3 通知中心或其他服务，避免网络失败导致业务结果与待发送事件脱节。

通知按业务事件、接收人、渠道去重，邮件有状态和失败原因；业务去重不等于 SMTP 收件端天然恰好收到一次。开发可用邮件捕获服务，最终真实推送需配置 SMTP 并实收验证。

各模块扫描数据库到期记录，记录处理状态，重启可继续。任务重复执行不得重复处罚或发出新的业务事件；执行前重读最新状态。重试采用退避，超阈值显示待处理及重新投递入口，不静默丢弃。

前期只实现可用入口及一条链路所需机制，完整通知后台、业务模板、失败恢复和审计管理页面在分工后补齐，见 FOUNDATION。

## 工程骨架布局建议

以下布局已创建 web/backend/contracts/infra；agent-plugin 为后续计划目录：

```text
web/                 统一前端，按 M1/M2/M3 分业务域
backend/             Maven 父工程、公共基础组件、三个可启动应用
contracts/           机器可读 OpenAPI、示例及生成配置
infra/               Compose、Nginx、环境模板和部署脚本
agent-plugin/        后续 DSH 插件
docs/                当前设计、任务、要求、验收与来源
.work/               不提交的本地中间产物
```

后端采用接口层、业务层、数据访问层；共享包限于身份解析、错误模型、日志上下文、审计格式、事件投递基础及契约客户端。业务实体、Repository、业务状态机不进入公共包。

## 交付方式提案

开发本地环境，测试与生产按实际课程资源隔离配置、账号和数据卷。Compose 按健康状态启动依赖，服务提供健康与运行版本。每组维护自己的版本迁移与幂等种子，已部署脚本不修改。

MR/PR 构建测试，失败阻断合并；主分支合并后自动部署整组测试环境；部署与集成测试使用互斥机制。一份发布清单记录前端和三个服务的精确镜像，生产人工审批后发布已验证镜像。回退以数据库兼容为前提，不等同于撤销所有业务数据。

Agent 在基础系统通过后开发，固定 DSH 版本，携带当前用户权限调用公开 API，缺少参数追问。安装、配置、调用与演示纳入交付；不复制其他课程仓库或现有 deepseek-harness 工作目录。
