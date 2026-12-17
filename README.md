# 知途（GeoMind）

**懂你所记，知你所往。**

知途是一款面向大学生的 Android 事务助手。它从通知、截图和粘贴的文字中提取待办，帮你核对临时变更。出门前，选好下一站，还能看看顺路取件要多走几分钟。

第二十届全国大学生软件创新大赛 · 赛题二「AI 融入日常」

[下载重构分支测试包](https://github.com/huahai29/GeoMind/actions/workflows/build-apk.yml?query=branch%3Arefactor%2Farchitecture) · [安装说明](#安装测试包) · [技术设计](./DESIGN.md) · [评测记录](./docs/evaluation.md) · [赛事资料](./docs/contest/README.md)

试用时可在「隐私感知 → 性能诊断中心」自愿开启本地统计，按需导出 CSV 或 JSON。见[指标口径与操作说明](./docs/evaluation.md#试用包性能诊断)。

## 本轮开发方向

我们希望知途能回答两个问题。群里接连发了几条消息，**现在到底要做什么？** 出门前还想顺路办件事，**时间够不够？**

| 方向 | 当前版本 | 本轮计划 |
| --- | --- | --- |
| 多源信息融合与可信更新 | 匹配已有事项，展示变更，按时间证据拦截旧消息 | 在同一授权会话里识别“地点在 B203”这类补充消息。匹配不唯一时让用户选择，确认后再更新。 |
| 基于时间预算的顺路决策 | 清单首页根据近期定位、到场期限和办理耗时给出一条顺路建议，可确认打印为必要准备 | 用校园实走校准时间预留与风险阈值。 |

**参与开发**　从最新的 `origin/refactor/architecture` 创建任务分支，日常 PR 也提交到 `refactor/architecture`。信息融合引擎和顺路决策引擎可以并行开发。四个功能 PR 合入后，团队用同一份 APK 集中真机验收。

[查看四个 PR 的分工和验收条件](./docs/development-plan.md#四个功能-pr) · [贡献指南](./CONTRIBUTING.md) · [架构规范](./AGENTS.md)

## 明天换教室，原来的提醒怎么办？

> 课程群发来消息：“明天下午两点的大学物理课改到二教 108，时间不变。”

假设你已经把这节课记在一教 302，设了 13:30 的提醒。下面用这条示例消息走一遍。

1. 在「清单」点「粘贴文本」，填入消息后点「开始解析」。也可以点「选截屏」，一次最多选 9 张。
2. 知途匹配到原课程后，会列出旧版本和新提议。核对教室从一教 302 改到二教 108，上课时间仍是 14:00。
3. 点「确认更新」。知途撤销旧提醒，按新教室重新安排 13:30 的提醒。以后翻到旧截图时，系统会根据可用的消息时间判断它是否过时。
4. 打开「顺路路线」，如果新教室还没有坐标，先在地图上选点。将二教 108 设为「我的下一站」，勾选绑定了驿站的取件待办，查看比直达多走几分钟。判断能否赶上课时，还要自己留出取件和排队时间。

## 知途怎样处理日程变化

| 遇到的情况 | 知途的处理方式 |
| --- | --- |
| 群公告同时提到实验课换教室和体测改期 | 分别提取事项、时间和地点，逐条交给你核对。 |
| 快递换柜，取件码也更新了 | 匹配原待办，展示取件信息的变化，确认后更新。 |
| 作业延期后又导入早先的截图 | 有可靠时间依据时拦截过时消息。发送时间未知时，提示核对原文和日期。 |
| 提醒即将响起，事项刚好被修改或完成 | 发送前再次读取本地记录，核对版本、提醒时间和完成状态。 |
| 校门或围墙让直线距离失去参考价值 | 可查询高德步行路网。实线表示路网路线，虚线表示直线估算，估算距离可能低估绕行。 |

## 本地处理与云端授权

应用使用 Kotlin、Jetpack Compose 和 Room。清单、变更记录和提醒保存在手机上。你可以手动添加事项、选择提醒时间，也可以按应用和会话设置通知白名单。

```mermaid
flowchart TD
    A[白名单通知或粘贴文本] --> C[本地规则解析]
    B[截图] -->|端侧 OCR| C
    C --> D[在本机匹配已有事项]
    C -->|已授权且需补充解析| E[经代理发送脱敏片段给 DeepSeek Flash]
    E -->|候选结果| D
    D --> F[用户核对并确认]
    F --> G[更新本地清单和提醒]
    G --> H[选择待办和终点]
    I[高德步行路网或直线估算] --> J[本地排序并计算绕行时间]
    H --> J
```

- **截图与通知**　随应用打包的 ML Kit 中文识字模型在手机上处理截图。启用通知监听后，可按应用设置白名单；社交应用（QQ/TIM、微信、钉钉）默认关闭，不再用群名作为授权凭据，需 Android 12 及以上系统与第三方应用均提供可核验的会话身份后重新授权，缺失时请手动粘贴或导入截图。通知正文被截断时，可打开原消息或用截图补全。
- **提醒与响铃边界**　定时提醒的铃声和震动由 Android 的「知途 · 强力定时闹钟」通知渠道负责；全屏页只提供关闭、小睡与完成，通知关闭时不会绕过渠道另行播放。系统是否发声、循环多久或展示全屏受渠道设置、闹钟音量、勿扰及厂商系统限制；打开通知栏或撤回通知可停止系统循环。诊断显示“已提交系统”不等于实测响铃。
- **AI 云端语义增强**　在隐私中心开启后，白名单通知中本机未能识别的片段可经脱敏后连同来源类别、可用的发送时间发给代理。默认通过团队部署的阿里云函数计算中转调用 DeepSeek Flash（`deepseek-flash`）。粘贴文本和截图识字结果需额外授权。
- **发送范围**　应用的云解析请求不包含截图原图和已有待办。单测核对合成样本的 HTTP 请求体，未发现样本列举的字段不代表自由文本已匿名；自动脱敏可能遗漏敏感信息，可随时关闭云端增强。离线时仍可用本地规则解析或手动录入。
- **地图与定位**　授权高德服务后，地图、定位和步行查询可能发送位置及路线坐标。路网数据缺失时会标注估算。路线按每项预计办理 4 分钟计入截止与关门约束，优先选择能按时办完的顺序，不把到达当作办完；多绕行的分钟数仅计算额外步行时间，取件或排队需要另留时间。可在路线页撤回授权。

## 安装测试包

适用于 Android 8.0 及以上的 ARM 手机。默认调试包包含 `arm64-v8a` 和 `armeabi-v7a`，使用 x86_64 模拟器请看下方构建命令。

| 用途 | GitHub Actions | Artifact 名称前缀 |
| --- | --- | --- |
| 日常测试 | [refactor/architecture](https://github.com/huahai29/GeoMind/actions/workflows/build-apk.yml?query=branch%3Arefactor%2Farchitecture) | `GeoMind-test-refactor-architecture-` |
| 整体验收 | [main](https://github.com/huahai29/GeoMind/actions/workflows/build-apk.yml?query=branch%3Amain) | `GeoMind-acceptance-main-` |
| 单项功能预览 | [手动运行功能分支](https://github.com/huahai29/GeoMind/actions/workflows/build-apk.yml) | `GeoMind-preview-` |

1. 登录 GitHub，打开目标分支对应提交的成功构建。在运行摘要的 **Artifacts** 中下载匹配前缀的 ZIP。分支测试包对应 `push` 或手动构建，PR 检查不会生成可分发 APK。
2. 解压后在手机上安装 APK。同一轮测试使用同一个下载链接，换包时同步给全员。
3. 反馈问题时附下载链接、`build-info.json` 中的 `commit`、设备型号、系统版本和复现步骤。

## 从源码运行

使用 JDK 17 和 Android SDK Platform 35。在 Android Studio 中打开仓库根目录，按 [local.properties.example](./local.properties.example) 配置本机 SDK 路径并同步 Gradle。

需要高德底图时，将 [secrets.properties.example](./secrets.properties.example) 复制为 `secrets.properties`，填写 `AMAP_API_KEY`。遇到高德错误码 `1008`，核对 Android SDK Key 绑定的包名 `com.geomind.app` 和 APK 签名 SHA-1。

在仓库根目录运行以下 PowerShell 命令。macOS 和 Linux 可将 `.\gradlew.bat` 换成 `./gradlew`。

```powershell
# 构建调试包并运行本地单元测试
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest

# 在已连接的 ARM 真机上运行插桩测试
.\gradlew.bat :app:connectedDebugAndroidTest

# x86_64 模拟器，构建并安装兼容的调试包
.\gradlew.bat :app:installDebug "-Pgeomind.emulatorTests=true"
.\gradlew.bat :app:connectedDebugAndroidTest "-Pgeomind.emulatorTests=true"
```

<details>
<summary>统一调试签名与可选联网评测</summary>

Actions 构建摘要列出包名、签名 SHA-1 和签名来源。仓库 Secret `GEOMIND_DEBUG_KEYSTORE_BASE64` 用于固定调试签名。本地可将 `GEOMIND_DEBUG_KEYSTORE` 指向同一份调试 keystore。

本机 `secrets.properties` 中的 `DEEPSEEK_API_KEY` 仅供 JVM 专项评测使用。下方命令直接调用模型并消耗额度。缺少密钥时用例会跳过，详见[复测与报告读取](./docs/evaluation.md#可选的真实模型调用)。

```powershell
.\gradlew.bat :app:testDebugUnitTest "-DrunLiveDeepSeekEval=true"
```

[云端中转说明](./cloud/README.md)列出 APK 默认中转、仓库内 Cloudflare Worker 和本地模型评测各自的配置及验证方法。

</details>

## 测试与进度

- **自动化测试**　[JVM 测试](./app/src/test/java/com/geomind/app/)覆盖消息解析、脱敏、截图识字流程、提醒和路线计算。[Room 插桩测试](./app/src/androidTest/java/com/geomind/app/TaskRevisionTransactionTest.kt)检查事务写入和回滚。
- **早期专项评测**　在 [12 条固定文本](./app/src/test/resources/phase2a_samples.json)中，首轮使用 `deepseek-chat`，6 条更新和 1 条旧消息拦截均匹配预期动作与目标。该记录仅对应当时的模型和脚本，Flash 的结果需另行评测。[指标定义与历史结果](./docs/evaluation.md)
- **真机验收**　跨日截图、通知截断、改期提醒及校门绕行按[本轮计划](./docs/development-plan.md)验证。

## 项目文档

| 想了解什么 | 从这里开始 |
| --- | --- |
| 为什么能保留原提醒、重算路线 | [系统设计与四张技术图](./DESIGN.md) · [Room 数据库](./app/src/main/java/com/geomind/app/data/GeoMindDatabase.kt) |
| 哪些数据会发到云端 | [授权、请求格式与服务配置](./cloud/README.md) |
| 如何复测模型和路线 | [评测方法](./docs/evaluation.md) · [评测脚本](./app/src/test/java/com/geomind/app/Phase2ALiveEvaluationTest.kt) · [地图实走](./docs/map-rendering-and-location.md) |
| 如何参与开发和交付 | [贡献指南](./CONTRIBUTING.md) · [开发分工与验收](./docs/development-plan.md) · [赛事资料与模板](./docs/contest/README.md) |