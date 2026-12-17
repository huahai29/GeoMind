# GeoMind（知途）代码架构与协作红线（AI & 团队通用）

本文件适用于本项目的所有开发者与 AI 编码代理（Antigravity、Codex、Cursor 等）。在修改代码、重构或提交 PR 前，请先遵守以下规范。

## 1. 分层架构与单向依赖

核心原则：**用户触发业务操作时，UI 通过 ViewModel 发起请求，ViewModel 协调 `domain/`（UseCase）或 `data/`（Repository）完成数据库写入与外部副作用。**

- `ui/`（页面、卡片、弹窗、系统启动器）：
  - 允许使用 Jetpack Compose、Navigation Compose 以及用于界面展示的数据模型/实体；
  - **严禁**直接导入或调用 `com.geomind.app.data.dao.*`、`GeoMindDatabase`，不要在 UI 中直接拼装数据库写入或网络请求。
- `viewmodel/`（按功能拆分的 Feature ViewModel）：
  - 负责界面状态、用户意图编排与状态暴露；
  - **严禁**直接导入或调用 `com.geomind.app.data.dao.*`、`GeoMindDatabase`；写事务必须下沉到 `data/*Repository.kt` 或 `domain/*UseCase.kt`。
- `data/` 与 `domain/`：
  - `data/TaskRepository.kt`、`data/DraftRepository.kt` 统一承载持久化读写；
  - `domain/ConfirmProposalUseCase.kt`、`domain/ParseImportUseCase.kt` 统一承载原子事务与业务用例；
  - Room、OkHttp、高德 SDK 的调用与写事务归属在代码审查中持续保持边界清晰。

> **CI 自动门禁范围（第一版）**：GitHub Actions 会对 `app/src/main/java/com/geomind/app/ui/` 与 `viewmodel/` 全量强制拦截 `data.dao` 与 `GeoMindDatabase` 引用；其余跨层依赖（如 OkHttp、高德 SDK、写事务归属）按本文件在 Code Review 中把关。

## 2. 单文件行数与拆分标准

- **日常目标**：`app/src/main/` 下的单个 Kotlin 文件控制在 **400 行以内**；
- **CI 硬红线（500 行）**：对于本次 PR 新增或修改的 `app/src/main/**/*.kt` 文件，只要满足 **`改后行数 > 500` 且 `改后行数 > PR 基准行数`**，CI 直接失败：
  - 新建文件基准为 `0` 行（新建 510 行 → 失败）；
  - 已有文件从 `490` 涨到 `510` → 失败；
  - 历史大文件从 `800` 涨到 `801` → 失败；
  - 历史大文件从 `800` 缩到 `750` → 通过（允许修 Bug 并逐步拆小）；
  - 改名文件沿用原路径在基准提交中的行数。
- 新页面放 `ui/*Screen.kt`，新弹窗放 `ui/*Dialog.kt`，公共控件放 `ui/CommonControls.kt`，不要再把大段代码塞回 `GeoMindApp.kt`。

## 3. 状态归属、解析分域与并发锁序

- **`ActivitySession` 封口**：`viewmodel/ActivitySession.kt` 仅存放真正需要跨页面共享的会话级状态与协调器；单页面私有状态留在各自的 Feature ViewModel 中。
- **解析规则按领域分家**：快递规则进 `engine/DeliveryParser.kt`，账单规则进 `engine/BillParser.kt`，校园事件进 `engine/CampusEventParser.kt`，`LocalTaskParser.kt` 仅保留分发、分段与候选复核。
- **并发锁序铁律**：严格遵循 `domain/OperationLocks.kt` 的 `imports → writes` 顺序，严禁在持有 `writes` 锁时反向申请 `imports` 锁。

## 4. 隐私与产品底线

- **纯单机本地优先**：不引入云端账号体系或跨设备同步；
- **未授权对话零读正文**：未在白名单授权的聊天会话绝不读取正文、绝不外发网络；
- **闹钟默认不打扰**：新建事项默认不自动设闹钟（`remindAtMillis = null`），仅用户主动设置后注册定时提醒；
- **严禁提交明文密钥**：`AMAP_API_KEY`、`DEEPSEEK_API_KEY`、签名证书口令与个人参赛申报材料绝不入库。

## 5. 分支与小 PR 习惯

- **主要开发分支为 `refactor/architecture`**。日常功能、修复和文档均从最新的 `origin/refactor/architecture` 创建任务分支，PR 的 `base` 选 `refactor/architecture`。
- `develop` 冻结保留为重构前的历史基线。版本晋升由 `refactor/architecture` 提向 `main`。
- **小 PR 标准**：围绕单一清晰目标，能够独立审查与回滚；功能开发、Bug 修复与纯重构尽量分开提交；
- 本地可运行 `node .github/scripts/check-architecture.mjs --base origin/refactor/architecture` 预先自检架构规则。
