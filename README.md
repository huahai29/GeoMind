# 知途（GeoMind）

**懂你所记，知你所往。**

知途是一款面向大学生的 Android 日程助手。它从通知、截图和粘贴的文字中提取待办，帮你核对临时变更。出门前，选好下一站，还能看看顺路取件要多走几分钟。

第二十届全国大学生软件创新大赛 · 赛题二「AI 融入日常」

[下载 develop 测试包](https://github.com/huahai29/GeoMind/actions/workflows/build-apk.yml?query=branch%3Adevelop) · [安装说明](#安装测试包) · [技术设计](./DESIGN.md) · [赛事资料](./docs/contest/README.md)

## 明天换教室，原来的提醒怎么办？

> 课程群发来消息：“明天下午两点的大学物理课改到二教 108，时间不变。”

假设你已经把这节课记在一教 302，设了 13:30 的提醒。下面用这条示例消息走一遍。

1. 在「清单」点「粘贴文本」，填入消息后点「开始解析」。也可以点「选截屏」，一次最多选 9 张。
2. 知途匹配到原课程后，会列出旧版本和新提议。核对教室从一教 302 改到二教 108，上课时间仍是 14:00。
3. 点「确认更新并重挂闹钟」。知途撤销旧提醒，按新教室重新安排 13:30 的提醒。以后翻到旧截图时，系统会根据可用的消息时间判断它是否过时。
4. 打开「顺路路线」，把二教 108 设为「我的下一站」，勾选取快递。对比直接去教室和途经驿站的预计用时，再决定是否取件。新教室还没有坐标时，先在地图上选点。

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
    C -->|已授权且需补充解析| E[脱敏文字片段经代理发送给 DeepSeek]
    E -->|候选结果| D
    D --> F[用户核对并确认]
    F --> G[更新本地清单和提醒]
    G --> H[选择待办和终点]
    I[高德步行路网或直线估算] --> J[本地排序并计算绕行时间]
    H --> J
```

- **截图与通知**　随应用打包的 ML Kit 中文识字模型在手机上处理截图。启用通知监听后，可选择允许读取的应用和会话。通知正文被截断时，可打开原消息或用截图补全。
- **AI 云端语义增强**　在隐私中心开启后，白名单通知中本机未能识别的片段可经脱敏后连同来源类别、可用的发送时间发给代理。默认通过团队部署的阿里云函数计算中转调用 DeepSeek。粘贴文本和截图识字结果需额外授权。
- **发送范围**　应用的云解析请求不包含截图原图和已有待办。自动脱敏可能遗漏敏感信息，可随时关闭云端增强。离线时仍可用本地规则解析或手动录入。
- **地图与定位**　授权高德服务后，地图、定位和步行查询可能发送位置及路线坐标。最多 4 个不同待办地点时查询双向步行距离，更多地点时按排好的顺序查询各段及起终点直达路线。可在路线页撤回授权。

## 安装测试包

适用于 Android 8.0 及以上的 ARM 手机。默认调试包包含 `arm64-v8a` 和 `armeabi-v7a`，使用 x86_64 模拟器请看下方构建命令。

| 用途 | GitHub Actions | Artifact 名称前缀 |
| --- | --- | --- |
| 日常测试 | [develop](https://github.com/huahai29/GeoMind/actions/workflows/build-apk.yml?query=branch%3Adevelop) | `GeoMind-test-develop-` |
| 整体验收 | [main](https://github.com/huahai29/GeoMind/actions/workflows/build-apk.yml?query=branch%3Amain) | `GeoMind-acceptance-main-` |
| 单项功能预览 | [手动运行功能分支](https://github.com/huahai29/GeoMind/actions/workflows/build-apk.yml) | `GeoMind-preview-` |

1. 登录 GitHub，打开目标分支对应提交的成功构建。在运行摘要的 **Artifacts** 中下载匹配前缀的 ZIP。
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

在本机 `secrets.properties` 填写 `DEEPSEEK_API_KEY` 后，运行以下命令会直接调用模型并消耗额度。密钥仅供这项 JVM 评测使用。

```powershell
.\gradlew.bat :app:testDebugUnitTest "-DrunLiveDeepSeekEval=true"
```

仓库保留的 [Cloudflare Worker](./cloud/notification-relay/) 可用 `node --test cloud/notification-relay/worker.test.mjs` 单独测试。当前 APK 默认中转的连通性需在真机上另行验证。

</details>

## 测试与进度

- **自动化测试**　[JVM 测试](./app/src/test/java/com/geomind/app/)覆盖消息解析、脱敏、截图识字流程、提醒和路线计算。[Room 插桩测试](./app/src/androidTest/java/com/geomind/app/TaskRevisionTransactionTest.kt)检查事务写入和回滚。
- **早期模型评测**　Phase 2A 使用 `deepseek-chat` 对 [12 条固定样本](./app/src/test/resources/phase2a_samples.json) 单独评测。首轮识别出 7/7 条变更，错误合并 0/7，12 个请求体中有 0 个命中样本预设的敏感字符串。结果仅覆盖[该评测脚本](./app/src/test/java/com/geomind/app/Phase2ALiveEvaluationTest.kt)和样本集。
- **真机待验收**　用同一个 develop 测试包核对跨日截图、截断通知、改期后撤销旧提醒、云端回退和校园路线实走。验收标准见[团队开发规划](./docs/development-plan.md)。

<details>
<summary>工程记录与后续计划</summary>

**PR #22–31** 涵盖长公告解析、事务写入、提醒同步、通知收件箱与会话白名单、分享草稿恢复、高德授权撤回和路线诊断。

**校园试用计划**

- 2027 年 1 月 3 日前完成联合验收，向 8–10 名同学发放同一版本的试用包。
- 1 月 3–10 日开展 5–7 天校园试用，实走校门与围墙附近的路线，按通过数和总样本数汇总结果。计划 1 月 10 日冻结功能。
- 1 月 11–14 日修复交付问题，录制实机演示并提交参赛材料。

待评估功能包括后台地理围栏提醒，以及淘宝、京东、拼多多和菜鸟的待收货入口。计划优先打开订单页，无法直达时打开应用首页，未安装时提示用户。

</details>

## 项目文档

- [技术设计](./DESIGN.md) · [当前 Room 数据库定义](./app/src/main/java/com/geomind/app/data/GeoMindDatabase.kt) · [地图与定位验收](./docs/map-rendering-and-location.md)
- [贡献指南](./CONTRIBUTING.md) · [缺陷记录](./BUGS.md) · [代码复查](./docs/code-review-181.md)
- [赛事时间、评分标准与材料模板](./docs/contest/README.md)
