# M1 需求评审图 · Mermaid 编辑版

[评审说明与投屏图](README.md) · [接口和验收矩阵](CONTRACTS.md)

编号与 [PDF](M1-REVIEW.pdf) 对应。以下代码块可在 GitHub 直接查看或复制到 Mermaid 编辑器调整。SVG 和 PDF 是为投屏单独排版的静态图，修改规则时需一并更新。实线表示操作或结果，图 01 的虚线表示辅助调用。时序图按箭头标注区分请求、响应及异步回调。

## 01 · 公共资源层

```mermaid
flowchart TB
    U["学生、审批人、维修人员、管理员"] --> W["统一 Vue 前端"]
    W --> G["Nginx · 浏览器只访问公开 API"]
    subgraph S1["M1 服务"]
        B["个人座位业务<br/>预约、签到、提醒、违约、历史及统计"]
        R["公共资源层<br/>主数据、院系与开放规则、时段冲突<br/>来源、版本、维修取消、审计"]
        B -->|"同服务校验与资源写入"| R
        R --> D1[("M1 库 · 资源、预约、来源、操作与任务")]
    end
    subgraph S2["M2 服务"]
        I["会话、院系与权限校验"]
        A["教室申请与两级审批"]
        I --> D2[("M2 库")]
        A --> D2
    end
    subgraph S3["M3 服务"]
        O["报修、派单、维修与验收"]
        N["站内通知、邮件与重试"]
        O --> D3[("M3 库")]
        N --> D3
    end
    G --> B
    G -->|"资源查询与管理"| R
    G --> I
    G --> A
    G --> O
    G --> N
    A -->|"HTTP · 整室占用或释放"| R
    O -->|"HTTP · 添加或解除维修限制"| R
    R -->|"HTTP · 维修取消回调"| A
    B -.->|"校验身份"| I
    R -.->|"校验身份"| I
    O -.->|"校验身份"| I
    B -.->|"预约通知"| N
    A -.->|"申请取消通知"| N
    classDef resource fill:#e2f5ef,stroke:#006c60,color:#064d47,stroke-width:2px
    class R resource
```

## 02 · 选座、预约、历史再约

```mermaid
flowchart TD
    A["学生登录并选择操作"] --> B{"入口"}
    B -->|"新建"| C["读策略，选楼宇、插座和时段"]
    C --> D["教室按院系过滤，查目标时段的座位"]
    D --> E{"候选座位可用？"}
    E -->|"否，展示原因"| C
    E -->|"是，选择座位和用途"| H["提交请求，校验身份与幂等键"]
    B -->|"再约"| F["查本人历史，沿用座位及用途，选择新时段"]
    F --> H
    H -->|"同键同内容且已有结果"| J["返回原结果，刷新详情看当前状态"]
    H -->|"同键异内容"| K["409 · 核对请求，修改内容后作为新操作"]
    H -->|"新操作"| L{"未来整点、时长与提前量合规？"}
    L -->|"否"| M["修正时段后重选"]
    L -->|"是"| N["按教室、座位顺序加锁"]
    N --> P{"启用、院系、开放时间符合？"}
    P -->|"否"| Q["权限或开放限制，未创建预约"]
    P -->|"是"| S{"整室限制或同座时段重叠？"}
    S -->|"是"| T["409 · 刷新并重选，已有记录不变"]
    S -->|"否"| V["写预约、幂等结果与审计<br/>CONFIRMED · 占用该座位"]
    classDef ok fill:#e2f5ef,stroke:#006c60,color:#064d47
    class V ok
```

## 03 · 提醒、签到和终态

```mermaid
stateDiagram-v2
    [*] --> CONFIRMED : 预约成功
    CONFIRMED --> CONFIRMED : 开始前15分钟内提醒一次
    CONFIRMED --> CANCELLED : 本人开始前取消
    CONFIRMED --> CONFIRMED : 未到时间或输错码，状态不变
    CONFIRMED --> CHECKED_IN : 开始至第15分钟前，现场码正确
    CONFIRMED --> CONFIRMED : 开始后第10至15分钟前仍未签到，再提醒一次
    CONFIRMED --> NO_SHOW : 达到15分钟后扫描仍未签到
    CONFIRMED --> CANCELLED_MAINTENANCE : 维修命中
    CHECKED_IN --> CANCELLED_MAINTENANCE : 未结束且维修命中
    CHECKED_IN --> [*] : 正常到期，查询展示 COMPLETED
    CANCELLED --> [*] : 释放，不记违约
    NO_SHOW --> [*] : 释放、通知、一次违约
    CANCELLED_MAINTENANCE --> [*] : 取消并通知，不记违约
    note right of CHECKED_IN
        COMPLETED 仅为展示值
        持久状态保留 CHECKED_IN
    end note
```

签到故障保护需另行评审。现有定时任务不识别身份服务中断区间。

## 04 · 资源维护与运营

```mermaid
flowchart TD
    A["管理员经 M2 校验权限"] --> B{"操作"}
    B -->|"登记或修改资源"| C["校验开放时间、座位编号和所属教室"]
    C --> D{"已有资源且涉及可用性？"}
    D -->|"是"| E["锁定教室，核对有效个人预约和整室占用"]
    E --> F{"影响已有使用？"}
    F -->|"是"| G["409 ACTIVE_RESERVATIONS<br/>保留原规则和预约"]
    F -->|"否"| H["保存并审计，按变更类型推进资源版本"]
    D -->|"否"| H
    B -->|"修改策略"| I{"取值合法且策略版本一致？"}
    I -->|"否"| J["400 修正参数或 409 刷新版本"]
    I -->|"是"| K["策略版本加一，记录审计<br/>新建和再约采用新值"]
    B -->|"运营统计"| L["按预约开始日期和教室筛选<br/>查看状态、时段、预约时长和违约"]
    B -->|"紧急不可用"| M["进入 M3 维修流程，开工后由 M1 下架"]
```

## 05 · 整室占用与撤销

```mermaid
sequenceDiagram
    actor U as 申请人
    actor P as 审批人
    participant A as M2 申请
    participant R as M1 资源
    U->>R: 查询教室与 availabilityVersion
    U->>A: 提交教室、时段、人数、用途与资源版本
    A->>R: 携本人身份读取教室当前可用性
    R-->>A: 读成功，尚未占用
    P->>A: 院系审批，随后资源审批，禁止自审
    alt 驳回、待审撤销或超时
        A-->>U: 结束申请，无资源需要释放
    else 两级同意
        A-->>U: RESOURCE_SYNC_PENDING
        A->>R: 异步 ACTIVE，申请 ID、来源版本、时段及预期资源版本
        R->>R: 锁教室，检查开放、版本、个人预约和其他限制
        alt 资源冲突或资源版本已变化
            R-->>A: 409，保留已有预约
            A-->>U: CONFLICT，刷新后重新提交
        else 响应丢失或依赖暂不可用
            A->>R: 重试相同 operationId 与原载荷
            R-->>A: 返回历史结果和 currentSourceState
            Note over A,R: 当前已取消则进入维修取消，已解除也不能批准
        else 确认当前为 ACTIVE
            R-->>A: APPLIED，当前有效
            A-->>U: APPROVED
            opt 开始前本人撤销，期间无维修取消
                U->>A: 请求撤销
                A-->>U: WITHDRAW_SYNC_PENDING
                A->>R: 同一来源提高版本，用新操作编号请求 RELEASED
                R-->>A: 确认已释放
                A-->>U: WITHDRAWN
            end
        end
    end
```

## 06 · 申请获批后遇到维修

```mermaid
sequenceDiagram
    actor U as 报修人与维修人员
    participant W as M3 工单与通知
    participant R as M1 公共资源层
    participant A as M2 整室申请
    U->>W: 报修，管理员派单，指定维修人员开工
    W->>R: START_PENDING，按工单请求 ACTIVE
    alt 依赖中断或请求被拒
        Note over W,R: 超时重试原操作，4xx 标记任务失败待检查
    else M1 接受维修
        R->>R: 同事务下架，取消重叠预约及整室占用，保存审计与任务
        R-->>W: 成功，工单进入 REPAIRING
        opt 命中个人预约
            R->>W: 通知维修取消，不记违约
        end
        opt 命中整室占用
            R->>A: 维修取消事件，携被取消的申请来源版本
            opt 回调失败或回执丢失
                R->>A: 重试同一 eventId 与载荷
            end
            A->>A: 去重并保护取消终态，审计与通知任务同事务
            A-->>R: 确认接收
            A->>W: 按申请唯一事件键投递取消通知
        end
        U->>W: 维修人员完工，等待管理员验收
        alt 退回
            W-->>U: 继续维修，限制保留
        else 通过
            W->>R: RELEASE_PENDING，只释放本工单来源
            R->>R: 保留其他限制，不恢复已取消的旧申请
            R-->>W: 成功，工单关闭
            W-->>U: 报修人可评价
        end
    end
```

## 07 · 双工单与迟到响应

```mermaid
flowchart TD
    S["同室两笔有效记录<br/>上午整室，下午个人座位"] --> A["工单 A 生效<br/>两笔均因维修取消，个人不记违约"]
    A --> B["工单 B 生效<br/>同一教室存在两个独立限制"]
    B --> C["仅解除 A"]
    C --> D{"仍有其他有效限制？"}
    D -->|"有 B"| E["仍不可约，不重复取消或发通知"]
    E --> F["验收并解除 B"]
    F --> G["重新判断启用、院系、开放和目标时段"]
    D -->|"没有"| G
    G --> H["满足条件可新约，旧申请保持取消"]
    A -.-> I["迟到的原批准请求使用旧 operationId 重放"]
    I --> J["历史 ACTIVE，当前 CANCELLED"]
    J --> K["M2 不恢复批准，取消任务与通知去重"]
    A -.-> L["同申请换新操作并提高版本请求 ACTIVE"]
    L --> M["409 SOURCE_TERMINAL"]
    M --> K
```
