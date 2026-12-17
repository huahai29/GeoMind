<!-- 先检查 GitHub 的 base。日常功能、修复、文档选 refactor/architecture。版本晋升由 refactor/architecture 提交到 main。main 紧急修复按规划处理。 -->

## 任务与改动

- 关联 Issue（如有）
- 本次改动和完成标准
- 对现有功能、数据或配置的影响（如涉及）

## 验证结果

<!-- 填实际执行的命令或复现步骤、结果和待验证项。UI、通知、定位改动补充设备与系统版本。纯文档可填写链接和内容核对结果。 -->

- 本地检查或真机测试
- GitHub Actions 或 APK 链接（如适用）
- 待验证项或已知限制

## 提交前确认

- [ ] 目标分支正确，本次 PR 围绕单一目标，便于独立审查和回滚。
- [ ] 未越层调用（UI 通过 ViewModel 发起业务操作，写事务由 Repository / UseCase 落库，未在 `ui/` 或 `viewmodel/` 直接引用 DAO 或 `GeoMindDatabase`）。
- [ ] 未新增或继续扩大超过 500 行的 Kotlin 文件，页面私有状态留在 Feature ViewModel。
- [ ] 已填写验收条件和实际验证结果，截图与日志已脱敏。
- [ ] 如果这是版本晋升 PR，已附本轮 `refactor/architecture` 测试 APK、结果和遗留问题。

[查看团队开发规划](https://github.com/huahai29/GeoMind/blob/refactor/architecture/docs/development-plan.md) · [查看架构红线 AGENTS.md](https://github.com/huahai29/GeoMind/blob/refactor/architecture/AGENTS.md)
