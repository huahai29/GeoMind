# 架构重构验收

基线为 develop 的 c740eb3。JDK 17、Gradle 8.9、Android SDK 35。Debug 构建成功，JVM 发现 123 项，跳过 1 项。中转服务模拟测试 3/3 通过。未调用线上模型。

## 代码位置与状态所有权

| 原入口 | 拆分结果 | 修改时先看 |
| --- | --- | --- |
| GeoMindApp.kt，2322 行 | 根组件 186 行，导航、系统授权、页面和弹窗分开 | ui/GeoMindNavHost.kt、SystemLaunchers.kt、TaskDialogs.kt、PlaceDialogs.kt |
| GeoMindViewModel.kt，1493 行 | 7 个 Activity 范围的 ViewModel，最长 348 行 | viewmodel/ 和 ActivitySession.kt |
| LocalTaskParser.kt，727 行 | 分发、分段和候选复核 191 行，领域规则分文件 | engine/DeliveryParser.kt、BillParser.kt、CampusEventParser.kt |
| ViewModel 直接依赖 Room | 任务及地点事务、历史记录、通知及分享草稿分开管理 | data/TaskRepository.kt、DraftRepository.kt |
| 直接构造依赖 | Hilt 提供系统和算法依赖，Gradle 版本目录集中管理 | di/GeoMindModule.kt、gradle/libs.versions.toml |

```mermaid
flowchart TD
  MainActivity --> GeoMindApp --> GeoMindNavHost
  GeoMindNavHost --> TaskViewModel
  GeoMindNavHost --> RouteViewModel
  GeoMindNavHost --> PrivacyViewModel
  GeoMindApp --> AppViewModel
  GeoMindApp --> PlaceViewModel
  GeoMindApp --> ProposalViewModel
  MainActivity --> ImportViewModel
  ImportViewModel --> DraftRepository
  ImportViewModel --> ParseImportUseCase --> HybridTaskParseRouter
  ProposalViewModel --> ConfirmProposalUseCase
  ConfirmProposalUseCase --> TaskRepository
  TaskViewModel --> TaskRepository
  PlaceViewModel --> TaskRepository
  TaskRepository --> Room
  DraftRepository --> Room
  RouteViewModel --> RouteDetourEngine
```

图中只画主要调用。应用层负责清单与地点订阅及提示，任务页处理编辑和完成，地点编辑与路线刷新各有独立状态。导入负责接收分享、观察持久化草稿和通知，确认负责候选选择及消费。隐私页修改白名单和中转授权。

- **生命周期**　Hilt 为同一 Activity 的所有功能保留一个 ActivitySession。配置变更沿用同一队列、互斥锁、路线选择和 OCR 协调器，Activity 最终销毁时取消会话协程。进程死亡后通过已持久化的来源记录恢复，临时状态不保证保存。
- **导航**　三个目的地共用一个 NavHost，重复点当前页不压栈。跨页保留地图宿主和弹窗状态。系统返回可从路线或隐私页回到清单。
- **并发**　导入可以申请任务写锁。清空数据先停 OCR，再按导入锁、写锁的顺序执行。不得逆序嵌套。写入后通过合并刷新请求通知路线页，迟到的网络结果仍要核对当前输入及授权。
- **原子性**　ConfirmProposalUseCase 直接持有 Room 事务，复核授权、版本、回执和候选，写入任务及历史，消费通知或分享记录。提交后再更新内存队列、同步提醒。业务层仍依赖 Room 和 Android 服务，当前保持单 Gradle 模块。
- **解析**　快递、账单、明确请求和校园事件沿用原优先级。只迁移规则代码，不修改云协议、隐私策略、数据库结构和路线评分。

## 回归与回退

提交前执行 `gradle testDebugUnitTest assembleDebug assembleDebugAndroidTest` 和 `node --test cloud/notification-relay/worker.test.mjs`。设备侧执行 `gradle connectedDebugAndroidTest -Pgeomind.emulatorTests=true`。检查测试 XML 内的通过、失败与跳过，构建测试 APK 只验证编译和打包。

| 验证 | 覆盖范围 |
| --- | --- |
| OperationLocksTest | 清空数据等待导入、取消等待后释放互斥锁 |
| NavigationSmokeTest | 清单到路线、Activity 重建、保留会话、隐私页及新建弹窗 |
| TaskRevisionTransactionTest | 重复确认、过期写入、事务失败回滚、迁移、通知和分享恢复 |

合入前保持草稿。失败时从最近通过的提交另建验证分支，按依赖逆序撤回有问题的改动。数据库版本未变，安装测试包前核对签名并保留必要数据。不要为绕过签名冲突直接卸载有数据的旧包。

## 本地复核

代码版本 3afa261 的 Debug 应用与 Android 测试 APK 均成功生成。125 项仓库 JVM 测试中 124 项通过，Phase2ALiveEvaluationTest 按配置跳过。对照基线的每个测试名和结果未发现新增失败或跳过。Worker 模拟测试 3 项通过。

额外在隔离构建副本中将 c740eb3 的 LocalTaskParser 更名后与新实现并排运行。使用 phase2a_samples.json 的 12 条输入，分别传入样本地点列表和空列表，忽略随机 operationId 后逐项比较完整提议对象。24 组一致。这验证重构前后的行为，不能代表真实消息准确率或联网模型效果。

Windows 上含中文路径的工作区出现 JVM 测试类加载失败，本次在纯英文路径同步源码并编译。设备执行结果以 [PR #48 的检查记录](https://github.com/huahai29/GeoMind/pull/48/checks) 为准。

## 后台闹钟与通知监听的状态边界

- `TaskReminderScheduler.capabilities` 为投递和隐私页提供同一份闹钟状态。广播先校验任务，在 Room 事务外等待 `AlarmPlaybackAttempt`，投递前再次校验版本。播放器确认启动才静音通知。前台服务启动失败、准备失败或 2.5 秒内未确认时，交给系统通知渠道。用户已关闭的提醒不再降级投递。
- `NotificationCaptureStore` 统一维护系统授权和监听连接。会话规则可离线编辑。候选标题刷新需要授权、连接、总开关及对应应用开关。群名或联系人关键词只匹配标题，未获准的会话不读取正文。
- `splitMessages` 仅在末条结构化消息带截断标记且单行展开正文延续相同前缀时恢复文本。保留消息时间戳，沿用验证码过滤。缺少原文时仍保留待补全流程。

### 实机回归

1. 分别切到其他应用和锁屏，设两个不同时间的提醒，再测试撤销并在两分钟内重新设置。核对提醒诊断的调度、广播、校验、响铃、通知记录，确认能听见声音且关闭和小睡有效。关闭全屏权限后重复测试。
2. 在未连接监听时为 QQ 和微信添加群名关键词，重新进入确认规则保留。授予通知使用权并开启感知后，让同一会话连续发两条不同的事项，再用未匹配的会话发一条。预期仅前两条进入解析。
3. 对照有完整展开正文和只有截断预览的长通知，检查时间地点、历史消息、待补全状态和验证码过滤。验证只用测试消息，保留诊断时避免记录个人聊天内容。

### 七项验收的补充约束

| 场景 | 验收方法和预期 |
| --- | --- |
| 覆盖升级 | 先核对签名，在旧版建立一个待办并关联地点。覆盖安装后核对数据、地点绑定和历史。Room 从 6 迁到 7，测试后不要用数据库版本 6 的旧包覆盖新版。 |
| 改期 | 设 4 分钟后提醒，立即改为 1 分钟后并锁屏。新时刻提醒一次，原时刻不再提醒。核对诊断中只有一次有效投递。 |
| 地点与撤销 | 保持提醒时间，把三教204改成实验楼B301，关闭详情隐藏后核对新地点。另建两个提醒，分别完成和删除，确认到点无声。 |
| QQ 会话 | 在不同群和同名群中分别发送测试通知。系统提供可核验的会话时，从待选列表加入对应系统会话。绑定后同名但标识不同或缺失的通知不读正文。手动名称和关键词规则仅按标题匹配，无法独立区分同名群。 |
| 取消重放 | 导入毕业照活动并确认取消，再次导入原消息。最近 30 天内保留的取消记录在解析、确认写入时各核对一次。旧消息被拦截，来源时间不明时提示核对。下一周的新场次可单独创建。 |
| 路线刷新 | 勾选有坐标的事项，改到未建档地点，旧站点及其连线应消失。若旧地点另有选中事项或仍为终点，该地点仍会显示。 |
| 云端开关 | 关闭再开启云解析。首次验证最多等待 8 秒，后台更新令牌仍为 4 秒。切换代理或关闭后，迟到的开启响应不会覆盖新设置。 |
