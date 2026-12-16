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

## 改期、提醒和会话授权

- 解析器提取原场次，确认用例与任务仓库在写入前复查最近 30 天的取消记录。Room 6→7 迁移保留原待办和地点。回归时要同时检查旧通知和取消前已生成的待确认提议。
- 定时提醒按实例去重。小睡独立保存，保留原提前量。系统通知渠道负责铃声和震动，全屏页面负责操作。诊断中的投递成功仅表示系统接受了通知，实际发声受音量、勿扰和渠道设置影响。
- 隐私页分开显示系统授权和监听连接。QQ、TIM、微信等社交应用需要 Android 12 及以上的可核验会话标识。关键词仅筛选候选，需手动授权具体会话。撤权时使旧任务失效并尝试取消在途请求。
- 末条消息截断时，仅在展开正文符合原消息前缀等条件时尝试恢复，保留消息时间和验证码过滤。原文缺失时可用粘贴或截图补全。

### 实机回归

1. 用相同签名覆盖安装旧版，检查原待办和地点。确认取消活动后重新导入原消息，并尝试确认旧提议，检查活动是否仍保持取消。
2. 将 4 分钟后的提醒改到 1 分钟后，锁屏观察满 4 分钟。再分别验证只改地点、完成、删除、小睡和关闭全屏权限后的行为。
3. 锁屏时从已授权和未授权的 QQ 群分别发消息，核对只有已授权群进入解析。撤权后确认排队消息不会写入。若无可核验身份，检查手动导入入口。
4. 将路线中已选任务改到未建档地点，检查旧站点是否移除。测试临近关门时办理时长对排序的影响。
5. 关闭后再开启云端增强，检查令牌申请结果和失败提示。主动开启超时上限 8 秒，后台续期 4 秒。
