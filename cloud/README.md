# 云端语义增强与中转服务

[项目首页](../README.md) · [解析流程](../DESIGN.md#端云解析与授权) · [模型评测](../docs/evaluation.md)

知途先在手机上解析文字。用户开启「AI 云端语义增强（脱敏）」后，符合条件的白名单通知片段可以请求语义补充。粘贴和截图识字结果使用独立授权。清单、已有待办匹配和路线排序在手机上完成。

## 三种调用路径

| 路径 | 地址与凭据 | 模型与核验依据 |
| --- | --- | --- |
| Android 团队中转 | [构建配置](../app/build.gradle.kts)中的 `NOTIFICATION_RELAY_URL` 指向阿里云函数计算。客户端请求临时令牌 | 客户端默认请求 DeepSeek Flash（`deepseek-flash`）。团队提供的阿里云控制台函数代码在转发时指定同一模型。实际执行版本以部署记录为准 |
| 仓库中的 Cloudflare 实现 | [Worker](./notification-relay/worker.mjs) 与 [Wrangler 配置](./notification-relay/wrangler.jsonc)，支持短期令牌及可选的兼容令牌 | Worker 组装上游请求时指定 `deepseek-flash`。本地测试覆盖此实现 |
| JVM 专项评测 | [评测脚本](../app/src/test/java/com/geomind/app/Phase2ALiveEvaluationTest.kt)读取本机 `secrets.properties`，直接调用模型 | `DEEPSEEK_MODEL` 默认值为 `deepseek-flash`，可显式覆盖。需显式启用并提供个人评测凭据 |

团队中转不可用时，应用回到本地结果。应用不会自动切到另一家服务。已有自定义代理配置的用户可以在「代理诊断与管理」中更新配置或恢复团队中转。

## 客户端如何发送一次请求

1. 开启团队中转时，客户端向同一主机的 `POST /v1/device-token` 申请令牌。令牌响应上限 4 KiB，客户端接受 60–3,600 秒的有效期，内存缓存提前 30 秒刷新。收到 401 后使对应令牌失效。
2. 解析器向 `POST /chat/completions` 发送带 Bearer 令牌的请求。系统消息包含输出约定，用户消息包含下方 JSON。示例时间未知，内容为虚构的校园通知。
3. 手机检查响应结构、原文依据和当前授权，再在本机匹配已有事项。授权已撤回时丢弃迟到结果。关闭云端增强会关闭活动连接并清除该功能配置。

```json
{
  "source_app": "CAMPUS_APP",
  "message_time": null,
  "masked_text": "明天下午大学物理改到二教108，时间不变。",
  "candidate_tasks": []
}
```

`source_app` 取值为 `SOCIAL_GROUP`、`DELIVERY_SMS`、`CAMPUS_APP`、`BILL_APP` 或 `IMPORTED`。客户端用规则遮盖手机号、取件码和长编号等内容，自动脱敏存在遗漏可能。截图原图、数据库任务列表与真实事项 ID 不随该请求上传。位置和路线坐标由高德服务单独处理。

| 客户端约束 | 实现 |
| --- | --- |
| 输入筛选 | 本地已处理的引用、私密上下文和短片段会被排除。最多 8 段、合计 2,400 字符 |
| 传输边界 | 团队令牌请求超时配置 4 秒，代理解析超时配置 8 秒。解析请求体最多 32 KiB、响应体最多 128 KiB、最多 12 个结果项 |
| 自定义代理 | 完整 HTTPS 地址，不接受 URL 内的账号、密码、查询参数、片段或直接指向 DeepSeek 的域名。自定义令牌通过 Android Keystore 加密后保存 |

[授权与连接](../app/src/main/java/com/geomind/app/service/NotificationCloudSettings.kt) · [令牌生命周期](../app/src/main/java/com/geomind/app/service/ManagedRelayToken.kt) · [请求构造与响应检查](../app/src/main/java/com/geomind/app/engine/DeepSeekL2Parser.kt)

## 维护 Cloudflare Worker

在 [notification-relay](./notification-relay/) 中，`worker.mjs` 处理请求，`relay-budget.mjs` 通过 Durable Object 保存会话摘要、过期时间和每日计数。部署此实现时使用服务端密钥配置 `DEEPSEEK_API_KEY`。仅兼容旧令牌时需要 `GEOMIND_RELAY_TOKEN`。模型凭据和代理令牌都不应写入仓库或 APK。

| 配置或请求 | 仓库实现的行为 |
| --- | --- |
| `RELAY_BUDGET` | 绑定 `RelayBudget` 并应用 SQLite 类迁移。全局每日注册上限 800、完成请求额度 120，短期令牌有效期 1,800 秒 |
| `RELAY_RATE_LIMIT` | 按路由类别及来源网络区分，配置为 60 秒 20 次 |
| `GET /health` | 核对密钥与绑定是否就绪，返回 200 或 503。还需单独验证上游调用 |
| `POST /chat/completions` | 检查请求类型、消息结构与空候选数组，调用上游时设 7 秒超时 |
| 异常处理 | 401 核对令牌，429 核对限流及每日额度，503 检查绑定，502 检查上游响应。客户端回退时仍须核对本地待办 |

在仓库根目录使用与 CI 一致的 Node.js 24 运行以下命令。测试模拟上游服务，覆盖过期令牌、跨网络并发共享额度及拒绝非空候选列表。

```shell
node --test cloud/notification-relay/worker.test.mjs
```

[额度实现](./notification-relay/relay-budget.mjs) · [测试源码](./notification-relay/worker.test.mjs)

## 真机联调记录

同一 APK 分别使用校园网和移动网络。以合成通知验证本地可解析、需要语义补充、断网和请求途中撤权四种情形。另用粘贴或截图输入核对独立授权。记录 APK 提交号、中转部署版本、网络类型、授权范围、状态码、耗时和最终采用的结果。排查时仅分享脱敏记录，移除令牌、聊天原文与定位坐标。
