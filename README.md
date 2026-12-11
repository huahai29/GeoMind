# 知途（GeoMind）

> **懂你所记，知你所往**  
> 第二十届全国大学生软件创新大赛 · 赛题 2「AI 融入日常」参赛作品（单手机端 Android 原生应用）

详细架构设计、隐私脱敏协议与四阶段验收路线请见：[DESIGN.md](./DESIGN.md)  
团队协同开发、分支提交、密钥安全与代码规范请必读：[CONTRIBUTING.md](./CONTRIBUTING.md)

---

## 当前进度：Phase 1 初版（纯离线核心底座已落地）

- **Room 本地持久化（4 张核心表）**：`tasks`、`task_revisions`（变更审计历史）、`places`、`capture_logs`（隐私脱敏日志）。
- **事项清单 + 定时防漏闹钟**：支持手动新建、编辑完成、按截止时间调度提醒；**改期确认或完成后强制按 `alarmRequestCode` 彻底撤销旧闹钟**。
- **多源变更追踪与防错守卫**：
  - 逐条 Item 增量 Patch 提议（仅改消息明确提及字段，保留原有效要求）；
  - 新旧版本并排 Diff 对比 + 原文证据引用；
  - **时间戳单调保护（`STALE_SOURCE`）**：阻止翻出的旧截图/旧通知倒覆盖已确认的新安排。
- **全请求统一隐私脱敏网关（`PrivacyMasker`）**：候选初筛 + 全字段统一占位符脱敏（手机号/取件码/长编号）+ 临时编号映射 `T1..Tn`。
- **自选待办 + “下一站”本地离线顺路路线规划（`RouteDetourEngine`）**：自由勾选本次出门想办的待办并选择终点，纯本地计算最优办事顺序、总耗时、绕行分钟数与闭馆可行性，并内置演示模拟触发系统顺路合并通知卡。
- **隐私与感知控制中心**：支持透明查看脱敏日志、按 App 粒度开关白名单、跳转检查通知使用权与 Android 12+ 精确闹钟权限、一键清空本机数据。

## 后续路线
- **Phase 2**：接入 Google ML Kit 端侧离线 OCR（分享/选截屏识字）+ DeepSeek L2（`deepseek-chat`）真实群聊改期样本评测。
- **Phase 3**：接入高德 Android SDK（底图、校园选点、北斗/GNSS 融合定位与围栏）+ 真机通知栏监听白名单（QQ/学习通/短信）。
- **Phase 4**：10 人真机校园实测、真实指标统计与初赛交付。

## 获取最新测试 APK（队友免配环境，直接安装体验）

本项目已配置 **GitHub Actions 云端自动测试与打包**，每次推送至 `main` 分支后约 2~3 分钟会自动生成最新安装包，队友无需安装 Android Studio 或配置本地 SDK：

1. 打开仓库顶部菜单的 **[Actions](https://github.com/huahai29/GeoMind/actions)** 页面；
2. 点击最新一条状态为绿色 ✅ 的 **`Build GeoMind Debug APK`** 构建记录；
3. 滑动到页面底部的 **Artifacts** 区域，点击 **`GeoMind-debug-apk`** 下载压缩包；
4. 解压得到 `app-debug.apk` 后：
   - **电脑测试**：直接将 `app-debug.apk` **拖进安卓模拟器**窗口即可自动安装运行；
   - **真机测试**：发送到 Android 8.0+ 手机上点击安装即可体验。

## 本地源码运行方式（可选）
使用 **Android Studio (Ladybug / Jellyfish 及以上，JDK 17)** 打开本项目目录，等待 Gradle Sync 完成后即可编译运行至 Android 8.0+ 真机或模拟器，也可直接运行 `GeoMindCoreTest` 验证核心引擎单元测试。
