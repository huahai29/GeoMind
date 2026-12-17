# 参与知途开发

[本地运行](./README.md#从源码运行) · [系统设计](./DESIGN.md) · [本轮任务与验收](./docs/development-plan.md) · [PR 模板](./.github/pull_request_template.md)

## 开始一项改动

1. 在[团队开发规划](./docs/development-plan.md)确认要解决的场景和验收条件。任务可以来自团队沟通或 Issue。有对应 Issue 时在 PR 附编号。
2. 从最新 `origin/refactor/architecture` 建短期分支。新增功能、调整数据库表或变更 JSON 协议前，先在设计文档说明影响，和团队对齐后开发。
3. 一次 PR 聚焦一个问题。每个能独立验证的改动单独提交，提交说明写清用户可见行为或具体工程变化。

```shell
git fetch origin refactor/architecture
git switch -c fix/reminder-version origin/refactor/architecture
```

| 改动 | 分支示例 | 提交示例 |
| --- | --- | --- |
| 新功能 | `feat/share-import` | `feat: 恢复未确认的分享草稿` |
| 缺陷修复 | `fix/reminder-version` | `fix: 投递前复核事项版本` |
| 文档 | `docs/route-checks` | `docs: 补充校园路线实走步骤` |

提交前缀按用途选用 `feat:`、`fix:`、`refactor:`、`test:`、`docs:` 或 `ci:`。日常 PR 目标为 `refactor/architecture`。版本晋升、紧急修复和分支清理按[分支与 PR](./docs/development-plan.md#分支与-pr)执行。

## 代码放在哪里

入口目录为 [app/src/main/java/com/geomind/app](./app/src/main/java/com/geomind/app/)。

| 目录 | 现有职责 | 变更时重点检查 |
| --- | --- | --- |
| `data/` | Room 实体、DAO、事务与数据库迁移 | 旧版本数据、唯一约束、失败回滚和操作回执 |
| `engine/` | 本地解析、脱敏、模型请求协议、截图处理和路线计算 | 让新增算法逻辑保持可独立 JVM 测试，隔离依赖 Android 的输入输出 |
| `service/` | 通知监听、分享恢复、代理连接、定位、路网和闹钟调度 | 权限撤回、进程重建、超时、取消和迟到回调 |
| `domain/` | 授权解析、确认及并发顺序 | 提议提交与回执、消费必须保持原子性，清空数据先取导入锁 |
| `di/` | Hilt 依赖配置 | 核对组件作用域，避免重复创建会话和收件箱观察者 |
| `viewmodel/` | 汇总状态、编排输入与确认、协调路线刷新 | 过期提议、重复确认、用户切换输入 |
| `ui/` | Compose 页面、地图卡片、授权与核对弹窗 | 通过状态和事件更新界面，避免直接访问数据库或在重组时重复发请求 |
| [cloud/](./cloud/README.md) | 仓库内的中转实现及其测试 | 核对实际部署目标、请求范围和服务端配置 |

尽量让函数围绕一个职责，超过 60 行时考虑提取可测逻辑，超过 500 行的文件优先检查职责是否混杂。注释解释影响正确性的约束，例如为何保留旧来源时间、何时清除旧坐标。超时、图片无法读取和权限不足要给出可恢复的处理路径，保留协程取消语义。

## 数据与权限

- 产品以 Android 单机清单为基础。固定格式优先本地解析，已有事项关联和路线排序由本机完成。演示输入、模拟起点和估算结果要明确标识。
- 通知读取遵循用户选择的应用和会话范围，过滤验证码及无效正文，禁止使用无障碍服务扫屏。改变采集范围时，同时检查授权前、撤权后以及结果返回前撤权三种情况。
- 送往模型的片段先经 `PrivacyMasker` 处理。用模拟请求验证最终序列化结果，确保 `candidate_tasks` 为空，原图、真实任务 ID 和待办列表留在本机。
- 按 [local.properties.example](./local.properties.example) 配置 SDK，按 [secrets.properties.example](./secrets.properties.example) 配置本机参数。高德 Android Key 用于构建，模型密钥只给显式 JVM 评测使用。服务器配置见[中转说明](./cloud/README.md)。
- 真实凭据、签名文件、口令和填写了个人信息的参赛材料留在受控位置。提交前检查暂存差异、日志、截图及 AI 会话导出。凭据误提交时立即吊销并轮换，核对受影响的构建与使用记录。

## 如何选择验证项

| 改动范围 | 本地或设备验证 | PR 中记录 |
| --- | --- | --- |
| 纯文档 | `git diff --check`，核对相对链接、示例和图表 | 对照的实现或附件、实际检查结果 |
| 解析、脱敏、变更或路线算法 | 同步新增或更新对应的 [JVM 测试](./app/src/test/java/com/geomind/app/)，运行 `.\gradlew.bat :app:testDebugUnitTest` | 输入、预期动作、目标和字段差异 |
| Room 与持久化 | 运行 [Android 插桩测试](./app/src/androidTest/java/com/geomind/app/TaskRevisionTransactionTest.kt)，覆盖迁移、失败和重复写入 | 设备架构、系统版本、通过及跳过数 |
| UI、通知、定位与提醒 | 按[验收计划](./docs/development-plan.md)用模拟器或真机复现，并覆盖异常路径 | 设备、版本、权限、操作步骤及脱敏证据 |
| 中转 | `node --test cloud/notification-relay/worker.test.mjs`，涉及实际部署时补充端侧联调 | 测试实现、部署版本和回退结果 |

[构建工作流](./.github/workflows/build-apk.yml)对进入 `refactor/architecture`、`develop` 或 `main` 的应用 PR 运行 Worker、JVM、Debug 构建、Lint、未签名 Release 构建及模拟器回归。仅修改 Markdown 或 `docs/` 时，PR 工作流按路径规则跳过。推送至上述分支后，检查对应提交的打包结果。同轮测试使用同一个成功产物。若构建失败，提交者优先排查，目标在 30 分钟内修复。

## 提交评审

按 [PR 模板](./.github/pull_request_template.md)写清改动、验收条件、实际测试结果和未验证项。指标写分子和分母，参照[评测说明](./docs/evaluation.md)。请队友复核代码和验证记录后合入。

提交者负责逐段审阅 AI 辅助生成的核心逻辑，核对依赖、API 和数据处理，按改动类型完成设备或本地验证。完成关键模块时保留需求、方案取舍、验证和修正记录，按[赛事模板与导出指南](./docs/contest/README.md#提交材料)整理脱敏材料。
