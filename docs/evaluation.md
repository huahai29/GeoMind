# 知途评测方法与结果

[返回首页](../README.md) · [系统设计](../DESIGN.md) · [地图实走](./map-rendering-and-location.md) · [测试包与验收](./development-plan.md#本轮测试与验收)

## 现有证据能回答什么

| 范围 | 可核对的记录 | 结论边界 |
| --- | --- | --- |
| 应用构建 | [05c0521 的 Actions 运行](https://github.com/huahai29/GeoMind/actions/runs/49748967807) | Worker 测试、默认 JVM 任务和 Debug 打包成功。该次 push 跳过了 PR 专用的模拟器步骤 |
| 早期模型专项 | [历史 README](https://github.com/huahai29/GeoMind/blob/9b1c3e9/README.md#L37) · [固定输入](../app/src/test/resources/phase2a_samples.json) | 首轮记录使用 `deepseek-chat`，覆盖手工转写文本。仓库缺少当轮逐样本输出、精确运行日期和对应程序提交号 |
| 当前端到端体验 | [联合验收安排](./development-plan.md#联合验收补充项) | 要在同一安装包上另测通知可见性、OCR、授权、事项确认、锁屏投递和实际路线 |

### 早期 Phase 2A 记录

当前默认模型为 DeepSeek Flash（`deepseek-flash`）。本节保留 `deepseek-chat` 的历史结果，Flash 复测结果待记录。

以下数字沿用首轮记录，统计口径按[现有评测脚本](../app/src/test/java/com/geomind/app/Phase2ALiveEvaluationTest.kt)解释。后续代码已变化，复测时应另起记录。

| 指标 | 首轮记录 | 计数规则与限制 |
| --- | --- | --- |
| 变更动作与目标匹配 | 7 / 7 | 6 条 `UPDATE` 和 1 条 `STALE_SOURCE`。先比较动作和预期事项 ID，再核对字段。地点不对的更新仍可能在此项得分 |
| 错误合并 | 0 / 7 | 分母是实际提出的 `UPDATE` 和 `DUPLICATE` 数。目标为空或不在该样本允许的目标集合中计一次错误 |
| 预设字符串命中 | 0 次 / 12 个请求 | 在序列化请求体中查找每条样本的 `forbidden_leaks`。同一请求可能命中多项，筛查范围限于列出的字符串 |
| 整条样本通过数 | 未留存 | 测试断言要求至少 10/12 且预设字符串命中为零。不能从断言阈值推算当轮通过数 |
| 字段正确率 | 未单列 | 脚本有地点、时间、详情等条件检查，缺少独立的逐字段分母 |

举例来说，S01 同时要求更新实验课和新建体测。即使原课程匹配正确，遗漏体测也会让整条样本失败。对于预期列表非空的样本，脚本逐项查找预期结果，未逐一检查多余的输出。统计误新增时还要逐条对照全部预测。

### 样本清单

`phase2a-v1` 共 12 条输入，包含 6 个更新、4 个新增、1 个旧消息拦截和 1 个重复提议。S01 有两个预期动作，S12 预期为空。

| 样本 | 检查重点 | 预期动作 |
| --- | --- | --- |
| S01 | 一条公告里换教室并新增体测 | UPDATE + CREATE |
| S02、S03 | 课程或作业名称相似，避免合并到旧事项 | 各 CREATE |
| S04、S05 | 取件码替换与敏感字段检查 | 各 UPDATE |
| S06 | 旧截图晚于新安排导入 | STALE_SOURCE |
| S07、S08 | 消息时间未知、作业延期并补材料 | 各 UPDATE |
| S09 | 跨来源重复取件通知 | DUPLICATE |
| S10 | 面试改期并更换到未建档地点 | UPDATE |
| S11、S12 | 续费通知与无关闲聊 | CREATE、空列表 |

## 如何复测

在仓库根目录按[构建说明](../README.md#从源码运行)配置 JDK 17 和 Android SDK。记录 `git rev-parse HEAD`、设备或模拟器架构、测试时间和样本版本。以下为 PowerShell 命令。

```powershell
# 本地规则、数据处理和模拟请求
.\gradlew.bat :app:testDebugUnitTest
node --test cloud/notification-relay/worker.test.mjs

# 已连接的 ARM 设备。x86_64 模拟器需追加 "-Pgeomind.emulatorTests=true"
.\gradlew.bat :app:connectedDebugAndroidTest
```

[离线测试目录](../app/src/test/java/com/geomind/app/)覆盖模拟 HTTP 请求、通知过滤、OCR 处理流程、路线与提醒。[Room 插桩测试](../app/src/androidTest/java/com/geomind/app/TaskRevisionTransactionTest.kt)覆盖事务回滚、重复操作、迁移、收件箱与分享恢复等。核对测试报告中的执行数和跳过数。

### 可选的真实模型调用

在本机 `secrets.properties` 中配置 `DEEPSEEK_API_KEY`。`DEEPSEEK_MODEL` 省略或留空时默认使用 `deepseek-flash`。已有配置中的非空值优先，复测前请核对，运行后以报告中的模型名为准。此命令直连模型并消耗额度。缺少密钥或开关时，JUnit 会跳过该用例。

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "com.geomind.app.Phase2ALiveEvaluationTest" "-DrunLiveDeepSeekEval=true" --rerun-tasks
```

1. 在 `app/build/reports/tests/testDebugUnitTest/index.html` 中找到该类，确认用例实际执行，查看标准输出与失败原因。
2. 记录模型名、提交号、时间、样本版本、整条通过数、错合并和请求体命中数。保留脱敏汇总，原始日志可能含输入片段。
3. 专项脚本将固定文本和已有事项传给本机 `DeepSeekL2Parser`。当前 APK 还经过本地路由、授权及中转，再由手机关联事项。复测报告要写明调用路径。

## 校园试用如何计数

用同一组已获授权的脱敏材料分别走文本输入和截图入口。先记识字原始误差，再核对解析结果。用户手动修正前记录首次结果，修正后单独记录是否完成。分母为零时填“无适用样本”。

| 指标 | 统计方式 |
| --- | --- |
| 通知完整率 | 可提取完整正文的通知数 / 测试中监听服务收到的目标通知数。另记测试端发送数，按设备、系统和来源分组 |
| 字段正确率 | 分别计算标题、时间、地点、取件详情正确数 / 该字段有明确预期的条数。时间未知另记误填数 |
| 漏变更与误新增 | 漏掉的变更数 / 应变更数，额外新建数 / 全部新建提议数 |
| 旧提醒残留 | 旧时间仍响的次数 / 已确认改期且观察至旧时间之后的次数。另记新时间是否只响一次 |
| 路线误差 | 分开记录步行路网、混合路段和估算路线的预计与实走分钟，记录推荐可达却迟到的条数 / 实走的可达推荐数 |
| 用户反馈 | 记录参与人数、实际天数、完成任务数、遇到的障碍及后续改动，保留匿名反馈编号 |

### 单轮记录模板

| 版本与环境 | 入口及样本 | 预期和实际差异 | 指标与分母 | 证据及待复测项 |
| --- | --- | --- | --- | --- |
| 提交号、APK 链接、机型、系统、日期 | 输入方式、样本 ID、网络与授权，涉及模型时附模型和中转版本 | 首次结果、用户修正及最终状态 | 通过数 / 有效样本数，另列跳过原因 | 脱敏报告链接、失败编号、复测结论 |
