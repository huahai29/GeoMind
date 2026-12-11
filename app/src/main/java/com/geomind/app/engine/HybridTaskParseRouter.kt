package com.geomind.app.engine

import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskEntity

data class HybridParseResult(
    val proposals: List<ParsedProposalItem>,
    val routeLayer: String,
    val fallbackReason: String? = null
)

/**
 * 端云分层解析路由器（反“AI 套壳”核心架构）：
 * - L1 优先（0ms 纯本地离线）：单句标准新取件码短信 / 标准自动续费预警，且不涉及多事项拆分或已有事项变更消歧；
 * - L2 语义解析（全请求脱敏 DeepSeek）：多子句通知、口语群聊、调课/换教室/换柜变更、相似课程消歧、L1 未命中；
 * - 离线/异常兜底：未配置 API Key 或网络失败时，无感降级回 L1 本地结果。
 */
class HybridTaskParseRouter(
    private val localParser: LocalTaskParser = LocalTaskParser(),
    private val l2Parser: DeepSeekL2Parser? = null
) {

    fun parse(
        rawText: String,
        sourceApp: String,
        messageTimestampMillis: Long?,
        activeTasks: List<TaskEntity>,
        knownPlaces: List<PlaceEntity>
    ): HybridParseResult {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) {
            return HybridParseResult(emptyList(), ROUTE_LAYER_L1)
        }

        val localProposals = localParser.parse(
            rawText = trimmed,
            sourceApp = sourceApp,
            messageTimestampMillis = messageTimestampMillis,
            activeTasks = activeTasks,
            knownPlaces = knownPlaces
        )

        // 简单固定格式且无多事项/无变更消歧时，直接 0ms L1 离线直出，绝不滥用大模型
        if (shouldStayOnL1(trimmed, localProposals)) {
            return HybridParseResult(localProposals, ROUTE_LAYER_L1)
        }

        // 复杂口语/多事项/疑似变更 -> 尝试走全请求脱敏 L2 DeepSeek
        if (l2Parser != null) {
            return try {
                val l2Proposals = l2Parser.parse(
                    rawText = trimmed,
                    sourceApp = sourceApp,
                    messageTimestampMillis = messageTimestampMillis,
                    activeTasks = activeTasks,
                    knownPlaces = knownPlaces
                )
                HybridParseResult(l2Proposals, DeepSeekL2Parser.ROUTE_LAYER_L2)
            } catch (e: Exception) {
                HybridParseResult(
                    proposals = localProposals,
                    routeLayer = ROUTE_LAYER_L1,
                    fallbackReason = e.message ?: "L2 网络不可用，已自动降级为 L1 本地解析"
                )
            }
        }

        return HybridParseResult(
            proposals = localProposals,
            routeLayer = ROUTE_LAYER_L1,
            fallbackReason = "未启用 L2，使用 L1 本地解析"
        )
    }

    internal fun shouldStayOnL1(rawText: String, localProposals: List<ParsedProposalItem>): Boolean {
        if (localProposals.size != 1) return false
        if (MULTI_CLAUSE_SPLITTER.containsMatchIn(rawText)) return false
        val only = localProposals.first()
        // 标准新建快递取件码 / 自动续费预警（不涉及变更/去重/复杂校园语境）直接走 L1 离线
        return only.action == ProposalAction.CREATE &&
            (only.patch.category == com.geomind.app.data.entity.TaskCategory.DELIVERY ||
                only.patch.category == com.geomind.app.data.entity.TaskCategory.BILL) &&
            !COMPLEX_CHANGE_WORDS.containsMatchIn(rawText)
    }

    companion object {
        const val ROUTE_LAYER_L1 = "L1_LOCAL"
        private val MULTI_CLAUSE_SPLITTER = Regex("""[；;\n]""")
        private val COMPLEX_CHANGE_WORDS = Regex("""改到|调到|改为|换到|转放|改放|转至|取消|延期|顺延|另外|顺便|还有""")
    }
}
