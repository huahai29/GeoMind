# 知途技术设计

[项目首页](./README.md) · [评测方法与结果](./docs/evaluation.md) · [中转服务](./cloud/README.md) · [开发计划](./docs/development-plan.md)

知途在一部 Android 手机上管理待办、提醒和校园路线。设计围绕一个常见问题展开：**群里临时换了教室，如何让清单、闹钟和路线都指向新地点？**

假设明天 14:00 的大学物理课在一教 302，用户设了 13:30 的提醒。新消息只说“大学物理课改到二教 108”。应用需要找到原课程，保留时间和提醒，等用户确认后更新地点。若二教 108 尚无坐标，路线应先移除一教 302，提示用户补选新点。

本文按 [Android 实现基线 05c0521](https://github.com/huahai29/GeoMind/tree/05c0521) 说明运行行为。示例中的课程、时间和地点均为演示数据。

[架构](#系统架构) · [解析](#从消息到待核对提议) · [事务与提醒](#确认版本冲突与提醒恢复) · [顺路规划](#校园顺路规划) · [数据库](#room-数据模型)

## 系统架构

[架构拆分与验收](./docs/architecture-refactor.md) 记录当前分支的页面、状态所有权、依赖注入和数据库事务边界。

```mermaid
flowchart TB
    A["清单、分享与通知"] --> B["本地解析与提议生成"]
    B <-->|可选语义补充| C["团队中转与 DeepSeek Flash"]
    B --> D["Compose 核对界面"]
    D -->|用户确认| E["ProposalViewModel 与 ConfirmProposalUseCase"]
    E --> F[("Room 事项与变更记录")]
    F -->|待同步记录| G["提醒调度器"]
    G --> H["Android 闹钟与通知"]
    F -->|所选事项和地点| I["本地路线排序"]
    J["高德定位与步行路网"] --> I
    I --> K["路线、绕行时间与到达提示"]
```

| 业务决策 | 项目实现 | 外部能力 |
| --- | --- | --- |
| 哪段消息可能是待办 | 来源过滤、文本清洗、分段与时间归属 | Android 通知、系统分享、ML Kit 中文识字 |
| 是新任务还是旧安排变更 | 规则解析、原文校验、候选关联、旧消息保护 | 用户授权后可由 DeepSeek Flash 补充语义解析 |
| 确认后如何保持一致 | 版本校验、操作回执、变更历史和提醒补偿 | Room 事务、Android 闹钟与通知 |
| 途中先办哪件事 | 地点绑定、排列评分、到达时间与绕行估算 | 高德地图、定位和步行路段查询 |

业务代码位于 [com.geomind.app](./app/src/main/java/com/geomind/app/)。界面显示待核对提议，业务层决定可执行的动作。解析服务返回的结果不能直接改写数据库或设置闹钟。

## 从消息到待核对提议

### 输入和时间证据

| 输入 | 处理方式 | 信息不足时 |
| --- | --- | --- |
| 通知 | 检查监听授权、应用与会话范围，从消息列表、长文本、多行文本或标题与正文提取可见内容 | 过滤空壳和验证码。截断内容可转待补全，尝试打开原消息或用截图补全 |
| 截图 | 一次最多 9 张，在本机识字，清洗系统噪声并按聊天时间线分段 | 识字失败可重选或粘贴。截图生成时间只提供辅助线索 |
| 粘贴和系统分享 | 文本进入同一解析流程。分享会话记录输入、处理状态和待核对草稿 | 恢复未完成分享时检查 24 小时有效期及图片读取权限 |
| 手动创建 | 用户指定标题、地点及可选的截止和提醒时间 | 未选择提醒时保留空值 |

**发送时间、导入时间、事项时间、提醒时间**分别回答“消息何时发出”“何时收到输入”“何时要办”和“何时提醒”。例如同一张截图里，12 月 10 日和 11 日发出的两句“明天”分别指向 11 日和 12 日。缺少可靠发送时间时，导入时刻不能充当消息新旧的判断依据。新事项可用 `UNKNOWN_SOURCE_TIMESTAMP` 表示未知，更新时保留已有可信时间。

通知监听服务的内存队列容量为 32。待确认项与去重记录通过 Room 保存，收件箱清理时最多保留最近 200 条。预览正文取自内存缓存，进程重建后可能只剩提议中的证据。会话发现涉及通知标题，授权范围变更时还需检查在途结果能否继续使用。

[通知监听](./app/src/main/java/com/geomind/app/service/GeoMindNotificationListener.kt) · [通知存储](./app/src/main/java/com/geomind/app/service/NotificationCaptureStore.kt) · [分享恢复](./app/src/main/java/com/geomind/app/service/ShareImports.kt) · [截图识字](./app/src/main/java/com/geomind/app/engine/ScreenshotOcrEngine.kt)

### 端云解析与授权

```mermaid
flowchart TD
    B["L1 本地规则解析"]
    B --> C{"需要补充解析？"}
    C -->|否| D["沿用本地结果"]
    C -->|是| E{"授权与片段检查通过？"}
    E -->|否| D
    E -->|是| F["脱敏并发送文字片段"]
    F --> G{"L2 成功且授权有效？"}
    G -->|否| D
    G -->|是| H["核对原文并在本机匹配"]
    H --> I["合并候选或交给用户核对"]
    D --> I
```

L1 优先处理有明确格式的取件和账单消息。对仍需解析的内容，路由器排除闲聊、隐私上下文、已由本地处理的片段和长度不足 4 的片段。剩余片段超过 8 段或拼接后超过 2,400 个字符时跳过云解析。白名单通知的授权与粘贴、截图文字的授权分别控制。

客户端与团队中转当前统一使用 DeepSeek Flash（`deepseek-flash`）。模型用于提取候选语义，已有事项关联和变更确认留在手机上。

请求的用户消息包含 `source_app`（来源类别）、`message_time`（可为 `null`）、`masked_text` 和空数组 `candidate_tasks`。截图识字和已有待办匹配在手机上完成。脱敏可能遗漏未覆盖的表达。高德服务的坐标处理有独立授权，详见[数据流与中转配置](./cloud/README.md)。

客户端检查原文引用能否匹配输入片段，优先保留本地已确定的结果。对云端候选，应用在本机查找关联事项并检查动作是否合理。例如只有疑问语气的“这节课取消了吗？”不能凭模型回答撤销课程。关闭授权、请求异常或证据不匹配时，保留可用的本地结果。

[本地解析](./app/src/main/java/com/geomind/app/engine/LocalTaskParser.kt) · [分层路由](./app/src/main/java/com/geomind/app/engine/HybridTaskParseRouter.kt) · [请求与响应协议](./app/src/main/java/com/geomind/app/engine/DeepSeekL2Parser.kt) · [脱敏规则](./app/src/main/java/com/geomind/app/engine/PrivacyMasker.kt)

### 动作与增量更新

| 动作 | 用户看到的结果 |
| --- | --- |
| `CREATE` | 新事项及提取字段，可选择是否设置提醒 |
| `UPDATE` | 旧版本、新提议、原文依据及提醒选项 |
| `CANCEL` | 确认取消及撤销提醒 |
| `NEEDS_REVIEW` | 信息不全或目标有歧义，需人工选择或补充 |
| `DUPLICATE` | 提示可能重复，保留原事项 |
| `STALE_SOURCE` | 消息早于已确认来源，保留较新的安排 |
| `IGNORE` | 忽略该条输入 |

`TaskPatch` 表达本次提议要改动的字段。未提及的内容沿用原值，显式清除与缺省分开处理。换柜时可局部替换取件码，保留其他要求。只改时间时保留地点绑定，改到未建档地点时清除旧 `placeId`。多个同名地点由用户选定。只有在用户确认后，提议才进入写入流程。

### 模型返回示例

以“大学物理课改到二教108，时间不变”为例，下面只给出关联前的语义提议。设备用主题和引用查找现有课程。模型没有选择数据库记录的权限。

```json
{
  "items": [
    {
      "action": "UPDATE",
      "subject": "大学物理课",
      "keep": "时间不变",
      "patch": {
        "title": null,
        "detail_append": null,
        "detail_replace": null,
        "category": null,
        "deadline": null,
        "place_keyword": "二教108"
      },
      "time_uncertain": false,
      "reason": "只调整教室",
      "evidence_quote": "大学物理课改到二教108，时间不变"
    }
  ]
}
```

`detail_append` 表示新增要求，`detail_replace` 用于局部替换。时间明确时 `deadline` 采用 `yyyy-MM-dd HH:mm`。只有相对日期且缺少发送时间时，保留空时间并标记 `time_uncertain`，等待核对。旧消息与重复事项由设备结合历史记录判断。

### 教室号匹配

地点解析、别名查找和事项比对共用教室号规则。学武楼一零一、学武楼一〇一、学武楼一百零一和学武楼 １０１ 室指向同一房间。保留楼名、字母分区和前导零。只在地点字段内比较，通知原文、取件码和时间按各自规则处理。已有坐标在等价写法间保留，多个同名坐标交给用户选择。

### 同会话短窗补全

授权通知中独立的地点、时间或携带要求在本机解析。收件箱沿用 Room 7 的待核对提议，只存未关联的补充字段和脱敏预览。确认事务提交后，在内存中按应用包名、系统会话标识、事项 ID、版本和可信发送时间记录候选。撤权或进程结束后失去上下文，允许手动关联。

按队列核对时，只考虑最近 30 分钟内且早于补充消息的有效版本。唯一候选缺少对应字段时展示更新建议。已有值或多个候选时先由用户选择。时间未知时不使用通知到达时间替代。补全继续走原确认事务，确认前不修改事项、提醒或历史。

### 补充与变更核对

清单按事项类型提示待补充的时间或地点。对照卡显示原值、新值和预计提醒时间。候选不唯一时先选择目标。用户可保留原地点及坐标，或保留原时间和提醒提前量，取件和账单按完整提议核对。确认时将实际采纳的字段交给原事务复核版本，全部保留或放弃时只消费提议。

## 确认、版本冲突与提醒恢复

以下时序以修改已有事项为例。`operationId` 用于识别重复提交，`expectedVersion` 用于识别确认期间已被其他操作修改的事项。

```mermaid
sequenceDiagram
    actor U as 用户
    participant V as 应用
    participant R as Room
    participant S as 提醒调度器
    participant A as Android
    U->>V: 确认地点变更
    V->>R: 提交事项 ID、预期版本、操作 ID
    alt 已有匹配回执
        R-->>V: 返回已处理结果
    else 事项不存在或版本过期
        R-->>V: 拒绝写入
        V-->>U: 提示核对最新状态
    else 版本匹配
        R->>R: 原子写入版本及同步记录
        R-->>V: 提交成功
        V->>S: 处理待同步记录
        S->>R: 读取当前事项和旧请求码
        S->>A: 按需撤销旧提醒并调度当前提醒
        S->>R: 处理成功后移除待同步记录
    end
    A-->>S: 到达触发时间
    S->>R: 复核版本、提醒时间、请求码与完成状态
    S-->>U: 校验通过后展示当前提醒
```

- **两个提议基于同一版本。** 假设改地点和改时间都基于 v1。先确认地点得到 v2，再提交旧提议时必须重新核对 v2。成功写入 v3 后，两项修改才能同时保留。
- **主事务失败。** 写历史、回执或待同步记录发生异常时，事项更新一并回滚。新旧版本不能共用同一条主历史记录。
- **提交后进程退出。** 系统闹钟与数据库有各自的生命周期。恢复时按待同步记录读取最新事项，借旧请求码撤销原调度，再决定是否安排新提醒。执行出错时可再次处理。
- **旧闹钟仍被系统触发。** 投递前复核当前事项，拒绝过期或已完成的提醒。只改教室时保留尚未到期的提醒并更新版本。开机、时间变化或精确闹钟权限恢复后重新核对有效提醒。

**改期示例。** 若原课从 14:00 改为 16:00，原提醒为 13:30，默认沿用提前 30 分钟的设置，预览 15:30。已经过期的预览时间会被过滤。原本未设闹钟时，单纯改期不会自动开启提醒。

[变更与提醒预览](./app/src/main/java/com/geomind/app/engine/TaskLifecycleEngine.kt) · [事务与迁移](./app/src/main/java/com/geomind/app/data/GeoMindDatabase.kt) · [提醒调度](./app/src/main/java/com/geomind/app/service/TaskReminderScheduler.kt) · [事务回归用例](./app/src/androidTest/java/com/geomind/app/TaskRevisionTransactionTest.kt)

## 校园顺路规划

用户选择待办，可另设一个终点。只有能关联到有效地点的事项才能参与计算。程序分别统计**不同待办地点数**和**有效待办条数**。例如三条待办绑定同一个地点 ID，地点数为 1，待办条数为 3。

| 判断依据 | 小规模策略 | 超出范围时 |
| --- | --- | --- |
| 不同待办地点数 | 最多 4 个时可查询有向步行距离矩阵，去程和返程分别计算 | 先用本地估算排顺序，再查已选路段及起终点直达路段 |
| 有效待办条数 | 最多 8 条时枚举排列 | 比较最近优先和按截止时间生成的顺序，最多 32 条时还会尝试插入优化 |

每站按办完时间检查截止和关门约束。排序先比较错过的事项数，再比较累计超时。两者相同时，手动地图优先距离短的路线，顺路决策优先总用时短的路线。两种模式都计入到终点的路段。

**首页机会卡**　[候选筛选](./app/src/main/java/com/geomind/app/engine/HomeOpportunity.kt) 仅在高德服务就绪、系统定位权限有效且本次会话有两分钟内精度不超过 50 米的真实定位时启用。首页不发起定位或路网请求。根据类别和中文关键词筛选近期到场日程，最早日程同刻有多个候选或缺绑定地点时隐藏。打印暂估 5 分钟，取件、还书等暂估 3 分钟，预留 5 分钟。可确认一件打印任务为必要准备，选择绑定日程与打印事项的 ID 和版本，留在会话内。

**首页接入约定**　[顺路决策引擎](./app/src/main/java/com/geomind/app/engine/DetourDecision.kt) 接收明确的线下到场时间、预留分钟数和每项办理时间。调用方筛选未来两小时内的下一站，只给用户确认过的必要准备设置 `confirmedRequired`。直达也迟到时返回 `DIRECT_LATE`。必要准备缺地点、不能按时办完或挤占预留时返回 `REQUIRED_BLOCKED`。必要项都可完成时，最多再加一件可选事项。已有四件及以上必要项时只规划必要项。

`direct` 和 `via` 共用出发时刻。页面按 `advice` 判断是否推荐，受阻时的 `via` 仅供解释。总耗时含办理时间，`extraMinutes` 为总耗时减直达步行时间。直达或顺路任一路段缺少路网时，比较结果按估算展示。余量等于到场期限减预计到达时刻再减预留，恰好为零仍可行。实际预计到达晚于期限才标为预计迟到，其余按余量不足 5 分钟、5 至不足 10 分钟、至少 10 分钟分别标为时间紧张、有风险、较宽裕，分界待实走校准。

**绕行示例。** 从宿舍直接去二教要 12 分钟，经驿站的两段步行分别要 7 和 9 分钟。界面显示多走 `max(0, 7 + 9 − 12) = 4` 分钟。引擎另按每件事停留 4 分钟推算后续到达时间。用户若只看绕行数字，还需要给取件本身留时间。没有终点时，缺少直达基准，不计算这项差值。

缺失的路段以两点直线距离乘 1.25 后取整，按每分钟 75 米换算。估算距离不超过 15 米计 0 分钟，其余四舍五入且至少 1 分钟。围墙、校门开放时间和临时封路都会影响实际通行。地图以实线和虚线区分步行路网与估算段。

[排序与评分](./app/src/main/java/com/geomind/app/engine/RouteDetourEngine.kt) · [步行路网查询](./app/src/main/java/com/geomind/app/service/AmapWalkingRouteService.kt) · [真机验收方案](./docs/map-rendering-and-location.md)

## Room 数据模型

当前数据库版本为 **v6**，共 **11 张表**。图中实线表示声明了外键的关系，虚线表示代码按标识关联。通知收件箱和捕获日志各自独立清理。

```mermaid
erDiagram
    direction TB
    task_revisions }o--|| tasks : "版本历史"
    legacy_task_revisions }o--|| tasks : "迁移归档"
    share_import_sessions ||--o{ share_import_drafts : "会话草稿"
    places |o..o{ tasks : "可选地点"
    tasks |o..o{ task_write_receipts : "操作回执"
    tasks |o..o{ pending_reminder_changes : "提醒待同步"
    tasks |o..o{ reminder_traces : "提醒实例"
    notification_inbox
    capture_logs
```

| 数据表 | 关键字段与约束 | 在流程中的用途 |
| --- | --- | --- |
| `tasks` | `id`、`version`、`sourceTimestampMillis`、`remindAtMillis`、`placeId` | 当前有效安排与提醒依据 |
| `task_revisions` | `taskId + version` 唯一，保存新旧快照与证据 | 核对每次确认改了什么 |
| `legacy_task_revisions` | 保留历史记录 ID，关联原事项 | 迁移时保存同版本的其余历史 |
| `task_write_receipts` | `operationId` 主键，记录事项及版本 | 防止重复确认写入两次 |
| `pending_reminder_changes` | `taskId`、可空的 `oldRequestCode` | 删除事项后也能找到要撤销的旧提醒 |
| `reminder_traces` | `instance` 索引、`stage`、`result` | 追踪单次提醒从计划到投递的状态 |
| `places` | 名称、别名、坐标、关门时间、常用终点标记 | 绑定待办和选择终点 |
| `notification_inbox` | `id`、来源包、通知标题、接收时间、可空的 `payload` | 恢复待核对通知和去重 |
| `share_import_sessions` | `id`、分享文字或图片 URI、创建时间、处理状态 | 恢复中断的分享 |
| `share_import_drafts` | `sessionId` 外键、`payload` | 保存会话内的待核对内容 |
| `capture_logs` | 来源、脱敏摘要字段、解析层级、用户操作和时间 | 统计捕获与反馈 |

**升级路径。** v1→v2 加入回执，按确认时间和记录 ID 处理重复版本，保留旧历史。v2→v3 加入提醒同步队列。v3→v4 加入通知收件箱并清理旧日志摘要。v4→v5 引入分享会话和草稿。v5→v6 增加提醒追踪及实例索引。删除事项时，两张历史表级联清理。删除分享会话时，关联草稿一同清理。

[实体定义](./app/src/main/java/com/geomind/app/data/entity/Entities.kt) · [提醒追踪](./app/src/main/java/com/geomind/app/data/ReminderTrace.kt) · [查询与清理](./app/src/main/java/com/geomind/app/data/dao/GeoMindDaos.kt)

## 验证与演进

用[固定样本和评测口径](./docs/evaluation.md)检查动作、目标及字段，用 Room 插桩验证事务与恢复。设备相关的通知可见性、锁屏响铃、地图首帧与校园实走按[本轮验收计划](./docs/development-plan.md)记录。后台地理围栏提醒仍在评估，现有路线由用户主动选择待办和终点触发。
