# 知途（GeoMind）

> **懂你所记，知你所往**  
> 第二十届全国大学生软件创新大赛 · 赛题 2「AI 融入日常」参赛作品（单手机端 Android 原生应用）

详细架构设计、隐私脱敏协议与四阶段验收路线请见：[DESIGN.md](./DESIGN.md)  
团队协同开发、分支提交、密钥安全与代码规范请必读：[CONTRIBUTING.md](./CONTRIBUTING.md)  
当前 P0 待修复缺陷与加固清单（优先处理）：[BUGS.md](./BUGS.md)

本阶段任务、验收标准和 PR 提交流程见[团队开发规划](./docs/development-plan.md)。

[181 项代码复查与修复建议](./docs/code-review-181.md) 覆盖 26 个模块，其中 73 项有源码支持，51 项需限定，20 项待验证，37 项为改进建议。可按编号查看源码和验证方向。

---

## 当前进度：Phase 1 ~ 3 全链路已落地（`v0.3.3-phase3b` · 试用候选包就绪）

> 离线单元测试 **21 / 21 全部通过**（`GeoMindCoreTest` 9 + `DeepSeekL2ContractTest` 3 + `ScreenshotOcrProcessorTest` 3 + `RouteRoadNetworkTest` 2 + `NotificationCaptureEngineTest` 4）；首轮真实 DeepSeek (`deepseek-chat`) 12 条大学生场景样本实测：**变更识别 `7/7`（漏变更 `0`）、错合并率 `0/7`、外发序列化请求体隐私泄露 `0/12`**、单次均值 ~1.05s。

- **Phase 1 · 离线清单底座与闹钟防误响加固**：
  - Room 本地 4 张核心表（`tasks`、`task_revisions`、`places`、`capture_logs`），纯本地零云端同步；
  - 定时提醒支持分钟级自定义与滚轮选择；改期/完成/删除强制凭旧 `alarmRequestCode` 撤旧闹钟；
  - **投递前 DB 二次校验（`ReminderDeliveryGuard`）**：闹钟广播触发前强制查 Room 核对 `version / remindAtMillis / alarmRequestCode / isCompleted`，通知正文直读 Room 最新教室；
  - **只改教室保时间按新版本重挂** + **开机/时间变更/精确闹钟权限恢复统一重排（`ReminderRescheduleReceiver`）**。
- **Phase 2A · 全请求脱敏 DeepSeek L2 与分层路由**：
  - `PrivacyMasker` 对新消息及初筛候选事项全字段统一替换手机号/取件码/长编号，并以临时编号 `T1..Tn` 替代真实主键，单元测试直接拦截实际序列化后的 HTTP 请求体断言 0 隐私泄露；
  - `DeepSeekL2Parser` + `HybridTaskParseRouter`：单句标准新取件码/账单 0ms 走本地 L1，口语/多事项/变更走脱敏 L2，断网或异常自动降级 L1；支持 `detail_replace` 局部替换旧取件码并保留柜号、支持消息时间未知兜底与 `STALE_SOURCE` 单调时间保护。
- **Phase 2B · 随 APK 打包中文离线 OCR（单次上限 9 张）**：
  - 集成 bundled 版 Google ML Kit 中文端侧 OCR（`text-recognition-chinese:16.0.1`），国产机无需 Google Play Services，图片 100% 端侧离线识字绝不上传；
  - 支持 App 内批量选图（≤9 张）及系统单图/多图分享（`ACTION_SEND` / `ACTION_SEND_MULTIPLE`），自动过滤状态栏噪声并严格区分截图时间与消息发送时间。
- **Phase 3A · 高德单校区主动顺路规划 + 地图一键选点**：
  - 集成高德 Android 3D 地图、北斗/GNSS 定位和步行规划 V2。地图支持切换街道图与卫星图，真实步行轨迹用实线展示，缺少路网的路段用虚线估算。最多 4 个地点时查询双向步行矩阵，地点更多时查询已规划顺序的路段；
  - 地图首屏、重新定位和真机验收的后续工作见[地图渲染与定位刷新计划](./docs/map-rendering-and-location.md)。
  - 教室改到未建档新楼时立即清除旧 `placeId`、移出当前路线并提示「新地点待选点」，支持直接在高德底图落针建档并即时重算路线。
- **Phase 3B · 四字段通知监听 + 精细白名单 + 按 App 种类分组**：
  - `GeoMindNotificationListener` 严禁无障碍扫屏，未勾选 App 在代码第一行直接 `return` 零捕获；社交 App（QQ/微信）默认关闭，QQ 支持「仅关注群名关键词」过滤；
  - 严格按 `EXTRA_MESSAGES → EXTRA_BIG_TEXT → EXTRA_TEXT_LINES → EXTRA_TITLE + EXTRA_TEXT` 四字段提取，隔离验证码、丢弃空壳通知、残缺通知生成带【打开原消息】与【截屏补全】的引导卡；
  - Tab 1 新增「按 App 分组」5 组折叠视角（🛒购物与快递 / 💬社交与通知群 / 🎓校园与学习 / 💳账单与生活 / ✍️手动自建），Tab 3 实时记录「机型 × 来源」通知捕获分子/分母统计。

## 后续路线（Phase 4 冲刺）
- **当前 ~ `01/03`**：真机全链路体检 + 清理 [`BUGS.md`](./BUGS.md) P0 项，向 10 名同学发放校园试用包；
- **`01/03 ~ 01/10`**：真实校园 5~7 天试用与围墙/校门实走采样，收集全部**分子/分母**真实指标，**`01/10` 冻结功能**；
- **`01/11 ~ 01/14`**：修复交付问题、录制 3 分钟一镜到底实机演示视频、完稿全部初赛文档并于 **`2027-01-15 18:00`** 截止前提前提交。

### 📋 待办功能规划清单（Backlog）
- [ ] **一键直达电商「待收货」快捷入口（淘宝 / 京东 / 拼多多 / 菜鸟）**（计划安排在 `01/10` 冻结前体验增强窗口）
  - **交互位置**：放在 Tab 1「按 App 分组」的 `🛒 购物与快递` 分组标题栏右侧（或快递类待办卡片底部），展示紧凑快捷胶囊：`淘宝待收货`、`京东待收货`、`拼多多待收货`、`菜鸟`。
  - **合规实现与三层降级策略（零无障碍、纯标准 Android DeepLink）**：
    1. 在 `AndroidManifest.xml` 中补充 Android 11+ `<queries>` 包可见性声明（`com.taobao.taobao`、`com.jingdong.app.mall`、`com.xunmeng.pinduoduo`、`com.cainiao.wireless`）；
    2. **Layer 1（深链直达待收货）**：优先通过各 App 的订单/待收货 Scheme 拉起对应页面（如京东 `openapp.jdmobile://virtual?...wait4Delivery`、拼多多订单页 Scheme、淘宝订单页 Scheme）；
    3. **Layer 2（版本变更优雅降级）**：因电商大厂私有 Scheme 可能随版本变动或被风控拦截，若深链未命中则自动降级调用 `getLaunchIntentForPackage()` 一键拉起对应 App 首页；
    4. **Layer 3（未安装兜底）**：本机未安装该 App 时仅弹出轻量提示，绝不崩溃。
  - **真机验收点**：分别在已安装/未安装状态下点击各快捷入口，验证直达待收货或平滑降级拉起首页，形成「查物流 → 截屏分享回知途 OCR 更新取件码」完整体验闭环。
- [ ] **清理 [`BUGS.md`](./BUGS.md) 全部 P0 项**（发 10 人校园试用包前完成）。
- [ ] **后台地理围栏被动顺路提醒**（按既定节奏放在 `01/03` 校园试用包发出后再评估推进）。
- [ ] **10 人校园 5~7 天真实试用与围墙/校门路线实走采样**（按分子/分母汇总评测数据）。

---

## 🏆 赛事规则、评分标准与交付清单速查（摘自官方附件 1~8）

> **官方原件与模板目录**：全部官网空白原件已整理至 [`docs/contest/`](./docs/contest/)（含赛题详情、能力清单、报名方法、流程安排、评分标准，以及 [`docs/contest/templates/`](./docs/contest/templates/) 内的全部空白提交模板与 Agent 轨迹导出指南）。  
> **隐私提示**：仓库内仅存放官网**空白原件**；填写了队员/指导教师真实个人信息的《团队参赛证明表》与《参赛者声明》切勿提交至本公开仓库。

### 1. 关键赛程时间节点
| 阶段 | 时间节点 | 说明 |
| :--- | :--- | :--- |
| **报名 & 区域初赛提交** | **2027-01-15 18:00 截止** | 官网报名并提交区域初赛作品与文档（队内锁定 `01-14` 提前提交） |
| **区域赛评审阶段** | `2027-01-15 ~ 2027-04-15` | 区域初赛、复赛、决赛；`04-16` 公布全国赛复赛名单 |
| **全国赛复赛提交** | `2027-04-17 ~ 2027-04-19 18:00` | 以区域决赛材料为准；`04-30` 公布全国总决赛名单 |
| **全国总决赛与答辩** | `2027-05-18` 提交 / `05-22 ~ 05-23` 决赛 | 现场演示、答辩与颁奖 |

### 2. 评分权重对比（决定我们每个阶段的发力重点）
| 维度 | 区域初赛（满分 100） | 区域复赛 / 决赛 / 全国赛（满分 100） |
| :--- | :---: | :---: |
| **创新性**（题材 / 方案 / 体验） | **40 分**（初赛第一权重） | 20 分 |
| **应用价值**（商业及社会效益） | 20 分 | **30 分** |
| **软件技术**（架构 / 复杂度 / 深度 / 性能） | 25 分 | **30 分**（引入 **AI 辅助代码评测**） |
| **软件工程质量**（过程文档 / 软件质量） | 15 分 | **20 分**（要求开发过程可追溯） |

### 3. 作品 5 项通用硬性要求（缺一不可）
1. **完整闭环**：围绕真实场景完成“理解需求 → 提供方案 → 用户行动 → 反馈调整”；
2. **数据诚实**：说明数据来源与更新频率，缺失/估算/演示数据必须明确标注，评测指标同时报**分子与分母**；
3. **AI 贡献清晰**：写明 AI 承担的关键工作与自研/复用边界，效果表述与实际证据相符；
4. **真实验证**：提交选题依据、用户观察/访谈及真实试用反馈；
5. **用户可控**：建议与提醒可关闭，授权与记录可精细管理；敏感操作须由用户明确确认。

### 4. 提交材料进度与官方模板直达（附件 7）

| 状态 | 提交材料 | 快捷入口 / 官方空白模板 | 备注 |
| :---: | :--- | :--- | :--- |
| 🚧 | **可独立运行安装包（APK）** | [前往 `main` 验收包入口](https://github.com/huahai29/GeoMind/actions/workflows/build-apk.yml?query=branch%3Amain) | 复赛鼓励上架 OPPO 软件商店 |
| ⏳ | **实机演示视频** | — | 初赛前录制 3 分钟一镜到底实机演示 |
| ⏳ | **项目计划书** | [📄 打开模板](<./docs/contest/templates/第二十届全国大学生软件创新大赛-项目计划书模板.docx>) | 项目背景、规划与里程碑 |
| ⏳ | **设计及创新性分析报告** | [📄 打开模板](<./docs/contest/templates/第二十届全国大学生软件创新大赛-设计及创新性分析报告模版.docx>) | 对标初赛 40 分创新性核心文档 |
| ⏳ | **技术研究报告** | [📄 打开模板](<./docs/contest/templates/第二十届全国大学生软件创新大赛-技术研究报告模版.docx>) | 架构、脱敏网关、算法与实测指标 |
| ⏳ | **项目开发文档** | [📄 打开模板](<./docs/contest/templates/第二十届全国大学生软件创新大赛-项目开发文档模版.docx>) | 可基于 `DESIGN.md` 扩写 |
| ⏳ | **项目测试文档** | [📄 打开模板](<./docs/contest/templates/第二十届全国大学生软件创新大赛-项目测试文档模版.docx>) | 分子/分母真实评测与单测记录 |
| ⏳ | **AI 辅助编程交互记录** | [📄 记录模板](<./docs/contest/templates/第二十届全国大学生软件创新大赛-AI辅助编程交互记录文档模板.docx>) · [📘 轨迹导出指南](<./docs/contest/templates/大赛上传附件指南：常见Agent轨迹导出方法.pdf>) | 开发各阶段及时导出留存 |

### 5. 官方规则与报名附件原件（附件 1 ~ 8）

| 编号 | 官方文件（点击预览/下载） | 核心用途 |
| :---: | :--- | :--- |
| 附件 1 | [📕 赛题详情](<./docs/contest/附件1：第二十届全国大学生软件创新大赛-赛题详情.pdf>) | 四大赛题说明与 5 项通用要求 |
| 附件 2 | [📕 可支持能力清单](<./docs/contest/附件2：第二十届全国大学生软件创新大赛-可支持能力清单.pdf>) | OPPO 开放平台能力与商店上架指引 |
| 附件 3 | [📕 报名方法](<./docs/contest/附件3：第二十届全国大学生软件创新大赛-报名方法.pdf>) | 官网注册与组队报名操作流程 |
| 附件 4 | [📄 团队参赛证明表（空白）](<./docs/contest/附件4：第二十届全国大学生软件创新大赛-团队参赛证明表.docx>) | ⚠️ 填写个人信息后请勿提交至本公开仓库 |
| 附件 5 | [📕 参赛者声明（空白）](<./docs/contest/附件5：第二十届全国大学生软件创新大赛-参赛者声明.pdf>) | ⚠️ 签字版请勿提交至本公开仓库 |
| 附件 6 | [📕 流程安排](<./docs/contest/附件6：第二十届全国大学生软件创新大赛-流程安排.pdf>) | 报名、区域赛、全国复赛与决赛时间表 |
| 附件 7 | [📂 提交材料参考模板目录](./docs/contest/templates/) | 全部 7 份官方空白模板与导出指南（见上表） |
| 附件 8 | [📕 参赛项目阶段评分标准](<./docs/contest/附件8：第二十届全国大学生软件创新大赛-参赛项目阶段评分标准.pdf>) | 初赛与复赛/决赛 100 分详细打分细则 |

---

## 下载测试 APK

| 用途 | 下载入口 | Artifacts 名称开头 |
| --- | --- | --- |
| 日常功能测试 | [`develop` 测试包](https://github.com/huahai29/GeoMind/actions/workflows/build-apk.yml?query=branch%3Adevelop) | `GeoMind-test-develop-` |
| 整体验收 | [`main` 验收包](https://github.com/huahai29/GeoMind/actions/workflows/build-apk.yml?query=branch%3Amain) | `GeoMind-acceptance-main-` |
| 单项功能测试 | 由开发人员在 [打包工作流](https://github.com/huahai29/GeoMind/actions/workflows/build-apk.yml) 中选择包含新版工作流的功能分支，手动运行并分享对应运行链接 | `GeoMind-preview-` |

1. 每轮测试开始前，从对应入口打开目标分支当前提交的成功运行，核对 Artifacts 的名称开头。当前提交正在构建或构建失败时，等待该提交成功后再开始新一轮测试。
2. 在运行摘要或页面底部的 **Artifacts** 下载 ZIP，解压后将 APK 拖入安卓模拟器，或发送到 Android 8.0+ 真机安装。
3. 团队在同一轮测试中使用同一个 Artifact 下载链接。提交问题时附上该链接和 `build-info.json` 中的 `commit`。如果该产物过期或需要换包，统一更新本轮使用的链接。

APK 和 Artifact 名称包含用途、分支、Android 版本、短提交号、UTC 构建时间和运行编号。随包提供的 `build-info.json` 记录完整提交号、`versionCode`、APK 的 SHA-256 和签名指纹。历史产物 `GeoMind-debug-apk` 使用旧命名。

`develop` 和 `main` 收到推送后自动打包，提交到这两个分支的 PR 运行 CI 检查。功能分支先合入 `develop`，日常测试通过后再由 `develop` 提交 PR 合入 `main`，在 `main` 完成整体验收，再为通过验收的提交创建正式版本标签。

### 高德 Key 和调试签名

- GitHub Actions 的构建摘要会显示 APK 的包名、签名 SHA-1 和签名来源。遇到高德 `1008`，请在高德开放平台编辑该包使用的 **Android 平台 SDK** Key，核对包名 `com.geomind.app` 和实际 APK 的签名 SHA-1。
- 团队需要长期使用同一 SHA-1 时，在仓库 Actions Secrets 中配置 `GEOMIND_DEBUG_KEYSTORE_BASE64`，内容为团队专用 Android 调试 keystore 的 Base64。使用标准调试别名 `androiddebugkey` 和调试密码 `android`，通过 Secrets 保存文件内容。未配置时，GitHub runner 使用自己的临时调试签名。
- 本地需要生成同一签名的调试 APK 时，把环境变量 `GEOMIND_DEBUG_KEYSTORE` 指向同一份 keystore。签名不同的 APK 不能直接覆盖安装。

## 本地源码运行方式（可选）
1. 如需构建带高德底图的 APK，复制 [`secrets.properties.example`](./secrets.properties.example) 为 `secrets.properties` 并填写 `AMAP_API_KEY`。APK 使用端侧解析，`DEEPSEEK_API_KEY` 仅供显式运行的本地 JVM 评测使用。
2. 使用 **Android Studio (Ladybug / Jellyfish 及以上，JDK 17)** 打开本项目目录，等待 Gradle Sync 完成后即可编译运行至 Android 8.0+ 真机或模拟器；
3. 命令行运行全套离线单元测试：`.\gradlew.bat :app:testDebugUnitTest`；如需联网运行 12 条真实 DeepSeek 样本评测：`.\gradlew.bat :app:testDebugUnitTest -DrunLiveDeepSeekEval=true`。
