# 知途（GeoMind）

> **懂你所记，知你所往**  
> 第二十届全国大学生软件创新大赛 · 赛题 2「AI 融入日常」参赛作品（纯单手机端 Android 原生应用）

知途面向大学生高频真实日程痛点（**临时调课换教室、体测/面试/班会改期、快递换柜与超时收费、作业延期与会员续费防反薅**），构建 **「定时防漏清单 + 多源变更追踪（Diff 审计与防旧覆盖）+ 自选待办“下一站”顺路规划」** 三层合一闭环：

- **形态边界**：纯单手机端独立运行，不做多设备协同，不做账号登录与云端同步数据库；
- **反“AI 套壳”与隐私诚实**：顺路排序 100% 本地算法计算，固定格式走 L1 离线正则，端侧图片识字用随 APK 打包的离线中文 OCR；仅在复杂语义解析时经**全请求统一隐私脱敏网关**发送占位符短文本，绝不上传原始截屏及真实手机号/取件码/学号。

---

## 📚 工程与文档速查导航

| 文档 / 目录 | 说明 |
| :--- | :--- |
| [DESIGN.md](./DESIGN.md) | 总体架构、Room 四表设计、全请求脱敏协议与四阶段验收蓝图 |
| [docs/development-plan.md](./docs/development-plan.md) | 当前阶段任务拆分、验收标准与 PR 提交流程 |
| [CONTRIBUTING.md](./CONTRIBUTING.md) | 团队协同规范、分支策略、密钥安全与代码规范 |
| [BUGS.md](./BUGS.md) | P0 缺陷与工程加固归档（BUG-00 ~ BUG-03 已全部清零闭环） |
| [docs/code-review-181.md](./docs/code-review-181.md) | 181 项全库代码复查与修复建议（覆盖 26 个模块，73 项有源码支持 / 51 项需限定 / 20 项待验证 / 37 项改进建议） |
| [docs/map-rendering-and-location.md](./docs/map-rendering-and-location.md) | 高德底图首屏渲染、重新定位与真机验收专项计划 |
| [cloud/notification-relay/](./cloud/notification-relay/) | 轻量无状态脱敏中转 Worker（预算限流与密钥隔离，不落盘用户数据，含独立单测 `worker.test.mjs`） |

---

## 🚀 当前进度：`develop` 分支（`v0.3.3-phase3b` · Phase 1 ~ 3 全链路落地并完成多轮可靠性加固）

### 1. 已交付核心能力（Phase 1 ~ 3B）
- **Phase 1 · 离线清单底座与防误响闹钟**：
  - Room 本地持久化（`tasks`、`task_revisions`、`places`、`capture_logs`），支持手动增删改查、滚轮自选提醒时间（默认不擅自设闹钟）；
  - **投递前 DB 二次校验（`ReminderDeliveryGuard`）**：响铃前强制核对 Room 中当前 `version / remindAtMillis / alarmRequestCode / isCompleted`，通知正文直接读取最新教室；
  - **只改教室保时间按新版本重挂** + **开机 / 时间变更 / 精确闹钟权限恢复统一重排（`ReminderRescheduleReceiver`）** + 全屏闹钟提醒页（`AlarmAlertActivity`）。
  - 定时提醒的铃声和震动由 Android 的「知途 · 强力定时闹钟」通知渠道负责；全屏页只显示关闭、小睡、完成。通知关闭不会绕过渠道另行播放。系统是否发声、循环多久或展示全屏，受渠道设置、闹钟音量、勿扰及厂商系统限制；打开通知栏或撤回通知可停止系统循环。诊断显示“已提交系统”，不等于实测响铃。
- **Phase 2A · 全请求统一脱敏 DeepSeek L2 与分层路由**：
  - `PrivacyMasker` 对新消息及初筛候选事项全字段统一替换手机号/取件码/长编号，并以临时编号 `T1..Tn` 替代真实数据库 ID；单测核对合成样本的 HTTP 请求体，未发现样本列举的字段不代表自由文本已匿名；
  - `DeepSeekL2Parser` + `HybridTaskParseRouter`：单句标准新取件码/账单 0ms 走本地 L1，口语/多事项/变更走脱敏 L2，断网或异常自动降级 L1；支持 `detail_replace` 局部替换旧取件码并保留柜号、消息时间未知兜底与 `STALE_SOURCE` 单调时间保护；
  - 首轮真实 DeepSeek (`deepseek-chat`) 12 条大学生场景回归评测：**变更识别 `7/7`（漏变更 `0`）、错合并率 `0/7`、外发序列化请求体隐私泄露 `0/12`**、单次均值 ~1.05s。
- **Phase 2B · 随 APK 打包中文端侧离线 OCR（单次上限 9 张）**：
  - 集成 bundled 版 Google ML Kit 中文离线 OCR（`text-recognition-chinese:16.0.1`），国产手机无需 Google Play Services，图片 100% 端侧识字绝不上云；
  - 支持 App 内批量选图（≤9 张）与系统单图/多图分享（`ACTION_SEND` / `ACTION_SEND_MULTIPLE`），自动过滤状态栏噪声并严格区分截图生成时间与消息发送时间。
- **Phase 3A · 高德单校区主动顺路规划 + 地图一键选点**：
  - 集成高德 Android 3D 地图、北斗/GNSS 定位与步行规划 V2，支持街道图/卫星图切换；≤4 个待办点查询双向步行矩阵绕行校园围墙与校门，实线展示真实步行路网、虚线诚实标注离线估算；
  - 路线按每项预计办理 4 分钟计入截止与关门约束，优先选择能按时办完的顺序，不把到达当作办完。
  - 教室改到未建档新楼时立即清除旧 `placeId`、移出当前路线并提示「新地点待选点」，支持在底图落针建档并即时重算。
- **Phase 3B · 四字段通知监听 + 会话级精细白名单 + 按 App 分组**：
  - `GeoMindNotificationListener` 严禁无障碍扫屏，未勾选 App 在代码第一行直接 `return` 零捕获；社交 App（QQ/微信）默认关闭，不再用群名作为授权凭据。QQ/TIM、微信、钉钉需 Android 12 及以上系统与第三方应用都提供可核验的会话身份后重新授权，缺失时可手动粘贴或导入截图；
  - 严格按 `EXTRA_MESSAGES → EXTRA_BIG_TEXT → EXTRA_TEXT_LINES → EXTRA_TITLE + EXTRA_TEXT` 提取，隔离验证码、丢弃空壳、残缺通知生成带【打开原消息】与【截屏补全】的引导卡；
  - Tab 1 支持按 App 种类 5 组折叠视角（🛒购物与快递 / 💬社交与通知群 / 🎓校园与学习 / 💳账单与生活 / ✍️手动自建），Tab 3 实时统计「机型 × 来源」捕获指标。

### 2. `develop` 近期工程可靠性加固（PR #22 ~ #31）
- **事务级写入与版本回执（PR #24 / #25）**：任务写入与变更审计绑定 Room 事务回执，并接入 Android Room 事务插桩回归测试（`TaskRevisionTransactionTest`）纳入 CI 校验；
- **持久化提醒同步（PR #26）**：提醒调度状态随任务写入持久化同步，防止进程中断导致闹钟与数据库脱节；
- **持久化通知收件箱与会话级白名单（PR #28 / #31）**：通知捕获升级为有界持久化收件箱与事务确认决策，支持会话感知的通知控制与预览；
- **分享会话/草稿恢复与导入时间解耦（PR #29 / #30）**：支持恢复中断的分享会话与任务编辑草稿，拆分导入时间与消息时间证据，支持取消被新请求取代的在途 OCR；
- **高德隐私撤回保护与独立路线诊断（PR #23 / #27）**：撤回高德同意时丢弃在途回调，补充地图首帧追踪与独立路线状态诊断；
- **长校园公告精准动作-时间-地点绑定（PR #22）**：修复多事件长通知中时间与场地错配问题。

### 3. 自动化测试覆盖概览
| 测试类型 | 位置 / 套件 | 覆盖重点 |
| :--- | :--- | :--- |
| **JVM 离线单元测试（13 组）** | `app/src/test/java/com/geomind/app/` | 核心引擎、序列化 HTTP 隐私断言、OCR 清洗与取消、步行路网、通知白名单与收件箱、高德隐私撤回、长公告解析、写入回执与可靠性回归 |
| **Room 插桩回归测试** | `app/src/androidTest/.../TaskRevisionTransactionTest.kt` | Room 事务原子性与回滚一致性（CI 校验） |
| **DeepSeek L2 联网回归** | `Phase2ALiveEvaluationTest.kt` + `phase2a_samples.json` | 12 条真实大学生场景样本分子/分母评测（显式开关触发） |
| **云端无状态中转单测** | `cloud/notification-relay/worker.test.mjs` | 预算限流、鉴权与脱敏中转逻辑 |

---

## 🗺️ 后续路线（Phase 4 冲刺）与 Backlog

> [`BUGS.md`](./BUGS.md) 中全部 4 项 P0 缺陷（`BUG-00 ~ BUG-03`，含旧 DeepSeek Key 吊销与 Cloudflare Worker 新 Key 部署）**均已完成清零并移出待办**。

- **当前 ~ `01/03`**：基于 `develop` 固定 APK 完成地图/通知/OCR 真机联合验收并合入 `main`，向 8–10 名同学发放校园试用包；
- **`01/03 ~ 01/10`**：真实校园 5~7 天试用与围墙/校门路线实走采样，汇总全部**分子/分母**真实指标，**`01/10` 冻结功能**；
- **`01/11 ~ 01/14`**：修复交付级问题、录制 3 分钟一镜到底实机演示视频、完稿全部初赛材料，于 **`2027-01-15 18:00`** 截止前提前提交。

### 📋 剩余待办清单（Backlog）
- [ ] **云端中转代理（Cloudflare Worker）真机网络连通性实测**（旧 Key 已吊销、新 Key 已部署，待验证校园网/流量连通性并记录部署版本与端侧回退表现）。
- [ ] **真机联合验收（`develop` → `main` 晋升前）**：完成跨日聊天截图 OCR 归时、QQ 截断/长公告/取件短信捕获与改期撤旧提醒、高德单校区首屏与围墙/校门实走核对（详见 [`docs/development-plan.md`](./docs/development-plan.md)）。
- [ ] **一键直达电商「待收货」快捷入口（淘宝 / 京东 / 拼多多 / 菜鸟）**（计划安排在 `01/10` 冻结前体验增强窗口）
  - **交互位置**：放在 Tab 1 购物与快递区顶部或快递卡片快捷区，提供紧凑快捷胶囊：`淘宝待收货`、`京东待收货`、`拼多多待收货`、`菜鸟`。
  - **合规实现与三层降级策略（零无障碍、纯标准 Android DeepLink）**：
    1. 在 `AndroidManifest.xml` 中补充 Android 11+ `<queries>` 包可见性声明（`com.taobao.taobao`、`com.jingdong.app.mall`、`com.xunmeng.pinduoduo`、`com.cainiao.wireless`）；
    2. **Layer 1（深链直达待收货）**：优先通过各 App 的订单/待收货 Scheme 拉起对应页面；
    3. **Layer 2（版本变更优雅降级）**：若深链在当前版本未命中，自动降级调用 `getLaunchIntentForPackage()` 拉起对应 App 首页；
    4. **Layer 3（未安装兜底）**：未安装该 App 时仅弹轻量提示，绝不崩溃。
- [ ] **8–10 人校园 5~7 天真实试用与围墙/校门路线实走采样**（按分子/分母汇总评测数据）。
- [ ] **后台地理围栏被动顺路提醒**（按既定节奏放在 `01/03` 校园试用包发出后再评估推进）。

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

### 2. 评分权重对比（决定每个阶段的发力重点）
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

## 📦 下载测试 APK（团队免配环境）

| 用途 | 下载入口 | Artifacts 名称开头 |
| :--- | :--- | :--- |
| 日常功能测试 | [`develop` 测试包](https://github.com/huahai29/GeoMind/actions/workflows/build-apk.yml?query=branch%3Adevelop) | `GeoMind-test-develop-` |
| 整体验收 | [`main` 验收包](https://github.com/huahai29/GeoMind/actions/workflows/build-apk.yml?query=branch%3Amain) | `GeoMind-acceptance-main-` |
| 单项功能测试 | 由开发人员在 [打包工作流](https://github.com/huahai29/GeoMind/actions/workflows/build-apk.yml) 中选择功能分支手动运行并分享链接 | `GeoMind-preview-` |

1. 每轮测试开始前，从对应入口打开目标分支当前提交的绿色 ✅ 成功运行，核对 Artifacts 名称开头；当前提交正在构建或失败时，等待构建成功后再开始测试。
2. 在运行摘要或页面底部的 **Artifacts** 下载 ZIP，解压后将 APK 拖入安卓模拟器，或发送到 Android 8.0+ 真机安装。
3. 团队在同一轮测试中使用同一个 Artifact 下载链接，提问题时附上该链接及 `build-info.json` 中的 `commit`。

> 产物命名包含用途、分支、Android 版本、短提交号、UTC 构建时间和运行编号；随包 `build-info.json` 记录完整 `commit`、`versionCode`、APK SHA-256 和签名指纹。分支流转规则：功能分支 → PR 合入 `develop`（日常测试）→ PR 合入 `main`（整体验收与发版标签）。

### 高德 Key 与统一调试签名
- GitHub Actions 构建摘要会输出 APK 包名、签名 SHA-1 与签名来源；遇到高德 `1008`，请在高德开放平台核对 **Android 平台 SDK** Key 的包名 `com.geomind.app` 与实际 APK 签名 SHA-1。
- 在仓库 Actions Secrets 中配置 `GEOMIND_DEBUG_KEYSTORE_BASE64`（标准调试别名 `androiddebugkey`、密码 `android` 的 keystore Base64）即可让云端构建长期保持同一 SHA-1；本地如需同签名构建，将环境变量 `GEOMIND_DEBUG_KEYSTORE` 指向同一份 keystore 文件。

---

## 🛠️ 本地源码构建与测试（可选）

1. 复制 [`local.properties.example`](./local.properties.example) 为 `local.properties` 配置本机 Android SDK 路径；如需构建带高德底图的 APK，复制 [`secrets.properties.example`](./secrets.properties.example) 为 `secrets.properties` 并填写 `AMAP_API_KEY`（`DEEPSEEK_API_KEY` 仅用于显式运行的本地 JVM 评测）。
2. 使用 **Android Studio（Ladybug / Jellyfish 及以上，JDK 17）** 打开本项目目录，Gradle Sync 完成后即可运行至 Android 8.0+ 真机或模拟器。
3. 常用命令行验证：
   - 全套离线 JVM 单元测试：`.\gradlew.bat :app:testDebugUnitTest`
   - 12 条真实 DeepSeek L2 样本联网评测：`.\gradlew.bat :app:testDebugUnitTest -DrunLiveDeepSeekEval=true`
   - Room 事务插桩回归测试（需连接真机/模拟器）：`.\gradlew.bat :app:connectedDebugAndroidTest`
   - 云端无状态中转 Worker 单测：`node --test cloud/notification-relay/worker.test.mjs`
