# 知途（GeoMind）团队协同开发约束文档

> 本规范面向 **《知途 / GeoMind》** 全体开发成员（含 AI 辅助编程协作），旨在保障 **2027-01-15 区域初赛** 及后续复赛/决赛的代码质量、版本可追溯性、隐私合规与零冲突协同。

领任务和提交 PR 前，查看[团队开发规划](./docs/development-plan.md)中的优先级、目标分支和验收要求。

---

## 一、 协同总原则与产品红线（写代码前必看）

1. **设计先行，拒绝盲目开工**：新增功能、修改数据库表或变更 JSON 协议前，必须先同步更新 [DESIGN.md](./DESIGN.md)，团队对齐后再写代码。
2. **阶段性推进，不按人头死分工**：大家按 `Phase 1 → Phase 4` 的阶段验收标准共同认领任务卡片（可结合 GitHub Issues），每阶段验收达标后再进下一阶段。
3. **坚守 4 条项目红线**：
   - **纯单手机端 Android 原生**：不做多设备协同，不做注册登录与云端同步后端；
   - **100% 真实大学生高频场景**：仅聚焦调课/换教室、体测/面试/班会变更、快递取件/换柜/超时收费、作业延期/补材料与账单防反薅，严禁杜撰虚假场景；
   - **绝不滥用大模型**：高频固定格式走 L1 本地正则，顺路路线排序走本地离线算法；DeepSeek L2 仅负责复杂语义理解、一图拆多事与跨源变更追踪；
   - **数据诚实与隐私至上**：外发 DeepSeek 前必须经过 `PrivacyMasker` 全请求统一脱敏，所有估算数据（如无步行路网时的估算耗时）必须在界面诚实标注。

---

## 二、 密钥与隐私安全铁律（公开仓库最高红线！）

> ⚠️ **本仓库为 GitHub Public 公开仓库，任何 API Key 一旦提交到 Git 历史中，几秒内就会被全网爬虫盗刷！**

1. **严禁硬编码密钥**：绝对禁止在任何 `.kt`、`AndroidManifest.xml`、`build.gradle.kts` 或文档中直接写入：
   - DeepSeek API Key
   - 高德地图 Android SDK Key
   - 签名证书 `.jks` / `.keystore` 及密码
2. **本机配置使用 `secrets.properties`**：
   - 参考 [secrets.properties.example](./secrets.properties.example)。模型凭据仅供本地 JVM 评测使用，Gradle 应用构建只读取高德 Android SDK 配置。
   - 若不慎将密钥推上远程，必须**立即去平台吊销作废旧 Key**，不要心存侥幸只靠新 commit 删除。
3. **严禁提交真实隐私样本**：上传测试截屏或测试日志前，必须打码或替换为脱敏样例（不得含真实同学手机号、学号、真实聊天隐私）。

---

## 三、 Git 分支与提交规范（保障开发过程可追溯）

### 1. 分支约定
- `develop` 用于集成和日常功能测试，`main` 用于整体验收和正式版本。
- 开始新任务时，先获取最新的 `origin/develop`，再从它创建短期分支。检查通过后将 PR 提交到 `develop`：
  - `feat/<简短英文名>`：新功能（如 `feat/mlkit-chinese-ocr`、`feat/deepseek-l2-patch`）
  - `fix/<简短英文名>`：缺陷修复（如 `fix/alarm-stale-check`）
  - `docs/<简短英文名>`：文档与比赛材料（如 `docs/design-v2.2`）
- 同一轮日常测试使用同一个 `develop` APK 下载链接。测试通过后由 `develop` 向 `main` 提交 PR，完成整体验收后在对应的 `main` 提交上打版本标签。测试入口与流程见[开发规划](./docs/development-plan.md#本轮测试与验收)。
- `main` 上已验证的紧急修复应同步回 `develop`。短期分支的改动被合入并验证后，可以结束该分支的开发。

### 2. Commit Message 规范（Conventional Commits）
格式：`<type>: <简洁清晰的变动描述>`

| 前缀 | 含义 | 示例 |
| :--- | :--- | :--- |
| `feat:` | 新增功能 | `feat: add Google ML Kit Chinese offline OCR pipeline` |
| `fix:` | 修复 Bug | `fix: verify task version in DB before firing alarm` |
| `refactor:` | 重构（不改外部行为） | `refactor: split notification 4-field text extractor` |
| `test:` | 补充/修改单元测试 | `test: add stale screenshot guard and replace code cases` |
| `docs:` | 文档更新 | `docs: update DESIGN.md with app-group filtering` |
| `ci:` | 构建/CI 流程 | `ci: cache Gradle dependencies in build-apk workflow` |

❌ **禁止出现**：`update`、`111`、`修了个bug`、`提交代码` 等无意义提交记录。

---

## 四、 架构分层与 Kotlin / Compose 代码规范

为保持代码整洁并通过复赛 **AI 辅助代码评测**，必须严格遵守包职责边界：

```text
com.geomind.app
├── data/          # Room 实体、DAO、Database（严禁混入 UI 或网络逻辑）
├── engine/        # 纯 Kotlin 核心算法（脱敏、解析、顺路排序）
│                  # ★ 硬性要求：严禁 import android.*，保证纯 JVM 单元测试可直接运行
├── service/       # Android 系统能力（闹钟调度、通知监听、定位围栏、OCR 服务）
├── network/       # （Phase 2 新增）DeepSeek L2 强 Schema API 客户端
├── viewmodel/     # 状态管理与业务编排（单向数据流 StateFlow）
└── ui/            # Jetpack Compose 声明式界面（只负责展示与事件回调，不直接查数据库）
```

### 编码硬性检查项
1. **单文件与函数克制**：单个函数尽量不超过 60 行；业务拆分清晰，避免写出 500 行以上难以维护的“上帝类”。
2. **注释说明“为什么”而非“做什么”**：关键防错逻辑（如改期撤旧闹钟、防旧截图倒覆盖、隐私脱敏映射、验证码隔离）必须写明设计意图。
3. **绝不静默吞异常**：网络超时、OCR 失败、权限未授均须做平滑降级与清晰的用户提示，禁止写空的 `catch (e: Exception) {}`。
4. **隐私与合规边界**：严禁引入 `AccessibilityService`（无障碍扫屏）；通知监听必须先校白名单和验证码关键词，未勾选 App 第一行直接 `return`。

---

## 五、 测试、CI 门禁与验收准入规范

1. **CI 绿灯准入**：推送到 `develop` 或 `main` 后，检查 [Build GeoMind Debug APK](https://github.com/huahai29/GeoMind/actions/workflows/build-apk.yml) 中对应提交的构建结果。构建失败时由提交者优先在 30 分钟内修复，成功后再分发本轮 APK。
2. **核心引擎必配单测**：凡修改 `engine/` 下的脱敏、解析、变更 Patch、顺路排序逻辑，必须在 `app/src/test/` 同步补充或更新对应单元测试。
3. **诚实记录评测数据**：真机测试与 Phase 4 校园实测时，所有指标一律同时记录 **分子 / 分母**（如错合并数/总合并提议数、旧闹钟误响数/总改期次数、收到通知数/拿到完整正文数），严禁虚报或篡改数据。

---

## 六、 AI 辅助编程协作规范（紧扣附件 7 要求）

大赛鼓励充分使用 AI 编程并要求提交 **AI 辅助编程交互轨迹**：
1. **人审代码原则**：AI 生成的代码在提交前，提交者必须通读核心逻辑并在模拟器或真机上实测验证，确认无多余依赖、无虚构 API、无安全漏洞。
2. **保留关键交互轨迹**：在完成核心模块（如 Phase 1 底座、Phase 2 OCR+DeepSeek、Phase 3 高德+通知监听）时，按大赛附件 7《常见 Agent 轨迹导出方法》及时归档关键开发会话记录，避免赛前临时补找。
3. **小步快跑、频繁提交**：每次让 AI 完成一个独立小模块并验证通过后就做一次语义清晰的 `git commit`，不要把 3 天的改动堆成一个巨型 commit。

---

## 七、 初赛冲刺关键时间锁点（倒排至 2027-01-15）

| 截止日期 | 阶段目标 | 冻结/验收要求 |
| :--- | :--- | :--- |
| **Phase 1（已完成）** | 纯离线底座 + CI 自动打包 APK | 单元测试全绿、模拟器实测 Diff 确认与顺路排序跑通 |
| **Phase 2（目标 12-20 前）** | 手工样本调通 DeepSeek L2 + 接入 ML Kit 中文离线 OCR | 验证全请求脱敏日志、单条混合操作、取件码替换、时间不明守卫 |
| **Phase 3（目标 12-28 前）** | 高德地图底图与选点 + QQ/短信四字段通知监听 + App 粒度隐私白名单 | 校园实走 1 条带围墙路线核对耗时；记录各机型通知完整捕获率 |
| **2027-01-03** | **发放校园试用包** | 邀请 8~10 名同学真机试用 5~7 天，收集真实反馈与分子/分母指标 |
| **2027-01-10** | **功能冻结（Feature Freeze）** | 停止加新功能，仅允许修 Bug、调优文案与 UI 细节 |
| **2027-01-14** | **初赛全套材料提前定稿提交** | 完成 3 分钟实机演示视频、计划书、创新分析、技术/测试文档与 AI 轨迹 |
