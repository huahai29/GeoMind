# GeoMind · 181 项代码复查与修复建议（归档）

> 本报告记录提交 48cef3c 时的静态复查结果。181 条记录包含重复根因、待验证问题和改进建议。后续版本已处理其中部分问题，当前验收安排见[团队开发规划](../development-plan.md)。

[返回项目首页](../../README.md) · [缺陷修复记录](./BUGS.md) · [按模块查找](#modules) · [审查基线 48cef3c](https://github.com/huahai29/GeoMind/commit/48cef3caa4c9849ebd09c45031b39defd9a55d83)

本次静态复查涵盖 26 个模块。每个编号对应一条检查记录，重复根因保留原编号，便于追踪。复查当时尚未构建 APK、运行设备测试或取得崩溃栈。

|复核结论|数目|如何使用|
|---|---:|---|
|源码支持|73|代码可见相关行为或缺口，具体后果和发生率仍需验证|
|需限定|51|已有部分保护、触发条件有限或原描述需要修正|
|待验证|20|需要设备、日志、配置或故障注入才能定性|
|改进项|37|按体验目标和实测收益决定是否投入|

编号链接固定到审查提交。涉及缺失功能时，链接指向相应检查入口。P0、P1、P2 沿用原审查优先级，安排开发时应结合复核结论。040/045、068/089、076/141、115/116、123/166、165/168、169/179 建议合并跟踪。

## 建议处理顺序

1. **先保证任务更新不丢失（059、067–073、082、088–089、133）**。从同一 V1 分别创建改期和改地点提议，依次确认。当前两次都可写 V2。用任务 ID 和预期版本做条件更新，影响行数为零时重新展示差异。任务、唯一版本历史及待调度记录在同一事务提交，事务外执行可重试的提醒变更。注入历史写入失败时，原任务和闹钟应保持有效。
2. **发布前核对密钥和发送到云端的数据（033–034、049、163、169、179）**。普通 CI 用空密钥或模拟服务，检查既有构建是否含真实团队密钥，确认暴露后轮换。云端请求只传相关地点、候选和脱敏来源，使用模拟服务断言请求体。构建脚本不能证明曾发生泄露。
3. **解决后台提议丢失（001–016、077）**。把断连、过滤、解析、待确认和消费分开计数。持久化最小必要的待确认内容，重启可恢复，重复消息只处理一次，清统计不清收件箱，撤权或清空后旧请求不得回填。
4. **同时定位两类闪退**。先记录阶段与崩溃栈，避免先改算法再追原因。不要在日志里保存聊天原文、精确坐标或密钥。

## 闪退排查与补充验证

- **同一任务 V5**。V1 到 V5 经过四次更新。第五次更新分监听、解析、展示、确认、数据库写入和调度记录。分别测试串行更新至 V50 与两个旧提议交错提交。[历史列表取五条](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/ui/GeoMindApp.kt#L774)只是展示上限。若在确认前就退出，应先查监听至展示链路。
- **地图首帧**。先禁用定位和路网，仅用固定点冷启动地图，再逐步加定位、路网、覆盖物。另测纯定位无地图。记录创建、附着、首次布局、首绘、释放及 Java 或原生异常。首次进入即闪退不能仅由滚动回收解释。
- **后续刷新**。保留顶部卡片视觉，移出 [LazyColumn](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/ui/GeoMindApp.kt#L903)。复用地图，按差异更新标记和折线，保留用户视角。已有布局回调，增加有效尺寸、当前实例和路线版本判断。同页滚动和重新定位时新增地图实例目标为零。[定位成功会请求刷新](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/viewmodel/GeoMindViewModel.kt#L790)，不代表每次都实际联网。站点不变且离上次规划起点小于 20 米时可先只动标记，手动重算除外。60 秒、100 米可作为待校准的室内定位门槛。
- **已有测试**。核对了 7 个测试文件。核心逻辑与通知队列测试不能覆盖 Room 故障和进程重启，通知过滤与 OCR 文本测试不能替代真机输入，路网逻辑测试不能证明地图渲染稳定，模型契约和可选在线评估也无法替代发送字段检查。未见对应的 Android 仪器测试。
- **权限复核**。[全屏提醒检测](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/ui/GeoMindApp.kt#L1212)及[设置入口](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/ui/GeoMindApp.kt#L1305)已存在，按 [Android 14 全屏通知说明](https://developer.android.com/about/versions/14/behavior-changes-14#secure-fsi)验证拒绝授权后的普通通知。
- **额外解析样例**。用 PowerShell 的 .NET 正则对照源码模式，未跑 Kotlin 端到端。输入“大物实验课改到明天下午三点”，[地点规则](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/LocalTaskParser.kt#L336)捕获“明天下午三点”。输入“下午3点半”，[时间规则](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/LocalTaskParser.kt#L375)只匹配“下午3点”，后续分钟默认为零。建议先识别时间跨度，再提取地点，并让点半分支优先匹配。回归断言应包括旧地点保持不变和结果为 15:30。

<a id="modules"></a>

## 模块索引

|模块|编号|合计|源码支持|
|---|---|---:|---:|
|[01 · 通知监听服务](#m01)|001–009|9|6|
|[02 · 通知状态与队列](#m02)|010–016|7|5|
|[03 · 通知字段提取与过滤](#m03)|017–022|6|2|
|[04 · 本地解析](#m04)|023–032|10|6|
|[05 · 云端解析](#m05)|033–041|9|6|
|[06 · 端云路由](#m06)|042–046|5|1|
|[07 · 脱敏与候选筛选](#m07)|047–051|5|3|
|[08 · OCR 图片识别](#m08)|052–058|7|3|
|[09 · 版本与生命周期](#m09)|059–066|8|3|
|[10 · 业务协调与状态管理](#m10)|067–081|15|10|
|[11 · Room 数据模型](#m11)|082–087|6|3|
|[12 · 数据库访问](#m12)|088–093|6|3|
|[13 · 数据库基础设施](#m13)|094–098|5|0|
|[14 · 定位与高德步行路网](#m14)|099–106|8|1|
|[15 · 地图渲染与选点](#m15)|107–114|8|4|
|[16 · 顺路规划算法](#m16)|115–121|7|0|
|[17 · 系统提醒调度](#m17)|122–129|8|2|
|[18 · 全屏响铃界面](#m18)|130–136|7|2|
|[19 · Compose 主界面](#m19)|137–148|12|3|
|[20 · 日期时间选择器](#m20)|149–153|5|1|
|[21 · 视觉主题](#m21)|154–156|3|0|
|[22 · 分享入口与应用生命周期](#m22)|157–160|4|2|
|[23 · 全局初始化](#m23)|161–164|4|2|
|[24 · 权限、备份、系统兼容](#m24)|165–168|4|1|
|[25 · 发布安全及性能](#m25)|169–175|7|1|
|[26 · 持续集成与交付](#m26)|176–181|6|3|

<a id="m01"></a>

## 1. GeoMindNotificationListener.kt · 通知监听服务

|源码|原级别|关注点|复核|依据与建议|
|---|---|---|---|---|
|[001](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/service/GeoMindNotificationListener.kt#L63)|P0|断开后仅更新连接状态，缺少主动恢复路径|源码支持|断开回调只改状态。未见主动重绑，断连时长需实测。<br>**建议** 在授权有效且适用的断开状态使用 `requestRebind(ComponentName)`。避免循环重绑。记录连接时间，提供状态诊断与权限引导|
|[002](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/service/GeoMindNotificationListener.kt#L149)|P0|后台解析只推送内存提议，未发主动通知|源码支持|提议推入内存队列，未见此路径发出可见提醒。先明确后台提示偏好。<br>**建议** 提议入库后发送独立通知渠道的待确认通知。处理通知权限关闭、通知聚合和深链跳转|
|[003](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/service/GeoMindNotificationListener.kt#L130)|P1|每条完整通知各自 launch，无业务并发上限|源码支持|逐条启动协程。线程池不能代替业务队列容量限制。<br>**建议** Room 持久化收件箱 + 有界消费者。初始并发 1～2，可配置。按事项串行提交，队列过载可观测|
|[004](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/service/GeoMindNotificationListener.kt#L71)|P0|服务销毁时取消 serviceScope，未完成工作未持久化|源码支持|销毁时取消作用域，未完成的消息没有持久化恢复点。<br>**建议** 接收后尽快持久化最小必要内容。使用租约/状态机恢复处理中任务，WorkManager 用于可靠重试而非实时监听|
|[005](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/service/GeoMindNotificationListener.kt#L201)|P1|正文 hashCode 与 5 秒窗口去重|需限定|去重键包含包名，同一应用内不同会话仍可能误合并。<br>**建议** 使用通知 key、来源、消息时间及稳定摘要形成幂等键，区分新消息与通知更新，持久化有期限的去重记录|
|[006](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/service/GeoMindNotificationListener.kt#L151)|P1|解析异常分支仍记录完整正文指标，缺少失败分类|需限定|完整正文计数衡量采集，解析成功率应单列。异常分支也应传播取消。<br>**建议** 分离捕获成功、解析成功、失败、忽略等指标。记录脱敏异常类别与阶段，协程取消须重新抛出|
|[007](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/service/GeoMindNotificationListener.kt#L130)|P0|已启动任务没有统一的授权代次校验|源码支持|检查发生在启动前，撤权后仍需在请求与写回前复核。<br>**建议** 关闭权限/白名单时取消对应任务。在联网和入库前二次检查配置 generation。已发请求不能承诺撤回|
|[008](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/service/GeoMindNotificationListener.kt#L138)|P0|以 sbn.postTime 作为消息发送时间|源码支持|通知发布时间不能保证是原始消息发送时间。<br>**建议** 优先提取真实消息时间。无法确认时标为未知，通知发布时间单独存储。确认前重新验证时间顺序|
|[009](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/service/GeoMindNotificationListener.kt#L175)|P1|MessagingStyle 的全部历史消息被拼接解析|需限定|拼接的是当前通知携带的 messages，无法据此断定读取了完整聊天历史。<br>**建议** 按消息 ID/发送时间增量处理。旧消息仅作必要上下文，不作为新的可执行事项|

[返回模块索引](#modules)

<a id="m02"></a>

## 2. NotificationCaptureStore.kt · 通知状态与队列

|源码|原级别|关注点|复核|依据与建议|
|---|---|---|---|---|
|[010](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/service/NotificationCaptureStore.kt#L62)|P0|待确认提议使用内存 StateFlow|源码支持|原子取走能防进程内重复消费，进程退出仍会丢失。<br>**建议** 新建 PendingProposal 表，持久化 ID、状态、patch、目标版本与最少证据。UI 观察数据库|
|[011](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/service/NotificationCaptureStore.kt#L122)|P1|提议列表持续追加且无管理策略|源码支持|追加没有总量上限，消费者取走时会清空。<br>**建议** 数据库分页。过期/重复合并。明确保留期限和容量。不得静默丢弃有效事项|
|[012](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/service/NotificationCaptureStore.kt#L129)|P1|残缺卡片 `.take(5)` 丢弃旧卡片|需限定|这里只保留最近五张残缺卡片，与任务版本无关。<br>**建议** 持久化残缺记录或提供历史入口。设容量与过期提示。PendingIntent 失效时回退到打开来源 App。此限制本身不会引发数组越界|
|[013](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/service/NotificationCaptureStore.kt#L65)|P1|指标仅存内存|改进项|先定义统计周期，再决定是否跨重启保存。<br>**建议** Room 聚合统计或脱敏持久化计数，设置保留期限与清除入口|
|[014](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/service/NotificationCaptureStore.kt#L107)|P1|配置更新采用读-改-写，缺少统一串行协议|源码支持|初始化保护不覆盖并发更新全过程。<br>**建议** 用 DataStore `updateData` 或串行 mutex 更新。保证磁盘与观察状态一致|
|[015](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/service/NotificationCaptureStore.kt#L158)|P0|清空指标同时清空待处理提议和残缺卡片|源码支持|清统计同时清 Store 中的提议和卡片，已转入 ViewModel 的提议不受影响。<br>**建议** 分离 clearMetrics、clearInbox、clearPending。敏感删除需独立确认并明确范围|
|[016](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/service/NotificationCaptureStore.kt#L158)|P0|清理数据未与解析生产者建立统一屏障|源码支持|清空后在途解析仍可写回，需要使旧请求失效。<br>**建议** 清理前停止相关消费者并提升数据代次。事务清理。所有迟到结果在提交前检查代次|

[返回模块索引](#modules)

<a id="m03"></a>

## 3. NotificationCaptureEngine.kt · 通知字段提取与过滤

|源码|原级别|关注点|复核|依据与建议|
|---|---|---|---|---|
|[017](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/NotificationCaptureEngine.kt#L171)|P0|验证码识别依赖中文固定关键词|源码支持|敏感词表有限，建议用中英文混合样本验证漏识别。<br>**建议** 在任何外发前增加中英文 OTP、认证来源及高风险模式拦截。对真实合成样本做负向测试|
|[018](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/NotificationCaptureEngine.kt#L234)|P1|混合消息命中验证码关键词时整条丢弃|源码支持|命中时整条过滤。若要保留其他事项，应先在本地隔离敏感片段。<br>**建议** 默认阻断敏感部分外发。在可安全分段时，仅本地提取独立的非敏感事项，无法分离则宁可不外发|
|[019](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/NotificationCaptureEngine.kt#L118)|P1|QQ 过滤依赖通知标题关键词|需限定|标题参与筛选，实际误判率取决于通知格式。<br>**建议** 优先使用可获得的会话标识和用户明确授权的群列表。标题关键词仅作辅助，无法确定时保守处理|
|[020](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/NotificationCaptureEngine.kt#L206)|P1|按字段优先级选择单一正文|需限定|优先级有助于避免重复，需测试高优先级正文截断的情况。<br>**建议** 比较字段完整性，结构化合并去重。按来源建立真实通知字段样本，禁止无条件拼接全部正文|
|[021](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/NotificationCaptureEngine.kt#L175)|P1|截断判断主要依赖省略号和固定提示语|需限定|规则可见，无法仅凭源码推断漏检率。<br>**建议** 结合来源、通知结构和可执行信息完整性判定，给出“信息不完整”状态而非臆造内容|
|[022](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/NotificationCaptureEngine.kt#L297)|P2|来源类别按字符串包含规则判断|改进项|有稳定包名时优先使用包名，再回退到文本。<br>**建议** 按稳定 package / sourceType 映射。分类优先级显式化，未知来源保留独立类别|

[返回模块索引](#modules)

<a id="m04"></a>

## 4. LocalTaskParser.kt · 本地解析

|源码|原级别|关注点|复核|依据与建议|
|---|---|---|---|---|
|[023](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/LocalTaskParser.kt#L252)|P0|校园任务匹配使用通用核心词|源码支持|多个不同课程可共享“作业”等泛词。<br>**建议** 引入课程全名、来源会话、日期、活动标识多维匹配。低置信度不自动关联|
|[024](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/LocalTaskParser.kt#L251)|P0|多个候选时取 firstOrNull|源码支持|首个匹配胜出，交换候选顺序可作为回归用例。<br>**建议** 候选排序与置信度差值判断。并列候选交用户选择。测试同名不同日期|
|[025](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/LocalTaskParser.kt#L389)|P0|相对日期主要支持今天/明天/后天|源码支持|下周三 14:00 可能沿用基准日期，缺少具体钟点时则返回空。<br>**建议** 使用明确日期解析器和固定时钟/时区测试。未支持表达返回待核对，不默认当天|
|[026](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/LocalTaskParser.kt#L336)|P0|改到/调到后的通用文本正则可把时间短语当地点|源码支持|地点正则能捕获时间短语。只有后续匹配旧任务并采纳更新才可能影响地点绑定。<br>**建议** 时间与地点实体先分离。限定地点模式、排除时间词。补充时间单改/地点单改/同时改测试|
|[027](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/LocalTaskParser.kt#L128)|P0|快递换柜与超时提醒匹配条件过宽|需限定|有匹配条件，多件快递同时在途时应测歧义。<br>**建议** 使用旧取件码、运单、柜号、来源和时间联合匹配。无法唯一定位时要求确认|
|[028](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/LocalTaskParser.kt#L215)|P1|无明确截止的账单默认加24小时|需限定|需要消息基准时间才可推算，界面应区分推算和明确截止。<br>**建议** 截止未知置空。另设“建议核对时间”字段，不与真实截止混用|
|[029](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/LocalTaskParser.kt#L68)|P1|分号和换行直接拆分|源码支持|分句可能拆开事项与补充说明。<br>**建议** 基于消息块、指代、上下文拆分。保留关联片段。用多事项样本评测|
|[030](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/LocalTaskParser.kt#L404)|P1|缺少取消事项专门动作|源码支持|未见独立取消动作，需定义取消与完成的区别。<br>**建议** 新增显式 CANCEL 提议及状态。用户确认后取消提醒、移除路线并保存历史|
|[031](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/LocalTaskParser.kt#L218)|P1|本地账单解析直接返回 CREATE|需限定|本地分支生成新建提议，最终是否重复入库还取决于确认路径。<br>**建议** 按服务/账期/金额/来源形成账单身份，重复或变更走匹配与确认|
|[032](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/LocalTaskParser.kt#L50)|P1|缺少结构化置信度与原因|改进项|优先为候选冲突提供可解释原因。<br>**建议** 输出每个字段置信等级、匹配证据和待核对字段。通过标注样本校准，不用虚假概率|

[返回模块索引](#modules)

<a id="m05"></a>

## 5. DeepSeekL2Parser.kt · 云端解析

|源码|原级别|关注点|复核|依据与建议|
|---|---|---|---|---|
|[033](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/DeepSeekL2Parser.kt#L105)|P0|known_places 发送全部地点名称|源码支持|名称列表未按本次消息裁剪。仅云解析执行时涉及传输。<br>**建议** 本地匹配优先。必要时仅传少量相关且脱敏的候选，增加实际请求体断言|
|[034](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/DeepSeekL2Parser.kt#L99)|P0|source_app 原样传输|源码支持|来源标签可能拼入通知标题，不能假定只有包名。<br>**建议** 外发仅传稳定来源类别，真实会话标识本地保留。测试请求体不存在原群名|
|[035](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/DeepSeekL2Parser.kt#L75)|P1|OkHttp 同步 execute 未与协程取消直接绑定|源码支持|同步调用未绑定取消。停止等待后请求可能仍在执行。<br>**建议** 封装可取消 suspend HTTP 调用，取消时 `Call.cancel()`。正确传播 CancellationException|
|[036](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/DeepSeekL2Parser.kt#L319)|P1|仅设置连接、读写超时，未配置总调用期限|源码支持|各阶段超时不能保证整次调用有统一时限。<br>**建议** 配置 `callTimeout` 及业务 deadline。超时明确降级。禁止取消后继续提交结果|
|[037](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/DeepSeekL2Parser.kt#L183)|P1|模型 items 和文本缺少显式业务长度上限|源码支持|缺少业务条数和字段长度上限，实际响应还受服务端限制。<br>**建议** 限制响应体大小、items 数、字段长度。超限拒绝或分批并提示|
|[038](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/DeepSeekL2Parser.kt#L198)|P0|已有目标 ID 与时间守卫，但字段级业务验证不充分|需限定|已有目标和时间校验，仍需检查字段组合及长度。<br>**建议** 统一 Schema 与业务校验层。验证 action、目标状态、字段范围、时间依据，拒绝非法 patch|
|[039](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/DeepSeekL2Parser.kt#L202)|P1|模型 evidence_quote 未强制与输入对应|源码支持|还原引文后缺少与原文的对应校验。<br>**建议** 原文片段由本地索引/匹配生成。模型提供的证据不在原文中则标记不可信|
|[040](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/DeepSeekL2Parser.kt#L179)|P0|L2 成功返回空列表时直接作为结果|需限定|缺失 items 与合法空结果都可能得到空列表。应区分格式异常、明确忽略和低置信度。<br>**建议** 将明确忽略、空结果和结构异常分开处理。结构异常时仅展示可信本地候选供确认。|
|[041](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/DeepSeekL2Parser.kt#L77)|P1|缺少统一错误类型及受控重试|改进项|优先区分可重试错误，避免重复计费。<br>**建议** 分类 401/429/5xx/超时。仅可重试错误指数退避、有限次数。用户可手动重试|

[返回模块索引](#modules)

<a id="m06"></a>

## 6. HybridTaskParseRouter.kt · 端云路由

|源码|原级别|关注点|复核|依据与建议|
|---|---|---|---|---|
|[042](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/HybridTaskParseRouter.kt#L75)|P1|L1 直出主要限于简单快递/账单 CREATE|改进项|直出范围是策略选择，先用标注样本比较准确率与成本。<br>**建议** 用样本验证高置信 L1 校园场景。逐步放宽路由，不能以降低准确率换速度|
|[043](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/HybridTaskParseRouter.kt#L49)|P1|L1 无结果也可能调用 L2|需限定|本地无结果时云端仍可补漏，需验证非任务消息的调用量。<br>**建议** 添加高精度无关消息预筛。对疑似事项仍允许 L2，监控漏召回率|
|[044](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/HybridTaskParseRouter.kt#L35)|P1|L1 和 L2 独立构造脱敏数据|改进项|两次构造应验证映射一致性，未证明造成显著耗时。<br>**建议** 抽出可复用的解析上下文。L1 仅使用必要本地信息，外发前单独强制脱敏|
|[045](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/HybridTaskParseRouter.kt#L58)|P0|L2 空结果没有可靠本地保留机制（同040）|需限定|同 040。明确忽略时无条件恢复本地结果会引入误报。<br>**建议** 复用 040 的结构化结果，测试明确忽略、空数组、缺字段和请求失败四条路径。|
|[046](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/HybridTaskParseRouter.kt#L49)|P1|缺少全局 AI 并发、预算和熔断|源码支持|未见统一业务预算和在途上限。<br>**建议** 共享请求调度器。用户级限流、日预算、熔断与本地降级。可观测队列|

[返回模块索引](#modules)

<a id="m07"></a>

## 7. PrivacyMasker.kt · 脱敏与候选筛选

|源码|原级别|关注点|复核|依据与建议|
|---|---|---|---|---|
|[047](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/PrivacyMasker.kt#L152)|P0|脱敏主要覆盖手机号、取件码、长数字|源码支持|规则只覆盖特定模式，不能保证移除所有个人信息。<br>**建议** 定义外发字段白名单。扩展敏感识别，无法可靠处理的文本仅本地处理或由用户审阅|
|[048](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/PrivacyMasker.kt#L152)|P0|姓名、邮箱、短学号、具体地址等覆盖不足|源码支持|应增加联系人、群名、地址等脱敏样本，并检查最终请求体。<br>**建议** 对姓名/地址使用本地识别和用户配置。对邮箱、学号增加模式。实际序列化请求体测试，不宣称绝对零泄露|
|[049](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/PrivacyMasker.kt#L131)|P0|候选任务少于上限时全部选择|源码支持|候选不超过上限时全选，超过时也未见最低相关性门槛。<br>**建议** 无论任务多少均按相关性筛选。零相关返回空。候选仅提供完成消歧所需字段|
|[050](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/PrivacyMasker.kt#L134)|P1|候选以字串相似度排序|需限定|排序还使用地点、快递及截止等特征，单说字串相似度不完整。<br>**建议** 综合课程身份、来源、时间和类别。加入召回评测，候选不足时请用户选择|
|[051](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/PrivacyMasker.kt#L88)|P1|占位符冲突及模型改写占位符缺少覆盖|待验证|用原文自带占位符、模型改写及丢失占位符做往返测试。<br>**建议** 使用请求级唯一 token 与精确替换。验证返回 token 属于本次映射。拒绝未知 token，增加恶意/异常样本|

[返回模块索引](#modules)

<a id="m08"></a>

## 8. ScreenshotOcrEngine.kt · OCR 图片识别

|源码|原级别|关注点|复核|依据与建议|
|---|---|---|---|---|
|[052](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/ScreenshotOcrEngine.kt#L103)|P0|整图文本共用最后一个聊天时间条|源码支持|同一截图多条消息可能共用最后识别的时间。<br>**建议** 输出 `List<OcrMessageSegment>`，每段携带独立时间与置信度。无时间段标 UNKNOWN|
|[053](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/ScreenshotOcrEngine.kt#L143)|P1|缺年份日期默认当前年份|源码支持|缺年份采用参考年份，跨年消息可能被当成未来消息。<br>**建议** 结合可信截图日期和跨年规则。无法确定则请用户核对，不自动写入可信时间|
|[054](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/ScreenshotOcrEngine.kt#L85)|P1|缺少发送者/消息气泡级结构|改进项|缺少气泡结构，先评估多消息截图的错误率。<br>**建议** 利用 OCR 坐标分组、聊天布局和时间条。保留每块来源与位置，不能可靠分组时提示|
|[055](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/ScreenshotOcrEngine.kt#L190)|P1|不同批次识别缺少统一并发限制|源码支持|单批限制与跨批并发是两个问题。<br>**建议** 单一 OCR 作业调度器、单批或小并发、任务取消。测多批图片内存峰值|
|[056](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/ScreenshotOcrEngine.kt#L276)|P1|取消时 ML Kit 任务与资源释放时序|待验证|需记录识别完成、取消和位图回收顺序，未证明提前释放。<br>**建议** 依据 SDK 任务生命周期管理图片所有权。避免仍在使用时回收。测试取消、退出、旋转|
|[057](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/ScreenshotOcrEngine.kt#L195)|P2|超9张已有限制和部分提示，但需确认被跳过图片可见|需限定|已有数量限制及反馈，需检查实际界面能否看见跳过数量。<br>**建议** 明示已处理/未处理文件数与清单，支持继续处理剩余图片|
|[058](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/ScreenshotOcrEngine.kt#L245)|P1|OCR 错字缺少字段可信度校验|改进项|优先让用户核对时间、地点和取件码。<br>**建议** 高风险字段展示原图证据、校验格式并允许修正。评测低清晰度截图|

[返回模块索引](#modules)

<a id="m09"></a>

## 9. TaskLifecycleEngine.kt · 版本与生命周期

|源码|原级别|关注点|复核|依据与建议|
|---|---|---|---|---|
|[059](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/TaskLifecycleEngine.kt#L159)|P0|更新引擎接受旧快照，不负责校验最新版本|需限定|纯函数接收旧对象合理，提交时校验应由数据库写入层负责。<br>**建议** 在调用层统一事务内读取最新事项，校验 expectedVersion 和消息时间，再调用纯函数。冲突需重新生成 Diff|
|[060](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/TaskLifecycleEngine.kt#L181)|P0|patch 的 null 同时承担未提供字段，无法表达显式清除|源码支持|需要区分保留、设置和清空。<br>**建议** 使用 Keep/Set/Clear 三态字段。JSON schema 区分缺省与 null，确认界面展示清除效果|
|[061](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/TaskLifecycleEngine.kt#L309)|P1|空地点在 resolveUpdatedPlace 中保留旧值|源码支持|空地点保留旧值，显式移除需要独立操作。<br>**建议** 手动编辑提供明确清除动作。同步清空 placeId、placeKeyword 与路线选择|
|[062](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/TaskLifecycleEngine.kt#L288)|P0|地点采用 firstOrNull 与模糊包含匹配|源码支持|同名、别名重叠时结果依赖列表顺序。<br>**建议** 优先精确房间号，再唯一别名。楼栋与房间拆分，冲突时禁止自动绑定|
|[063](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/TaskLifecycleEngine.kt#L339)|P1|detailAppend 通过字符串追加，缺少结构化上限|改进项|有部分重复保护，建议测试长周期追加。<br>**建议** 将要求结构化为条目，语义去重并支持撤销。限制当前详情长度，完整历史单独保存|
|[064](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/TaskLifecycleEngine.kt#L331)|P1|取件码替换匹配详情中首个类似编号|需限定|首个匹配编号可能被替换，无匹配时还需检查旧备注是否保留。<br>**建议** 独立 pickupCode 字段。仅替换明确标注的旧取件码，保持其他字段不变|
|[065](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/TaskLifecycleEngine.kt#L356)|P0|闹钟编号由时间、ID、版本散列生成，未保证全局唯一|待验证|散列没有唯一保证，是否覆盖还取决于 PendingIntent 的其他标识。<br>**建议** 使用持久化唯一标识与独立 Intent data URI。校验所有活跃调度标识，避免以散列作为唯一性保证|
|[066](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/TaskLifecycleEngine.kt#L345)|P1|改期时按固定默认策略重新计算提醒|需限定|默认重算策略可见，先确定手动提醒在改期时应如何保留。<br>**建议** 存储提醒策略（固定时间/相对截止偏移/不提醒）。改期按用户原策略重算并展示|

[返回模块索引](#modules)

<a id="m10"></a>

## 10. GeoMindViewModel.kt · 业务协调与状态管理

|源码|原级别|关注点|复核|依据与建议|
|---|---|---|---|---|
|[067](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/viewmodel/GeoMindViewModel.kt#L627)|P0|confirmProposal 使用 proposal.targetTask 旧快照（BUG-01）|源码支持|确认时直接使用旧对象，未检查当前版本。两个 V1 提议可分别生成 V2。<br>**建议** 按 ID 在事务内重读最新任务，比较版本、可信消息时间和完成状态。冲突时重新生成 Diff|
|[068](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/viewmodel/GeoMindViewModel.kt#L651)|P0|任务更新与历史插入分离|源码支持|任务更新与历史插入之间还执行提醒操作，异常可能导致历史缺失。<br>**建议** Room withTransaction 原子写入任务和历史。同时记录待执行提醒调度操作。事务失败完整回滚|
|[069](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/viewmodel/GeoMindViewModel.kt#L640)|P0|数据库提交前取消旧闹钟|源码支持|取消旧闹钟早于任务写入。先提交数据和待调度记录，再幂等执行与补偿。<br>**建议** DB 事务先提交新状态及调度 outbox。提交后幂等撤旧挂新，失败可恢复。保留投递前版本校验|
|[070](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/viewmodel/GeoMindViewModel.kt#L369)|P0|部分 viewModelScope.launch 未处理业务异常|需限定|部分入口未兜住存储异常，具体崩溃需故障注入。<br>**建议** 对业务用例建立异常边界、正确传播取消、提供失败状态和脱敏堆栈。优先采集实际 FATAL EXCEPTION，禁止靠吞异常掩盖错误|
|[071](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/viewmodel/GeoMindViewModel.kt#L375)|P0|editTask 接收整个旧任务快照|源码支持|编辑保存应携带预期版本，冲突时重新展示差异。<br>**建议** 传 taskId、expectedVersion 和用户修改的字段。乐观锁与冲突提示，不覆盖未编辑字段|
|[072](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/viewmodel/GeoMindViewModel.kt#L433)|P0|完成/撤销完成直接 copy 传入对象|源码支持|完成状态变更可能连同旧字段写回，改为条件更新指定列。<br>**建议** DAO 使用针对完成字段的条件 UPDATE，按 ID 读取最新数据并协调提醒状态|
|[073](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/viewmodel/GeoMindViewModel.kt#L836)|P0|选点绑定直接 copy targetTask|源码支持|选点绑定也要检查目标版本，避免覆盖其他编辑。<br>**建议** 事务内重读任务，按版本校验和字段级更新。地点与绑定一起提交，批量关联需明确确认|
|[074](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/viewmodel/GeoMindViewModel.kt#L600)|P1|确认 CREATE 固定 sourceType=SHARE_OCR|源码支持|统一写成 SHARE_OCR 会混淆经同一入口确认的真实来源。<br>**建议** 解析上下文携带真实 SourceType、package 和导入方式，创建和更新时持久化|
|[075](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/viewmodel/GeoMindViewModel.kt#L462)|P0|分享/文本默认当前时间，新建也以 now 补未知时间（BUG-02）|源码支持|未知时间落为当前时间，可能干扰后续新旧判断。分开发送时间和接收时间。<br>**建议** 将 sourceTimestampMillis 改为可空。单独保存 importedAt。相对日期要求可信基准|
|[076](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/viewmodel/GeoMindViewModel.kt#L581)|P0|确认操作没有统一幂等键及提交中互斥|源码支持|未见贯穿确认与写库的幂等标识，按钮防抖不足以处理重放。<br>**建议** 提议稳定 ID + 数据库唯一约束。事务内消费提议。UI 禁用提交中按钮，失败恢复|
|[077](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/viewmodel/GeoMindViewModel.kt#L902)|P0|clearAllLocalData 未清地点及 ViewModel 内待确认提议|需限定|地点与已转入界面的待确认项可能保留。界面文案仅列待办、历史、日志，先明确范围。<br>**建议** 先明确清理范围并区分统计和待确认数据。若删除全部地点，避免重启自动导入演示数据。|
|[078](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/viewmodel/GeoMindViewModel.kt#L904)|P0|清理时依赖 tasks.value 取消闹钟|需限定|取消依赖当前状态快照，建议验证冷启动立即清空。<br>**建议** 直接读取数据库中全部调度登记。以持久化调度 ID 执行撤销，启动时核对孤立调度|
|[079](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/viewmodel/GeoMindViewModel.kt#L61)|P1|单一 ViewModel 包含解析、地图、提醒、数据库和界面状态|改进项|按可独立验证的写入、解析、地图职责拆分。<br>**建议** 按功能抽 Repository、UseCase、Coordinator。按页面拆 ViewModel，共享业务状态只保留一处|
|[080](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/viewmodel/GeoMindViewModel.kt#L209)|P0|首次启动自动生成演示任务并调度真实闹钟|源码支持|地点为空时会初始化演示数据并调度提醒。若清空地点，需防止下次启动重新播种。<br>**建议** 演示模式显式选择，独立数据集/数据库。默认真实用户空白，不自动挂闹钟|
|[081](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/viewmodel/GeoMindViewModel.kt#L215)|P1|固定演示校园坐标与真实定位可同时用于路线|需限定|演示坐标与实测起点可能混用，无法单凭这点解释定位偏差。<br>**建议** 区分 Demo/真实校园配置。校验校园地理范围与起点距离，超范围提醒并禁用错误规划|

[返回模块索引](#modules)

<a id="m11"></a>

## 11. Entities.kt · Room 数据模型

|源码|原级别|关注点|复核|依据与建议|
|---|---|---|---|---|
|[082](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/data/entity/Entities.kt#L68)|P0|历史表只有 taskId 索引，未约束 taskId+version 唯一|源码支持|历史仅按任务建索引。增加唯一约束前需先检查存量重复数据。<br>**建议** 增加联合唯一索引。迁移前检测并保留冲突记录。更新入口事务化，避免 REPLACE 悄悄覆盖|
|[083](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/data/entity/Entities.kt#L48)|P1|tasks.placeId 无地点外键|改进项|未设外键，应先定义删除地点后任务如何处理。<br>**建议** 加索引及外键 ON DELETE SET NULL，保留地点文本供核对。迁移修复孤立引用|
|[084](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/data/entity/Entities.kt#L75)|P1|oldSnapshotJson/newSnapshotJson 实际写普通拼接字符串|源码支持|字段名标为 JSON，实际写入展示文本，不能可靠反序列化。<br>**建议** 使用带 schemaVersion 的结构化快照或字段级变更记录。旧文本迁移时标记 legacy|
|[085](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/data/entity/Entities.kt#L43)|P1|sourceQuote、evidenceQuote 为本地可读字符串|需限定|字段可读不等于外部可读。结合备份、保留期与访问路径评估。<br>**建议** 数据最小化、合理期限、备份排除。确有需要时采用经过评估的数据库加密与 Keystore 管理|
|[086](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/data/entity/Entities.kt#L44)|P0|sourceTimestampMillis 非空且默认当前时间|源码支持|默认当前时间会丢失时间未知语义，同 075。<br>**建议** 改可空并增 timestampConfidence、importedAt。迁移旧数据时不得假定所有时间均可信|
|[087](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/data/entity/Entities.kt#L115)|P1|枚举转换异常静默映射默认值|需限定|回退可避免读取崩溃，但会掩盖未知枚举。<br>**建议** 新增 UNKNOWN 或显式迁移策略。记录脱敏转换错误，保留原始枚举值供恢复|

[返回模块索引](#modules)

<a id="m12"></a>

## 12. GeoMindDaos.kt · 数据库访问

|源码|原级别|关注点|复核|依据与建议|
|---|---|---|---|---|
|[088](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/data/dao/GeoMindDaos.kt#L29)|P0|任务更新没有 WHERE version=expectedVersion|源码支持|普通整行更新缺少版本比较，应检查条件更新影响行数。<br>**建议** 新增条件 UPDATE 并检查影响行数。在事务内重读及生成冲突结果|
|[089](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/data/dao/GeoMindDaos.kt#L29)|P0|缺少任务与历史联合事务（同068）|源码支持|同 068，需要同一 Room 事务。<br>**建议** Repository 统一事务，用测试注入历史写入失败，断言主表回滚且提醒不误撤|
|[090](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/data/dao/GeoMindDaos.kt#L17)|P1|首页 observeAllTasks 无分页|改进项|全量读取成立，是否分页取决于数据规模与排序需求。<br>**建议** 活跃任务与已完成历史分开查询。历史使用 Paging 或分批加载，建立性能基线|
|[091](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/data/dao/GeoMindDaos.kt#L17)|P1|多处过滤排序查询缺少针对性索引|改进项|先查执行计划和真实耗时，再决定索引。<br>**建议** 使用 EXPLAIN QUERY PLAN 与真实数据测量，针对完成状态、更新时间、历史版本等增加必要索引|
|[092](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/data/dao/GeoMindDaos.kt#L77)|P1|日志 LIMIT 50 只限制读取，不限制实际存储|源码支持|读取条数限制不能限制表增长。<br>**建议** 实现日志 TTL/容量清理及用户手动清除。区分核心审计历史与可清理诊断日志|
|[093](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/data/dao/GeoMindDaos.kt#L26)|P1|多个 insert 使用 REPLACE|需限定|REPLACE 用在插入路径，不能据此认定普通更新也执行替换。<br>**建议** 普通新建用 ABORT。明确更新用 UPDATE 或合适的 Upsert。测试主键冲突及外键行为|

[返回模块索引](#modules)

<a id="m13"></a>

## 13. GeoMindDatabase.kt · 数据库基础设施

|源码|原级别|关注点|复核|依据与建议|
|---|---|---|---|---|
|[094](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/data/GeoMindDatabase.kt#L25)|P1|版本为1，尚无迁移定义|改进项|初版尚无跨版本升级，首次变更前准备迁移。<br>**建议** 保存 v1 schema。编写显式 1→2 迁移及之后路径。禁止以 destructive migration 替代数据保全|
|[095](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/data/GeoMindDatabase.kt#L26)|P1|exportSchema=false|改进项|关闭了结构导出，建议保存历史结构供升级测试使用。<br>**建议** 开启 schema 导出，提交 schema JSON，CI 校验版本变化与 Migration 一致|
|[096](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/data/GeoMindDatabase.kt#L39)|P1|已读取测试未覆盖数据库升级|改进项|现有测试未见数据库升级场景。<br>**建议** 使用 MigrationTestHelper，从各已发布版本构造真实样本并验证升级后业务数据|
|[097](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/data/GeoMindDatabase.kt#L39)|P1|数据库损坏、磁盘不足缺少专门恢复方案|改进项|需要故障注入与恢复策略，避免自动清库。<br>**建议** 捕获并分类可恢复数据库异常。保留原数据，提供只读/重试/安全导出流程，不自动删库|
|[098](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/data/GeoMindDatabase.kt#L39)|P1|无完整数据保留期限与清理协议|改进项|为提议、日志和证据分别定义保留周期。<br>**建议** 定义任务、历史、收件箱和日志各自 TTL。用户可选择导出/清理，清理需跨模块一致|

[返回模块索引](#modules)

<a id="m14"></a>

## 14. AmapWalkingRouteService.kt · 定位与高德步行路网

|源码|原级别|关注点|复核|依据与建议|
|---|---|---|---|---|
|[099](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/service/AmapWalkingRouteService.kt#L94)|P0|定位入口无业务级单任务保护|需限定|按钮已在定位时禁用，业务函数自身没有互斥。<br>**建议** single-flight 定位 Job/Mutex。重复请求复用或取消旧任务，状态由当前请求 ID 管理|
|[100](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/service/AmapWalkingRouteService.kt#L326)|P1|取消协程未必取消底层 RouteSearchV2 请求|待验证|忽略过期回调与取消 SDK 请求不同，需跟踪实际请求数。<br>**建议** 使用 SDK 支持的取消/解绑接口。若不支持，用请求 generation 忽略迟到回调并限制并发|
|[101](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/service/AmapWalkingRouteService.kt#L77)|P1|内存路段缓存缺少明确容量及 TTL|源码支持|路段缓存未见容量及过期控制。<br>**建议** LRU + TTL。缓存键包括坐标系、规划参数，位置量化需验证精度，清理 ViewModel 路段矩阵|
|[102](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/service/AmapWalkingRouteService.kt#L134)|P0|定位超时、回调、销毁可能发生竞争|待验证|已有释放逻辑，验证超时、取消、回调同时到达时只完成一次。<br>**建议** 主线程串行生命周期、原子一次性完成标志。记录定位阶段，测试超时、取消、重复回调|
|[103](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/service/AmapWalkingRouteService.kt#L245)|P0|高德与原生 GPS 坐标系一致性|需限定|已转换 WGS84，并过滤超过 120 秒的系统缓存。缺少硬性精度门槛，偏移原因需实测。<br>**建议** 记录坐标来源和转换次数，使用同一已知点对照高德与系统定位，验证精度与时效。|
|[104](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/service/AmapWalkingRouteService.kt#L265)|P1|校园范围与真实定位缺少明确校验|改进项|校外用户也可规划路线，优先提示异常距离。<br>**建议** 先验证地理范围、坐标合法性及距离。超范围显示原因，允许选择校区或模拟起点|
|[105](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/service/AmapWalkingRouteService.kt#L295)|P1|路线超时返回部分路段|需限定|超时可保留已完成批次，需区分路网段与估算段。<br>**建议** 每段携带真实/估算/失败来源，整体显式标记混合。测试部分失败和超时|
|[106](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/service/AmapWalkingRouteService.kt#L329)|P1|SDK 回调和轨迹转换在主线程执行|需限定|部分轨迹处理在主线程，排序已切后台。用帧跟踪判断耗时。<br>**建议** SDK 必须在主线程的创建/销毁保持不变。安全复制回调数据后在 Default 线程做纯计算，以 trace 验证|

[返回模块索引](#modules)

<a id="m15"></a>

## 15. AmapRouteMapCard.kt · 地图渲染与选点

|源码|原级别|关注点|复核|依据与建议|
|---|---|---|---|---|
|[107](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/ui/AmapRouteMapCard.kt#L381)|P1|renderRouteOnMap 调用 aMap.clear()|源码支持|进入绘制函数就清除覆盖物，再逐项添加。并非所有重组都会触发。<br>**建议** 保留 Marker/Polyline 句柄，按稳定 ID 比较新增、修改、删除。无变化跳过绘制|
|[108](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/ui/AmapRouteMapCard.kt#L439)|P1|渲染函数重新 moveCamera|源码支持|绘制时主动取景，可能打断用户缩放。首次或主动回中时再取景。<br>**建议** 首次显示或用户主动“查看全程”才自动 fit bounds。其他更新保留镜头状态|
|[109](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/ui/GeoMindApp.kt#L910)|P0|TextureMapView 在 LazyColumn 中管理|源码支持|地图位于列表项，离开组合可销毁实例。是否每次滚动都重建需计数。<br>**建议** 保持顶部卡片外观，移出滚动列表。记录实例创建、附着、暂停与释放次数。|
|[110](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/ui/AmapRouteMapCard.kt#L230)|P0|doOnLayout 延迟回调可能针对旧实例|待验证|已有附着检查，仍应记录旧布局回调是否覆盖新路线。<br>**建议** 回调校验地图实例代次、活动状态与附着状态。销毁时移除回调/监听，不调用旧句柄|
|[111](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/ui/AmapRouteMapCard.kt#L177)|P0|路线地图与选点弹窗之间存在生命周期切换|需限定|选点时隐藏路线地图，存在释放重建路径，未证明两个地图同时驻留。<br>**建议** 地图会话管理器协调两种地图。打开选点前暂停/释放旧实例并验证顺序，关闭后恢复|
|[112](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/ui/AmapRouteMapCard.kt#L74)|P0|真实定位地图闪退可能发生在 Native 层|待验证|缺少崩溃堆栈和原生崩溃记录，不能归因于 GPU 或 SDK。<br>**建议** 收集 crash buffer、tombstone、设备 GPU/ABI 和 SDK 版本。最小复现后升级或回退兼容 SDK，必要时预先切轻量地图|
|[113](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/ui/AmapRouteMapCard.kt#L229)|P1|AndroidView update 直接触发路线渲染，无专门渲染代次判断|源码支持|已有布局和附着检查，未按路线版本跳过重复绘制。<br>**建议** 路线几何与 UI 加载状态分离。以几何版本/摘要触发渲染，忽略旧结果|
|[114](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/ui/AmapRouteMapCard.kt#L421)|P1|长轨迹点数及绘制资源缺少明确预算|改进项|记录点数、绘制耗时与内存后再决定简化阈值。<br>**建议** 根据缩放等级简化折线并保留关键转折。限制单帧更新，测轨迹点数、帧时间和 Native heap|

[返回模块索引](#modules)

<a id="m16"></a>

## 16. RouteDetourEngine.kt · 顺路规划算法

|源码|原级别|关注点|复核|依据与建议|
|---|---|---|---|---|
|[115](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/RouteDetourEngine.kt#L156)|P1|小规模路线使用全排列|需限定|小规模全排列成立，耗时需基准。超过四个不同站点时排序矩阵策略也会变化。<br>**建议** 保留小规模精确解作为基准。合并同地点任务、缓存成本，必要时用剪枝或动态规划|
|[116](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/RouteDetourEngine.kt#L194)|P1|7个事项最多5040种排列（与115同根因）|需限定|同 115。七项最多 5040 种排列，数量本身无法证明卡顿。<br>**建议** 输入 distinct、短防抖、可取消计算。基准测试不同 n 的 P95 耗时后决定算法阈值|
|[117](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/RouteDetourEngine.kt#L108)|P1|同地点多个事项需明确合并策略|改进项|任务与地点配对，需要明确同站任务是否共用停留时间。<br>**建议** 以地点身份分组，但保留各事项时间窗口和服务时长。对冲突时间窗分开规划|
|[118](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/RouteDetourEngine.kt#L77)|P2|使用固定步速|改进项|固定步速是估算假设，可按用户数据校准。<br>**建议** 提供可配置步速或本地估计。展示估算区间，不声称精确到达时间|
|[119](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/RouteDetourEngine.kt#L259)|P1|地点仅以 closeHour 表示营业约束|改进项|关门小时无法表达午休、周末和多段营业。<br>**建议** 使用每周时间窗和例外日期。未知营业时间需标注不确定|
|[120](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/RouteDetourEngine.kt#L78)|P2|未完整建模楼层、电梯、排队、办理耗时|改进项|优先确定产品是否需要预计办结时间。<br>**建议** 支持可选服务时间和楼内步行时间。未知时用用户可调整估算|
|[121](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/engine/RouteDetourEngine.kt#L217)|P2|较大规模使用贪心等启发式算法|改进项|贪心策略可控，建议比较耗时和路线质量。<br>**建议** 对结果标明推荐而非全局最优。加局部搜索/2-opt，比较精确小样本与启发式成本|

[返回模块索引](#modules)

<a id="m17"></a>

## 17. TaskReminderScheduler.kt · 系统提醒调度

|源码|原级别|关注点|复核|依据与建议|
|---|---|---|---|---|
|[122](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/service/TaskReminderScheduler.kt#L416)|P0|精确闹钟权限撤销后的恢复流程|需限定|有权限恢复广播及部分协调器测试，撤权和重新授权需设备验证。<br>**建议** 测试撤销、重新授权、进程重启和开机。每次可恢复入口核对待调度表。权限不足明确显示非精确提醒或未调度状态|
|[123](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/ui/GeoMindApp.kt#L1305)|P1|Android 14+ 全屏通知权限引导不完善|需限定|已有检测和系统设置入口。重点检查拒绝权限后的通知和提示。<br>**建议** 保留已有授权入口，补测拒绝后的普通通知、锁屏反馈与返回设置后的状态同步。|
|[124](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/service/TaskReminderScheduler.kt#L278)|P1|通知 ID 通过任务 ID 位掩码计算|源码支持|任务 ID 为 1 与 32769 时通知编号相同，需验证同时投递。<br>**建议** 为每个提醒建立唯一 notification tag/id 和 action PendingIntent 身份，测试冲突与多提醒同时触发|
|[125](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/service/TaskReminderScheduler.kt#L328)|P0|提醒通知 VISIBILITY_PUBLIC|源码支持|通知声明公开，锁屏实际可见范围取决于系统设置。<br>**建议** 默认 VISIBILITY_PRIVATE，提供不含敏感信息的 publicVersion。用户可主动选择锁屏显示详情|
|[126](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/service/TaskReminderScheduler.kt#L267)|P1|投递校验与真正 notify 之间有状态变化窗口|待验证|投递前有守卫，需通过并发测试复现校验后被修改的窗口。<br>**建议** 调度和投递采用统一版本状态。发送前再次核验，事项变更后取消已显示旧通知。测试边界竞态|
|[127](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/service/TaskReminderScheduler.kt#L278)|P0|多个闹钟同时触发缺少统一响铃协调|待验证|应同时触发两项并核对声音、页面、按钮操作目标。<br>**建议** 建立活动提醒队列与独立 ID。响铃控制器明确当前任务和优先规则。测试同秒触发|
|[128](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/service/TaskReminderScheduler.kt#L346)|P1|接收器尝试直接 startActivity|需限定|存在直接启动尝试，能否弹出取决于系统状态。<br>**建议** 使用合规通知/PendingIntent 入口。仅在允许的前台或全屏条件下启动。不要以强行拉起页面作为成功判定|
|[129](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/service/TaskReminderScheduler.kt#L421)|P1|恢复时跳过已过期提醒|需限定|恢复跳过过期项是当前策略，是否补发需要产品决定。<br>**建议** 增加已错过状态和可配置补提醒策略，聚合提示而非一次性补响全部过期闹钟|

[返回模块索引](#modules)

<a id="m18"></a>

## 18. AlarmAlertActivity.kt · 全屏响铃界面

|源码|原级别|关注点|复核|依据与建议|
|---|---|---|---|---|
|[130](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/AlarmAlertActivity.kt#L91)|P0|响铃界面以 Intent 快照展示标题与详情|需限定|页面从 Intent 取展示值，操作时另有数据库读取。<br>**建议** Intent 仅传 ID、提醒版本及事件 ID。打开响铃界面时查询 Room，验证当前提醒仍有效|
|[131](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/AlarmAlertActivity.kt#L87)|P0|Manifest 为 singleTop，未实现对应 onNewIntent 更新|源码支持|清单为 singleTop，活动未处理新 Intent，复用时可能保留旧内容。<br>**建议** 正确处理 onNewIntent，按新事件更新状态及铃声。或使用独立会话队列统一调度|
|[132](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/AlarmAlertActivity.kt#L91)|P0|连续两个闹钟可能混淆内容与操作目标（同127/131）|待验证|同 127、131，需分别测试页面已在前台和锁屏状态。<br>**建议** 每个操作绑定 taskId+version+eventId。切换提醒时清除旧状态，做同秒多闹钟真机测试|
|[133](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/AlarmAlertActivity.kt#L221)|P0|稍后提醒/完成与其他入口未共用事务协调器|源码支持|读取后独立写回，需与手动修改共用版本检查。<br>**建议** 把通知栏、全屏页、清单的操作统一交给 TaskUseCase。事务提交并幂等执行调度 outbox|
|[134](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/AlarmAlertActivity.kt#L169)|P1|系统通知循环声音与页面 MediaPlayer 可能同时播放|待验证|页面会取消通知，是否短时重叠需实测。<br>**建议** 统一响铃所有权。进入全屏页时有序停止通知声，再启动播放器。测试声音焦点和静音状态|
|[135](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/AlarmAlertActivity.kt#L122)|P1|页面切后台或异常时的铃声资源生命周期|待验证|销毁会释放，退到后台时是否继续响铃应按产品行为验证。<br>**建议** 定义响铃生命周期与退出规则。验证播放器、振动器在关闭、切换、旋转、异常时正确释放|
|[136](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/AlarmAlertActivity.kt#L257)|P1|闹钟业务操作失败后的反馈与恢复不足|需限定|已有异常提示，目标消失等提前返回路径仍需明确反馈。<br>**建议** 明确区分操作提交、成功、失败。失败保留任务并显示重试，记录脱敏错误，不能只关闭页面|

[返回模块索引](#modules)

<a id="m19"></a>

## 19. GeoMindApp.kt · Compose 主界面

|源码|原级别|关注点|复核|依据与建议|
|---|---|---|---|---|
|[137](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/ui/GeoMindApp.kt#L138)|P1|GeoMindApp 根组件连续 collectAsState 订阅19个状态流（138–156行）|需限定|19 个订阅属实，实际重组范围需跟踪。<br>**建议** 将状态订阅下沉到 TaskListScreen、GeoRouteScreen、PrivacyCenterScreen 等实际使用位置。使用 `collectAsStateWithLifecycle` 并补齐依赖。按页面提供稳定 UiState，对列表使用稳定 key，必要时用 remember/derivedStateOf。用 Layout Inspector 与 Macrobenchmark 对比重组次数、P95 帧耗时和卡顿率|
|[138](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/ui/GeoMindApp.kt#L145)|P1|根组件订阅多个非当前 Tab 所需的状态|改进项|按页面缩小订阅范围，先测切换和非当前页更新成本。<br>**建议** 按页面生命周期收集。区分 UI 状态和必须长期运行的后台服务，不能因页面不可见停止消息捕获或闹钟|
|[139](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/ui/GeoMindApp.kt#L477)|P1|有待确认事项就自动弹出 Diff 对话框|需限定|有提议即展示，需验证是否打断编辑。<br>**建议** 默认使用待确认中心与非阻塞提示。需要紧急确认时按优先级展示，不叠加冲突弹窗|
|[140](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/ui/GeoMindApp.kt#L424)|P1|多种弹窗由独立状态控制|待验证|多个独立开关存在，是否叠窗需组合操作测试。<br>**建议** 建立单一 DialogState/导航队列。明确互斥、优先级、取消和恢复规则|
|[141](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/ui/GeoMindApp.kt#L1877)|P0|确认按钮未与完整业务提交状态绑定|源码支持|同 076，缺少贯穿提交过程的禁用与防重。<br>**建议** 提交时禁用按钮并显示进度。业务层使用提议 ID 幂等约束，失败后允许安全重试（与076联合修复）|
|[142](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/ui/GeoMindApp.kt#L774)|P1|最近历史使用 revisions.take(5)|需限定|只截取展示列表，无法推导 V5 后越界或历史丢失。<br>**建议** 保留首页最近5条摘要，新增按事项查询的完整历史页并分页。测试0/4/5/6/50条记录与稳定 key|
|[143](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/ui/GeoMindApp.kt#L1644)|P1|编辑弹窗按 task.id 初始化本地状态，缺少版本冲突提示|源码支持|编辑状态按 ID 记忆，需在保存时检测版本变化。<br>**建议** 编辑时记录 baseVersion。检测新版本后提示重新载入或字段合并。事务层最终防覆盖|
|[144](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/ui/GeoMindApp.kt#L158)|P1|多处界面状态使用 remember 而非可恢复状态|源码支持|部分对话框状态不随重建恢复，先保护未提交输入。<br>**建议** 轻量输入使用 rememberSaveable/SavedStateHandle。核心待确认和提交状态进数据库。不要把整张图片放进 Bundle|
|[145](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/ui/GeoMindApp.kt#L816)|P2|部分完成图标 contentDescription=null|需限定|图标无描述，需结合父控件语义检查读屏。<br>**建议** 给交互控件添加语义标签、选中状态和清晰的操作描述，测试读屏流程|
|[146](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/ui/GeoMindApp.kt#L813)|P2|部分 IconButton 使用28dp尺寸|待验证|28dp 视觉尺寸不能直接证明触控区域仅 28dp。<br>**建议** 保证有效触控目标至少48dp，图标视觉尺寸可更小。用实际布局和无障碍工具验证|
|[147](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/ui/GeoMindApp.kt#L1870)|P2|原文、备注缺少合适折叠策略|改进项|长文本需要实测滚动及关键按钮可达性。<br>**建议** 默认摘要+展开原文。长内容放独立详情页。保持完整内容可访问，不直接截断业务数据|
|[148](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/ui/GeoMindApp.kt#L424)|P2|加载、失败与空状态未统一规范|改进项|统一内容为空、请求失败和可重试状态。<br>**建议** 统一 Loading/Empty/Success/Error/Offline 状态。显示可操作的重试和诊断入口|

[返回模块索引](#modules)

<a id="m20"></a>

## 20. DateTimeWheelPickerDialog.kt · 日期时间选择器

|源码|原级别|关注点|复核|依据与建议|
|---|---|---|---|---|
|[149](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/ui/DateTimeWheelPickerDialog.kt#L397)|P1|选择器确认时未统一阻止过去时间|需限定|选择器未统一拦截，需区分历史时间录入与未来提醒。<br>**建议** 提醒场景禁用过去时间，提交前再校验。截止日期历史场景可允许过去但明确语义|
|[150](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/ui/DateTimeWheelPickerDialog.kt#L81)|P1|系统时区变化后的提醒语义|待验证|先定义跨时区保持绝对时刻还是当地钟点。<br>**建议** 明确绝对时刻与本地日历事件的业务规则，保存时区信息。测试时区变更与重新调度|
|[151](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/ui/DateTimeWheelPickerDialog.kt#L81)|P1|跨月、跨年、闰年、午夜边界|待验证|用闰日、月末、跨年和午夜参数化验证。<br>**建议** 使用 LocalDate/LocalTime 等严格日期类型。固定 Clock 测试2月29日、月底、跨年与午夜|
|[152](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/ui/DateTimeWheelPickerDialog.kt#L94)|P2|NumberPicker 与 Compose 双向状态同步|待验证|验证快速滚动后立即确认与日期联动。<br>**建议** 只有值真正变化才更新，稳定监听器。测试快速滚动、外部状态更新与确认|
|[153](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/ui/DateTimeWheelPickerDialog.kt#L89)|P2|日期选择状态未完整支持重建|源码支持|部分选择状态用 remember，重建可能丢失。<br>**建议** 使用 saveable 的日期、小时和分钟状态。写 Activity recreation 测试|

[返回模块索引](#modules)

<a id="m21"></a>

## 21. Theme.kt · 视觉主题

|源码|原级别|关注点|复核|依据与建议|
|---|---|---|---|---|
|[154](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/ui/theme/Theme.kt#L18)|P2|仅提供浅色主题|改进项|浅色主题属实，暗色支持属于体验需求。<br>**建议** 增加 darkColorScheme，允许跟随系统或用户手动选择。逐页检查可读性|
|[155](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/ui/GeoMindApp.kt#L621)|P2|页面直接硬编码颜色|改进项|页面中也有直接颜色值，建议提取主题色。<br>**建议** 集中定义主题颜色，在页面引用语义化颜色。|
|[156](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/ui/theme/Theme.kt#L18)|P2|高对比度与系统大字体适配|待验证|需在大字号和高对比度下检查截断。<br>**建议** 测试大字号、对比度、触控语义及横屏。优先解决核心任务与确认流程|

[返回模块索引](#modules)

<a id="m22"></a>

## 22. MainActivity.kt · 分享入口与应用生命周期

|源码|原级别|关注点|复核|依据与建议|
|---|---|---|---|---|
|[157](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/MainActivity.kt#L23)|P1|onCreate 每次调用 handleIncomingShare(intent)|源码支持|每次创建都会处理原 Intent，重建时存在重复导入路径。<br>**建议** 引入分享事件 ID 与已处理状态。结合 savedInstanceState，防重复处理但允许用户主动重新导入|
|[158](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/MainActivity.kt#L50)|P1|分享请求没有持久化身份和幂等控制|源码支持|缺少可跨重建识别同一导入的标识。<br>**建议** 建立 ImportJob 与内容摘要。持久化处理状态。需要延后读取 URI 时依法保留访问权限或安全复制到私有临时目录|
|[159](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/MainActivity.kt#L35)|P1|连续多个分享 Intent 可能并发启动解析|待验证|连续分享可能重叠，需观察请求和结果归属。<br>**建议** 统一导入调度器。提交有界队列，按任务 ID 管理进度、取消与结果|
|[160](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/MainActivity.kt#L45)|P1|分享入口仅捕获部分异常类型|需限定|当前入口仅捕获特定异常，其他异常是否外抛要结合下游处理。<br>**建议** 校验 MIME、数量及 URI 可读性。分类处理 SecurityException、IO 等可恢复错误。不要吞掉程序错误|

[返回模块索引](#modules)

<a id="m23"></a>

## 23. GeoMindApplication.kt · 全局初始化

|源码|原级别|关注点|复核|依据与建议|
|---|---|---|---|---|
|[161](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/GeoMindApplication.kt#L13)|P1|Application.onCreate 初始化多个高德相关接口|需限定|进程启动调用隐私等配置接口，不能据此断定已创建地图或启动渲染。<br>**建议** 将非必要地图/定位初始化延迟到首次合法使用。保持 SDK 要求的线程及初始化顺序，测真实冷启动|
|[162](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/GeoMindApplication.kt#L18)|P1|多个 runCatching 未提供明确初始化失败状态|源码支持|多个初始化结果未转为可观察状态。<br>**建议** 记录每个模块初始化结果与脱敏错误码。地图不可用时展示降级原因及诊断入口|
|[163](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/GeoMindApplication.kt#L20)|P0|高德隐私展示/同意接口直接传 true|源码支持|启动时直接传 true，需核对真实告知同意流程，不能仅据此下法律结论。<br>**建议** 先展示合适的隐私说明并记录用户明确选择。根据实际授权传参。撤销后停止相关采集并清理可撤销状态|
|[164](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/java/com/geomind/app/GeoMindApplication.kt#L13)|P1|缺少统一崩溃诊断与恢复|改进项|优先记录脱敏阶段和异常类型，避免采集消息原文。<br>**建议** 使用脱敏本地环形日志和 crash/ANR 诊断。保留原崩溃堆栈，不吞异常或强制无限重启。用户可主动导出|

[返回模块索引](#modules)

<a id="m24"></a>

## 24. AndroidManifest.xml · 权限、备份、系统兼容

|源码|原级别|关注点|复核|依据与建议|
|---|---|---|---|---|
|[165](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/AndroidManifest.xml#L34)|P0|allowBackup=true|需限定|允许备份与实际已备份是两件事，需检查合并清单及恢复结果。<br>**建议** 根据产品备份需求选择关闭或严格排除。检查不同 Android 版本的云备份与设备迁移规则|
|[166](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/AndroidManifest.xml#L18)|P1|全屏闹钟权限与新系统限制的适配|需限定|同 123，已有引导，系统最终展示仍需实测。<br>**建议** 与 123 联合测试不同系统下拒绝权限后的提示和普通提醒。|
|[167](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/AndroidManifest.xml#L10)|P1|真实后台地理围栏未得到完整代码/实机验证|改进项|后台围栏属于待建设能力，应与当前前台定位分开。<br>**建议** 先核验真实地理围栏注册、权限和后台回调。若尚未实现，不宣称已支持。后续按最小权限设计|
|[168](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/src/main/AndroidManifest.xml#L34)|P0|Manifest 未声明专门的敏感数据备份排除规则|源码支持|源清单未见专门备份排除配置，同 165 一并处理。<br>**建议** 针对数据库、偏好和缓存定义 dataExtractionRules/旧版 fullBackupContent。测试实际备份范围，不把 allowBackup 单独视为充分保证|

[返回模块索引](#modules)

<a id="m25"></a>

## 25. build.gradle.kts · 发布安全及性能

|源码|原级别|关注点|复核|依据与建议|
|---|---|---|---|---|
|[169](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/build.gradle.kts#L44)|P0|配置的 DeepSeek Key 编译入 BuildConfig|源码支持|配置非空时会进入客户端常量。无法判断历史构建是否带真实密钥。<br>**建议** 不再向客户端注入团队密钥。服务端代理持有密钥并做鉴权限流。若已分发则轮换旧 Key，检查使用记录|
|[170](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/build.gradle.kts#L61)|P1|release isMinifyEnabled=false|改进项|发布构建未开启压缩，开启后应验证高德、OCR 与反射路径。<br>**建议** 建立可签名 Release，逐步开启 R8/资源压缩。先完善 SDK keep 规则，再做功能回归及性能对比|
|[171](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/proguard-rules.pro#L1)|P1|ProGuard 规则基本为空|改进项|规则文件基本为空，当前关闭压缩时没有直接运行后果。<br>**建议** 核对高德、ML Kit、Room 等 SDK consumer rules。按必要规则补齐，使用 mapping 文件还原堆栈|
|[172](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/build.gradle.kts#L132)|P2|集成 bundled OCR 与高德大依赖|改进项|依赖存在，实际包体贡献需分析 APK。<br>**建议** 用 APK Analyzer 找体积来源。保留离线 OCR 的核心要求，清理未用资源，考虑 ABI 分包而非盲目去除模型|
|[173](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/build.gradle.kts#L80)|P2|未见 Baseline Profiles 配置|改进项|未见专用基线配置，先建立冷启动基准。<br>**建议** 在稳定 Release 上编写启动/清单/地图常用路径 Baseline Profile，Macrobenchmark 实测收益|
|[174](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/build.gradle.kts#L50)|P2|仅 ARM 两种 ABI|需限定|两种 ARM 架构明确，影响其他架构支持，不能解释 ARM 设备闪退。<br>**建议** 明确支持设备范围。测试使用 ARM 真机或兼容模拟器。非地图逻辑可单独构建无 Native 地图测试变体|
|[175](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/app/build.gradle.kts#L102)|P1|依赖更新及漏洞检查机制未充分展示|待验证|仓库代码不能完整反映平台侧依赖检查设置。<br>**建议** 定期扫描依赖、检查官方兼容版本与漏洞公告。逐项升级并回归，不能仅因版本较旧就认定存在漏洞|

[返回模块索引](#modules)

<a id="m26"></a>

## 26. build-apk.yml · 持续集成与交付

|源码|原级别|关注点|复核|依据与建议|
|---|---|---|---|---|
|[176](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/.github/workflows/build-apk.yml#L4)|P1|当前主要在 main push 或手动触发构建|源码支持|此工作流触发器为主干推送与手动运行。<br>**建议** 添加 pull_request CI，先执行 lint、单测、编译。main 保留发布验证|
|[177](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/.github/workflows/build-apk.yml#L4)|P1|PR 合并前质量门禁不足，分支保护设置未核验|需限定|该文件没有 PR 触发器，无法据此判定远端分支保护。<br>**建议** 对 main 启用可用的分支保护/规则集，要求 PR、审查及关键 CI 通过。仓库权限允许后配置|
|[178](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/.github/workflows/build-apk.yml#L56)|P1|现有 workflow 主要运行 JVM 单测与 Debug 构建|源码支持|该工作流执行 Debug 单测与打包，未覆盖设备测试。<br>**建议** 加模拟器 instrumentation 测试。地图 Native 与厂商后台场景另设 ARM 真机验收，不以 JVM 单测替代|
|[179](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/.github/workflows/build-apk.yml#L46)|P0|workflow 注入配置的 Key 并上传 Debug APK|需限定|同 169，能确认配置路径，无法确认密钥值、历史产物内容或访问记录。<br>**建议** 与169统一修复。普通 CI 用 mock/空 Key，真实联调单独受控。历史产物检查并轮换可能暴露的密钥|
|[180](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/.github/workflows/build-apk.yml#L56)|P1|未见性能回归门禁|改进项|未见自动性能门禁，先稳定测量再设阈值。<br>**建议** 固定设备与构建类型，记录启动、帧时间、内存、解析耗时。设合理阈值和多次测量，定期对比趋势|
|[181](https://github.com/huahai29/GeoMind/blob/48cef3caa4c9849ebd09c45031b39defd9a55d83/.github/workflows/build-apk.yml#L56)|P1|workflow 只构建 Debug，未含 Release 安装验证|源码支持|该工作流没有 Release 安装与启动验证。<br>**建议** 建立独立 Release 构建、签名核验、安装/升级、基本冒烟与回滚流程。确保高德 Key 绑定实际发布签名|

[返回模块索引](#modules)
