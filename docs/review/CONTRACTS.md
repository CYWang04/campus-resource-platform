# M1 与 D 公共层接口及联合验收

[返回评审图](README.md) · [公共层](common/FLOWS.md) · [M1](m1/FLOWS.md) · [跨模块时序](integration/FLOWS.md) · [OpenAPI 0.5.0](../../contracts/foundation.openapi.json) · [页面字段与请求示例](../M1_FRONTEND_HANDOFF.md)

本地增量见 [D-01 交接](../COMMON_HANDOFF.md)。以下原有接口基线为 `main@0231e77`。`M1` 分支已将公共资源职责抽为独立包，沿用下列接口。页面处置、拟增加的保护和联调用例单独列出。所有资源 ID 用 UUID，时间带时区传输，按上海日期解释开放时间和教室码。时段左闭右开，相邻不冲突。

## 从业务场景定位验收点

| 演示入口 | 查什么 | 谁提供证据 | 验收编号 |
| --- | --- | --- | --- |
| [公共资源层](common/01-resource-layer.svg) | 同一间教室、座位、时段和操作号。对照主数据、占用来源、版本与审计 | D2 给出资源结果，D1、D3、D4 分别核对权限、投递和来源，M2/M3 核对调用记录 | A01、A02、A12、A16～A19 |
| [申请获批后维修](integration/02-approval-maintenance.svg) | 先测已有个人预约阻止审批，再换空闲时段触发开工，记录取消事件、通知和迟到响应 | M2 申请、D2 占用、M3 工单、D3 消息 | A09～A11、A17～A19 |
| [学生到场签到](m1/03-journey.svg) | 用本人预约分别测试错码、正确码、超时、身份服务中断。核对释放、违约和历史 | M1 核对预约，D1 核对身份，D3 核对提醒，前端核对页面 | A03～A08、A13～A16 |
| [报修和验收](integration/04-work-order.svg) | 记录两张工单，逐次解除，检查剩余限制、可用性及原申请终态 | M3 工单、D2 资源、M2 取消记录 | A10、A11、A17 |

每项记录版本、角色、脱敏业务编号、期望及实际状态、页面提示、证据和复核人。后端测试、页面操作、站内消息、测试邮箱和真实收件分开记录。未实测的步骤标待验。

## 一、先选对查询

| 用户问题 | 路径与权限 | 读取结果与限制 |
| --- | --- | --- |
| 允许预约多长、多少天内？ | `GET /api/v1/reservation-policy` · `resources:read` | `maxDurationHours`、`maxAdvanceDays`、`version`。提前量按当前时刻加 N 个 24 小时算 |
| 哪些教室符合条件？ | `GET /api/v1/rooms` · `resources:read` | `building` 精确筛选，`powerType` 取 `FIXED / RAIL / NONE`。返回 `items`、`seatCount`、`availableSeats`、`availabilityReason`、`availabilityVersion` 和 `effects` |
| 这个时段哪张座位可约？ | `GET /api/v1/rooms/{id}/seats` · `resources:read` | 支持 `powerType`。按座位读 `available` 和 `unavailableReason`，返回已启用座位。待签到、已签到且时段重叠的同座记录会阻止预约 |
| 教室此刻是否受限？提交申请要带哪个版本？ | `GET /api/v1/rooms/{id}/availability` · `resources:read` | 读取**当前**教室规则、整室限制、`effects` 和 `availabilityVersion`。不统计个人占座，不接收目标时段。M2/M3 创建申请或工单前持用户身份读取 |

教室和座位列表可同时传 `startAt/endAt` 查询目标时段，两个都不传时查当前时刻，只传一个返回 400。查询目标时段受个人预约策略约束。M2 的整室申请走自己的时间和审批规则，最终以 M1 写入时的复核为准。

**反例**　开放的教室只有一个座位且已被个人预约。此时教室即时接口可以返回可用，但教室列表可显示 `NO_AVAILABLE_SEATS`，座位查询可返回 `RESERVATION_CONFLICT`。要选择座位，使用带目标时段的座位列表。要判断能否批准整室申请，等后台占用结果。

## 二、业务和管理写入

公开接口经 Nginx 携带用户会话。M1/M3 使用 M2 的 `POST /internal/v1/auth/introspect` 校验身份，再判断权限和数据范围。内部地址不从浏览器调用。可配置角色已在本地后端实现，独立屏幕身份待评审。

| 操作 | 接口 | 权限及提交要求 |
| --- | --- | --- |
| 新建 / 历史再约 | `POST /api/v1/reservations` · `POST /api/v1/reservations/{id}/repeat` | `reservations:create`。新建传 `seatId, startAt, endAt, purpose`。再约传新起止时间，服务端从本人记录取座位和用途 |
| 查看本人记录 | `GET /api/v1/reservations` · `GET /api/v1/reservations/{id}` · `GET /api/v1/reservations/violations` | `reservations:read`。列表 `page` 从 1 开始，`pageSize` 默认 20、最大 100。展示用 `displayStatus`，可操作性看 `status` 和时刻 |
| 取消 / 签到 | `POST /api/v1/reservations/{id}/cancel` · `POST /api/v1/reservations/{id}/check-in` | 分别需 `reservations:cancel`、`reservations:checkin` 和本人记录。`code` 是六位字符串，保留前导零 |
| 管理员读取教室码 | `GET /api/v1/rooms/{id}/check-in-code` | `resources:manage`。返回 `roomId, date, code`，按上海日期和教室生成。学生只能录入，不能读码 |
| 查看全部资源 | `GET /api/v1/admin/rooms` · `GET /api/v1/admin/rooms/{id}/seats` | `resources:manage`，含已停用对象。管理列表用于恢复启用 |
| 登记 / 修改教室 | `POST /api/v1/admin/rooms` · `PUT /api/v1/admin/rooms/{id}` | `resources:manage`。完整提交名称、楼宇、院系、开放和关闭时间、启用状态 |
| 登记 / 修改座位 | `POST /api/v1/admin/seats` · `PUT /api/v1/admin/seats/{id}` | `resources:manage`。提交 `roomId, code, powerType, active`。禁止直接移入其他教室 |
| 修改策略 | `PUT /api/v1/admin/reservation-policy` | `resources:manage`。提交单次上限 1～12 小时、提前范围 1～30 天和所读版本。旧版本返回 `POLICY_VERSION_CONFLICT` |
| 运营统计 | `GET /api/v1/admin/reservation-statistics` | `reservations:stats`。`from/to` 为含首尾的上海日期，可选 `roomId`。总量、预约时长、违约数各自统计 |
| 审计 / 取消回调任务 | `GET /api/v1/admin/resource-audit-events` · `GET /api/v1/admin/resource-sync-tasks` | 分别需 `audit:read` 和 `resources:manage`。各取最近 100 条，回调任务可看申请、状态、次数、错误摘要与下次尝试时间 |

个人预约的四个 POST 操作使用 `Idempotency-Key`。同一用户重试同一操作沿用原键和载荷。同键异内容返回 `IDEMPOTENCY_CONFLICT`。重放返回首次成功结果，查询详情才能看到后来的取消或签到状态。策略使用独立的版本号；普通资源管理 POST 没有这套预约幂等保证。

### 谁可以发起跨模块操作

| 步骤 | 业务权限和身份要求 | 资源何时改变 |
| --- | --- | --- |
| 图 10 · 申请和审批 | 申请需 `roomapplications:create`。院系和资源审批依次要求 `roomapplications:approve:department` 和 `roomapplications:approve:resource`。申请人不得自审 | 任一待审阶段超过 24 小时或已到使用时间，后台扫描可标记 `EXPIRED`。待审、驳回及过期都不占用。仅两级同意后才向 M1 发出占用请求 |
| 图 10 · 撤销 | M2 校验申请归属，限本人。可撤销待审申请，或在使用开始前撤销已批准申请 | 待审直接撤销。已批准先转 `WITHDRAW_SYNC_PENDING`，等 M1 释放确认 |
| 图 11 · 报修和派单 | 分别需 `workorders:create` 和 `workorders:assign`。报修人仅可取消本人 `REPORTED` 或 `ASSIGNED` 的工单 | 报修、派单及开工前取消均不改变可用性 |
| 图 11 · 开工、完工与验收 | 指定维修人员需 `workorders:repair`，验收需 `workorders:accept`，维修人员不得自验 | 开工由 M1 接受限制后下架。`AWAITING_ACCEPTANCE` 和验收退回期间保留限制。通过后 M1 仅解除本工单，M3 收到成功响应才关闭工单 |

## 三、服务间的写入与回调

| 方向 | 接口和身份 | 触发与影响 |
| --- | --- | --- |
| M2 / M3 → M1 | `PUT /internal/v1/resource-effects/{sourceType}/{sourceId}`，服务凭证 | M2 以申请 ID 请求整室占用或释放。M3 以工单 ID 添加或解除限制。不能跨库修改 |
| M1 → M2 | `POST /internal/v1/room-applications/{id}/maintenance-cancellations`，服务凭证 | M1 发送 `eventId, roomId, sourceVersion, maintenanceSourceId`。路径 ID 指申请，来源版本指被取消的整室占用，维修来源 ID 指工单 |
| M1 → M2 兼容入口 | `POST /internal/v1/room-applications/{id}/maintenance-cancellation` | 与复数主路径共用接收事务。`reason` 缺省为“教室紧急维修”，显式空白拒绝。两种路径共用事件去重范围 |
| M1 / M2 → M3 | `POST /internal/v1/notifications`，服务凭证 | 发送 `eventId, userId, email, message`，M3 按外部事件键去重。用户经 `GET /api/v1/notifications` 查看本人通知，实际邮件另行核验 |

现有 `X-Service-Key` 由服务共享，M1 还检查允许的来源枚举。按调用方区分凭证仍待落实。Nginx 拒绝 `/internal/`。示例只描述字段与状态，不能将服务凭证下发到页面。

### 来源和三种版本

| 标识 | 生成方与作用 | 重试与下一步 |
| --- | --- | --- |
| `M1_RESERVATION` | 本人座位预约存 `reservations`，审计关联预约 ID | 不经内部占用接口写入。对新个人预约检查同座重叠，对整室审批检查全室任一座位的有效重叠 |
| `sourceType + sourceId` | `M2_ROOM_APPLICATION + 申请 ID` 或 `M3_MAINTENANCE + 工单 ID`，存 `resource_effects` | 限定教室，解除时保留原来源。M1 只接受这两类外部来源 |
| `operationId` | 请求方为一次资源动作分配，当前为同步任务 ID | 超时原样重放。不同内容复用编号返回 409。释放是新动作，换操作 ID |
| `sourceVersion` | 由申请或工单所属模块推进，同一来源的动作顺序 | 新动作必须大于原值。先到的高版本解除可阻止旧添加。维修取消后新版本也不能复活原申请 |
| `availabilityVersion` | M1 的教室资源版本。规则变化、座位写入和外部来源变更会推进 | M2 新增占用携带提交时的 `expectedAvailabilityVersion`。版本过旧返回 409。个人预约不推进此版本，仍需在锁内查重叠 |
| 策略 `version` | M1 预约设置的并发更新版本 | 与上述两种版本独立。保存时匹配旧值，再加一 |
| 取消 `eventId` | M1 取消任务 ID，每申请唯一 | 相同事件与归一化内容返回原接收结果所对应的当前申请状态。异内容返回 `CANCELLATION_EVENT_CONFLICT`，不得产生第二条通知 |

**占用请求**　请求体包含 `operationId, sourceVersion, roomId, desiredState, reason`。`desiredState` 仅用 `ACTIVE` 或 `RELEASED`。M2 新占用另传整点 `startAt, endAt` 和预期资源版本。当前 M3 开工不传起止，M1 以接收时刻开始，结束未知。`CANCELLED` 是 M1 写入的维修失效状态，调用方不主动请求该值。

**读回结果**　资源锁内先匹配操作指纹，再校验新操作的来源和资源版本。成功响应包含 `status=APPLIED`、历史 `sourceState` 和实际 `currentSourceState`。原批准操作重放可能仍显示历史 `ACTIVE`，但当前为 `CANCELLED`，并由 `invalidatedBy` 指向工单。M2 以当前值为准，当前已解除也不能据旧响应批准。M3 主干投递器仅检查 HTTP 成功，还需评审响应体核验。

**取消顺序**　回调先到或同步结果先到都能取消处于 `APPROVED / RESOURCE_SYNC_PENDING / WITHDRAW_SYNC_PENDING` 的申请。M2 先锁申请再锁任务，业务状态为 `CANCELLED_MAINTENANCE`，待同步任务标为 `CANCELLED`。旧数据可能含 `SUPERSEDED`。规范回执写入 `application_cancellation_events`，旧收据表仅作兼容。每申请使用 `M2_MAINTENANCE_CANCELLED:{applicationId}` 创建一次业务通知，失败回滚本地事务。详见 [迁移与兼容说明](../M2_RECONCILIATION.md)。

## 四、异常与页面处理

| 触发 | 主干实际行为 | 建议页面反馈与责任方 |
| --- | --- | --- |
| 登录无效、权限不足或院系受限 | 401 / 403，非本院系资源从普通列表隐去，直接访问可返回 `DEPARTMENT_FORBIDDEN` | 401 重登，403 解释权限。M2 核身份，M1 核院系。M2/M3 创建时的资源预检会把部分上游拒绝映射为 503，联调需核实原始原因 |
| 身份服务中断 | M1 返回 503，签到未成功，时间任务仍运行 | 提示“身份校验暂不可用，签到尚未完成”，保留请求标识。Q2 需评审，当前不能承诺自动豁免 |
| 无可用座位 | 教室 `availabilityReason` 和座位 `unavailableReason` 分别给出原因 | 按 `OUTSIDE_OPEN_HOURS / MAINTENANCE / ROOM_APPLICATION / NO_AVAILABLE_SEATS / RESERVATION_CONFLICT` 展示关闭、维修、整室占用、无空位、该座已约 |
| 并发或管理保护 | `RESERVATION_CONFLICT / ROOM_UNAVAILABLE / ACTIVE_RESERVATIONS / SEAT_ROOM_IMMUTABLE` | 刷新同一时段或保留编辑现场。不得把停用失败显示为成功 |
| 审批同步 | `RESOURCE_VERSION_CONFLICT / PERSONAL_RESERVATION_CONFLICT / ROOM_EFFECT_CONFLICT` 等阻止新占用，M2 转 `CONFLICT`。`SOURCE_TERMINAL` 按维修取消处理 | 向申请人说明冲突、重新选择或维修后重提。M2 根据详情 `operations` 识别处理中的任务，M1 排查时段与来源 |
| M2 占用响应超时或异常 | 连接中断、5xx、401/403/408/429、无法确认的成功响应保留任务重试。释放未确认时不能报已撤销 | 展示“核验中”或“释放中”。M2 查任务与服务凭证，不能换新编号反复尝试占用 |
| M3 下架或解除失败 | 网络错误继续重试，4xx 将任务标为 `FAILED`，工单可能仍在同步中 | M3 展示失败及待处理，M1 核对该工单来源。未确认解除前不能提示教室恢复 |
| M2 离线或 M3 通知失败 | M1 的取消回调、预约通知和 M2 的通知均有独立持久任务。M3 邮件投递连续失败 10 次后为 `FAILED` | 展示业务真值和投递状态，恢复后检查去重、过期提醒跳过。站内消息成功不等于真实邮箱已收到 |

## 联合验收矩阵

下表列出团队联合验收预期。[本地验证](#代码与复验入口)仅覆盖已执行的后端场景。页面、真实邮件和未执行的故障注入仍需单独验收。

| 编号与需求 | 操作与预期结果 | 代码或脚本依据 | 建议复核 |
| --- | --- | --- | --- |
| A01 · R-M1-01 | 登记不同插座座位，重复编号不得写入。已有有效占用时停用或收紧规则应返回 409，释放后可停用和恢复 | 资源管理、专项回归 | M1、前端 |
| A02 · R-M1-02 | 普通学生查不到外院专属教室，直接访问受限。管理员可管理。自定义角色配置由 D1 在 M2 服务补齐 | RoomRulesTest、专项回归 | M1、M2 |
| A03 · R-M1-03 | 4 小时改为 2 小时，再建 3 小时预约应失败，原预约保留。两人争同座同时段，只允许一人成功，相邻时段可约 | ReservationPolicyTest、专项回归、主链路 | M1、前端 |
| A04 · R-M1-04 | 学生取码 403，管理员能读取对应教室码。09:00 正确码可签，错码不改状态，09:15 拒绝，独立屏幕仍待接入 | ReservationPolicyTest、主链路、专项回归 | M1、前端 |
| A05 · R-M1-05 | 未签到时核对两次提醒。通知服务恢复后不补发已取消或过期的提醒。保留真实邮箱实收结果 | 主链路、专项回归。真实投递待验 | M1、M3 |
| A06 · R-M1-06 | 15 分钟后未签到释放并记一次违约。维修取消不计违约。另测身份中断跨过窗口，先记录现状再决定 Q2 | 主链路、专项回归、恢复检查。Q2 待开发 | M1、M2、集成 |
| A07 · R-M1-07 | 本人翻页，历史复用后校验新时段。原座已停用时不得再约。超过 100 条和结束展示需页面验收 | Reservations、主链路 | M1、前端 |
| A08 · R-M1-08 | 固定与导轨插座分别过滤。统计按上海日期核对时长，取消和违约不计入有效预约时长 | Resources、Reservations、专项回归 | M1、前端 |
| A09 · R-M2-01 / R-INT-02 | 待审不占位。重叠个人预约挡住整室批准。无冲突时批准后全室同段不可约，撤销确认后可约 | ResourceLayerTest、主链路、MaintenanceCancellationTest | M1、M2 |
| A10 · R-M3-01 / R-INT-02 | 报修和派单不下架，开工后下架。退回不释放，验收只解除本工单。按图 13 验证两张工单 | Orders、主链路、专项回归 | M1、M3 |
| A11 · R-INT-01 / R-D-01 | 追踪预约、申请和工单 ID。在开工鉴权成功后阻断维修取消回调，检查 M1 已下架、任务待重试。恢复后只取消一次，重复事件不重复通知，旧批准不复活 | ResourceLayerTest、MaintenanceCancellationTest、专项回归 | 三个后端 |
| A12 · R-ORG-02 / R-D-01 | 评审各子域工作量与故障责任，检查调用者无跨库写入。记录决定、异议、复核人及依据 | 图 01、14～16、恢复检查、决策记录 | 集成、三个后端 |

### 新增规则的现状验证

以下预期按现有代码推导，尚未联调。Q6～Q8 仍待决议。若决定调整，另记批准后的预期与实测结果，不应把提议当作现有约束。

| 编号与需求 | 操作与当前预期 | 代码依据 | 建议复核 |
| --- | --- | --- | --- |
| A13 · R-M1-03 / Q6 | 同一学生以不同请求编号预约明天 09:00～11:00 的 A 座，再约空闲 B 座。无其他限制时目前可成功。再试跨教室、本人历史再约、相邻时段。对照组改为两人争同座同段，仅一人成功 | Reservations.create / repeat、ResourceAllocation.reserveSeat | M1、前端 |
| A14 · R-M1-06 / Q7 | 隔离环境中让同一学生两笔不同时段的预约分别超时。重复扫描，每笔仅记一次，违约明细可查。再提交合法的新预约，现状不会按累计次数拒绝。维修取消不计入 | ReservationWorker.deadlines / Reservations.create | M1、M2、前端 |
| A15 · R-M1-03 / R-M1-06 / Q8 | 09:00～11:00 未签到，09:15 关闭窗口。确认 09:16 时已扫描、已释放，教室开放且无其他占用。新建 09:00 开始返回 `START_IN_PAST`，09:30 开始返回 `WHOLE_HOUR_REQUIRED`，10:00～11:00 可成功 | BookingPolicy.validate / ReservationWorker.deadlines | M1、前端 |

### D 公共层专项验收

四项由 M1 负责人组织，相关模块协助构造业务数据并复核。下表列出验收目标，后续执行结果见 [D-01 记录](../COMMON_HANDOFF.md#验收记录)。D1～D4 是公共能力，Q1～Q8 是图 17 的评审问题。

| 编号与需求 | 操作及预期 | 已有入口与待补项 | 建议复核 |
| --- | --- | --- | --- |
| A16 · R-D-01 / R-M1-02 | D1 依次用学生和资源管理员读教室码，学生收到 403，管理员可读。再建一个只读统计的角色，授权后仅可查统计，撤权后重新校验应拒绝 | [图 14](common/14-identity.svg) · `POST /api/v1/auth/login`、`GET /api/v1/auth/me` 与内部会话校验已有。已验证自定义角色和原会话撤权 | M2 服务、前端 |
| A17 · R-D-01 / R-INT-01 | D2 让同室同段的个人预约与整室批准竞争，只能一方有效。再叠加两张工单，解除一张后仍下架。核对预约、申请及工单的写入来源 | [图 09](common/09-conflicts.svg) · [图 13](integration/13-walkthrough.svg) · 按 A03、A09～A11 的接口和记录核对 | M2 申请、M3 工单 |
| A18 · R-D-01 / R-M1-05 | D3 重发同一通知事件，仅出现一条站内消息，其他用户不可见。模拟邮件失败，核对重试与第十次失败后的状态，业务状态不得回退。另用可投递邮箱验证收件 | [图 15](common/15-notifications.svg) · 已验证去重、已读及失败邮件重投。真实收件待验 | M3 服务、集成 |
| A19 · R-D-01 / R-INT-01 | D4 按工单号核对开工、资源下架、预约或整室取消，追到申请和通知结果。无审计权限不得读取明细。统一视图须标识缺失来源，不得展示凭据 | [图 16](common/16-audit.svg) · M1 资源审计和 M3 的 `GET /api/v1/admin/audit-events` 可分查，M2 有申请审计记录。统一追溯、缺失来源及停服降级已在本地检查 | 三个服务、集成 |

**A11 的故障注入点**　M3 开工需要调用 M2 鉴权。完整联调时仅阻断 M1 到 M2 的取消回调，保持鉴权可用。现有专项脚本停掉整个 M2 后，直接以两个维修来源请求 M1，验证资源与回调恢复。这一步没有经过 M3 开工页面，需与 A10 的真实工单流程分别验收。

每次联调保留一行可复核证据，避免把接口测试算成页面验收。

| 场景 | 版本 / 环境 / 时间 | 发起角色与脱敏业务编号 | 实际状态 / 资源 / 通知 / 审计 | 结果、负责人和复核人 | 证据或问题链接 |
| --- | --- | --- | --- | --- | --- |
| A__ | 待填 | 待填 | 待填 | 待执行 | 待填 |

## 代码与复验入口

- M1 资源 HTTP 入口见 [Resources](../../backend/m1/src/main/java/cn/edu/fudan/campus/m1/Resources.java) 和 [ReservationPolicy](../../backend/m1/src/main/java/cn/edu/fudan/campus/m1/ReservationPolicy.java)。包内按[调用边界](../ARCHITECTURE.md#m1-公共资源层的调用边界)分别检查 [资源管理](../../backend/m1/src/main/java/cn/edu/fudan/campus/m1/resource/ResourceCatalog.java)、[可用性](../../backend/m1/src/main/java/cn/edu/fudan/campus/m1/resource/ResourceAvailability.java)、[占用和释放](../../backend/m1/src/main/java/cn/edu/fudan/campus/m1/resource/ResourceAllocation.java) 与 [持久任务](../../backend/m1/src/main/java/cn/edu/fudan/campus/m1/resource/ResourceOutbox.java)。
- 业务和异步处理见 [Reservations](../../backend/m1/src/main/java/cn/edu/fudan/campus/m1/Reservations.java)、[ReservationWorker](../../backend/m1/src/main/java/cn/edu/fudan/campus/m1/ReservationWorker.java)、[ResourceCancellationWorker](../../backend/m1/src/main/java/cn/edu/fudan/campus/m1/ResourceCancellationWorker.java)、[ResourceAudit](../../backend/m1/src/main/java/cn/edu/fudan/campus/m1/ResourceAudit.java)。
- M2 见 [审批与取消](../../backend/m2/src/main/java/cn/edu/fudan/campus/m2/RoomApplications.java)、[资源同步](../../backend/m2/src/main/java/cn/edu/fudan/campus/m2/ApplicationWorker.java)、[回调入口](../../backend/m2/src/main/java/cn/edu/fudan/campus/m2/MaintenanceCancellationController.java)。M3 见 [工单状态](../../backend/m3/src/main/java/cn/edu/fudan/campus/m3/Orders.java)、[资源与邮件投递](../../backend/m3/src/main/java/cn/edu/fudan/campus/m3/DeliveryWorker.java)。公共鉴权见 [Identity](../../backend/common/src/main/java/cn/edu/fudan/campus/common/Identity.java)。
- 现有模块测试见 [M1 测试](../../backend/m1/src/test/java/cn/edu/fudan/campus/m1)、[M2 取消测试](../../backend/m2/src/test/java/cn/edu/fudan/campus/m2/MaintenanceCancellationTest.java)。D2 抽取阶段 `scripts/maven.sh -o -B verify` 通过 102 项。其中 [ResourceLayerTest](../../backend/m1/src/test/java/cn/edu/fudan/campus/m1/resource/ResourceLayerTest.java) 在单独的 Spring 上下文中运行 13 项，使用适配 H2 的 M1 迁移脚本，覆盖同座竞争、预约与整室竞争、按来源解除、过期版本、重复操作和写入失败回滚。
- 按 [运行指南](../RUNNING.md) 启动隔离演示环境，确认全部健康后串行运行 [主链路](../../scripts/smoke.mjs)、[专项回归](../../scripts/m1-regression.mjs)、[恢复检查](../../scripts/resilience.mjs)。后两者会停启服务，专项还会设置测试时钟数据和预约策略。旧库按 [整合说明](../M2_RECONCILIATION.md) 核对迁移历史。

### 2026-12-12 本地复验记录

下表保留 D2 独立资源层的阶段验收。完整公共层最新结果见 [D-01](../COMMON_HANDOFF.md#验收记录)。当时在 `M1` 分支使用该阶段构建的三个后端 JAR、空白 MySQL 8.4 实例和 Mailpit。验证脚本副本仅调整宿主端口，服务内路径和断言保持不变。下表记录最终构建结果，轮询次数会影响脚本的 HTTP 检查总数。

| 对应场景 | 执行方式 | 观察结果 |
| --- | --- | --- |
| A01～A11 中的后端流程 | 主链路、M1 专项与恢复检查串行执行 | 主链路 181 次检查、专项 94 次检查通过。双工单分别解除，取消回调重试后收敛，过期提醒跳过。停启服务后会话恢复，跨库访问被拒，Mailpit 收到测试邮件 |
| A03、A09 的竞争 | 另在 10 间新教室分别向 M1 发送个人预约与 M2 整室占用请求，使用同一时段和申请前读到的资源版本 | 个人先成功 3 次，整室先成功 7 次。每间教室的有效预约与整室占用合计恰为 1，另一方收到对应业务冲突 |
| A04、A06、A10 的交错 | 另将预约调整至签到窗口，交错发送本人签到与 M3 维修限制请求，共 6 轮 | 1 次先签到，5 次先维修。最终均为 `CANCELLED_MAINTENANCE`，每笔恰有 1 条维修取消通知任务，违约记录为 0 |
| A11 的本库失败 | 独立包测试在保存操作结果时触发约束错误 | 个人预约及整室占用保持有效，两类待投递任务、审计和教室版本均未留下部分更新 |

两组交错测试为本地额外试验，直接调用 M1 的公开及内部入口。主链路另测真实审批与工单流程。仍需团队复核 A11 的单独回调阻断、前端交互、真实邮箱接收和 Q1～Q8 的选择。
