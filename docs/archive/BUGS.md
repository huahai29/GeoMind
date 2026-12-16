# 知途（GeoMind）缺陷修复记录（归档）

> 归档快照取自 [develop 9b1c3e9](https://github.com/huahai29/GeoMind/tree/9b1c3e9)。BUG-00 至 BUG-03 均已标记修复。下文保留当时的验收勾选状态和中转部署记录，后续回归安排见[团队开发规划](../development-plan.md)。

[返回项目首页](../../README.md) · [历史代码复查](./code-review-181.md)

## 缺陷与验收记录

### - [x] BUG-01（Phase 1 · 数据一致性）：`confirmProposal()` 使用旧快照计算更新，批量提议会覆盖新版本
- **修复**（`f5d5dd7`）：在 Room 事务中重读事项，冲突时刷新差异并要求再次确认，来源较旧时拦截更新。事项及历史提交后再同步闹钟。`GeoMindCoreTest` 覆盖 V1 → V2 → V3，`TaskRevisionTransactionTest` 注入历史写入失败，回滚测试待 Android 设备执行。
- **严重程度**：P0（高危数据覆盖）
- **问题定位**：`app/src/main/java/com/geomind/app/viewmodel/GeoMindViewModel.kt`（`confirmProposal`）
- **复现路径**：
  1. 同一批截屏对同一门课（如《大物实验课》）同时生成 2 条 `UPDATE` 提议（提议 A 改教室，提议 B 改时间）；
  2. 解析时两条提议均缓存了同一个 `v1` 的 `targetTask` 快照；
  3. 用户先确认提议 A（数据库升至 `v2`，教室已改为新楼），再确认提议 B 时，系统仍基于旧 `v1` 快照计算更新，导致**新教室被覆盖回旧值**；
  4. 此外，当前 `taskDao.update()` 与 `revisionDao.insert()` 分两次独立写入，缺少事务原子性保障。
- **修复方案**：
  1. 在 `confirmProposal()` 执行更新前，**按 `taskId` 重新从 Room 查询最新 `TaskEntity`**；
  2. 核对最新 `version` 和 `sourceTimestampMillis`：若版本已变化（`latest.version != snapshot.version`），停止直接写入，基于最新记录刷新 Diff 提议并交用户重新确认；若新消息时间早于最新 `sourceTimestampMillis`，直接转为 `STALE_SOURCE` 拦截；
  3. 将 `taskDao.update()` 与 `revisionDao.insert()` 放进同一个 **Room `@Transaction` / `withTransaction`** 原子事务，**仅在数据库事务提交成功后**再执行「撤销旧闹钟 → 挂新闹钟」。
- **验收标准**：
  - [ ] 单元测试覆盖：同一事项连续两条提议（先改教室再改时间），确认后新教室与新时间同时保留，版本号连续递增至 `v3`；
  - [ ] 事务失败时不误撤旧闹钟，不出现“主表已改但变更历史缺失”的半成品状态。

---

### - [x] BUG-02（Phase 2 · 时间归属错误）：OCR 整图共用最后一个时间条 & 分享文本误将导入时间当消息时间
- **修复**（`f5d5dd7`）：OCR 按聊天时间条分段，粘贴和分享采用未知发送时间。通知仅使用能够归属到正文的消息时间。`ScreenshotOcrProcessorTest` 和 `GeoMindCoreTest` 覆盖分段、跨年、时间待核对与地点保留。
- **严重程度**：P0（高危日期算错）
- **问题定位**：
  - `app/src/main/java/com/geomind/app/engine/ScreenshotOcrEngine.kt`（`OcrChatTextProcessor.cleanAndExtract`）
  - `app/src/main/java/com/geomind/app/viewmodel/GeoMindViewModel.kt`（`analyzeIncomingText` 文本导入入口）
- **问题根因**：
  1. 一张聊天截屏里可能同时包含“昨天”和“今天”两段聊天记录，当前 OCR 逻辑取整张图里**最后一个识别到的时间条**作为整图唯一时间戳，导致前一段里的“明天”被错算晚一天；
  2. 系统分享纯文本或手动粘贴旧公告时，若未提供真实消息发送时间，当前默认取 `System.currentTimeMillis()`（导入时间），导致相对日期算错且可能绕过防旧消息倒覆盖保护（`STALE_SOURCE`）。
- **修复方案**：
  1. 升级 `OcrChatTextProcessor` 为 **按时间条分段输出 `List<OcrMessageSegment>`**：每遇到一个聊天时间条即切分新段，每段独立携带自己的 `extractedTimestampMillis`（段首无明确日期时间条则置为 `null` / `UNKNOWN`）；
  2. 统一所有无显式发送时间的入口（粘贴文本、系统分享纯文本、无时间条截屏段）：**默认 `messageTimestampMillis = null`**，绝不拿当前导入时间冒充原消息发送时间；相对日期或无法判先后时高亮交由用户核对。
- **验收标准**：
  - [ ] 单元测试覆盖：同张截屏含 `12月10日 20:00` 与 `12月11日 09:00` 两段聊天，前一段“明天”解析为 `12月11日`，后一段“明天”解析为 `12月12日`；
  - [ ] 粘贴无日期旧公告时，`messageTimestampMillis` 为 `null`，不会把导入时间写入 `sourceTimestampMillis` 覆盖已确认新安排。

---

### - [x] BUG-03（Phase 2 · 隐私面与密钥安全）：DeepSeek 外发范围偏宽 & 试用包直接内嵌真实 API Key
- **修复与闭环**（`f5d5dd7` + Cloudflare Worker 部署与旧 Key 吊销）：
  1. Debug、Release 和 CI 的应用构建均已彻底移除 `DEEPSEEK_API_KEY` 明文注入，`BuildConfig` 零明文密钥；
  2. `DeepSeekL2ContractTest` 覆盖请求体拦截断言（外发报文仅含脱敏占位符与粗粒度来源分类，0 泄露真实群名、手机号、取件码）；
  3. 历史测试包 `0.2.1-phase2b` 内置的旧 DeepSeek Key 已在 DeepSeek 开放平台删除吊销，新 Key 已安全部署至 Cloudflare Worker 无状态中转代理（`cloud/notification-relay/`）；真机网络连通性与端侧回退结果将在联合验收中单独记录。
- **严重程度**：P0（隐私合规与密钥防盗刷）
- **问题定位**：
  - `app/src/main/java/com/geomind/app/engine/DeepSeekL2Parser.kt`（请求体构造）
  - `app/build.gradle.kts`（`buildConfigField("String", "DEEPSEEK_API_KEY", ...)`）
- **问题根因**：
  1. 外发 DeepSeek 请求时把全量 `known_places` 地点列表和原始 `source_app`（可能含群名，如“QQ · 软件2301通知群”）原样发给了云端；
  2. 配置真实 `DEEPSEEK_API_KEY` 后，Gradle 直接将其编译进 APK 的 `BuildConfig`，发给同学试用或上架商店后极易被反编译提取盗刷。
- **修复方案**：
  1. **地点优先本地匹配**：不把全量常用地点清单原样发往云端；仅在需要云端消歧时，在本地初筛少量相关候选地点并纳入 `PrivacyMasker` 统一脱敏；
  2. **来源仅传粗粒度类别**：外发请求中的 `source_app` 仅传脱敏后的来源类别（如 `SOCIAL_GROUP` / `DELIVERY_SMS` / `CAMPUS_APP`），绝不外发真实群名称或好友备注；
  3. **试用包 / 发布版密钥上移服务端**：发给同学试用的带云端解析 APK 统一通过轻量云函数（中转代理 + 限流鉴权）访问 DeepSeek，真实 API Key 严格留在服务端环境变量，客户端 APK 中彻底移除明文 Key。
- **验收标准**：
  - [x] `MockWebServer` 请求体拦截单测断言：外发 JSON 中 **0 出现** 真实群名、未命中的全量私密地点（如具体宿舍号）、手机号与取件码；
  - [x] 试用包构建配置检查（`BuildConfig`）：不包含任何真实 `sk-...` DeepSeek API Key，且历史测试包旧 Key 已吊销。

---

## 已修复归档（Completed）

- [x] **BUG-00（Phase 2B · 模拟器选图无响应与批量 OCR 闪退）**：将依赖 Google Photo Picker 的 `PickMultipleVisualMedia` 替换为全机型通用的 `GetMultipleContents("image/*")` + `OpenMultipleDocuments` 双兜底，并在 `ScreenshotOcrEngine` 加入长边 ≤ 1920px 降采样解码、及时回收 Bitmap 与全链路 `Throwable` 异常兜底（修复提交：`aece168`、`8f1efeb`、`156eb87`）。
