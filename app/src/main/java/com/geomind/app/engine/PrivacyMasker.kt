package com.geomind.app.engine

import com.geomind.app.data.entity.TaskCategory
import com.geomind.app.data.entity.TaskEntity

/**
 * 全请求统一隐私脱敏网关（DESIGN.md v2.3 核心隐私工程）
 *
 * 原则：
 * 1. 先在本地初筛最多 6 条相关候选事项，绝不把全库发送上云；
 * 2. 使用同一份 MaskSession 映射表，对本次解析的新消息文本与候选事项的
 *    title / detail / placeKeyword 全部字段统一脱敏，并用临时编号 T1..Tn 替代真实数据库 ID；
 * 3. 解析返回后在本地通过 restore() 无损还原真实取件码/手机号/长编号与目标 ID。
 */
class PrivacyMasker {

    data class MaskedCandidate(
        val tempId: String,
        val maskedTitle: String,
        val maskedDetail: String,
        val maskedPlace: String?,
        val category: TaskCategory,
        val deadlineMillis: Long?
    )

    data class MaskedRequestBundle(
        val maskedText: String,
        val candidates: List<MaskedCandidate>,
        val session: MaskSession
    )

    class MaskSession {
        private val tokenToOriginal = LinkedHashMap<String, String>()
        private val originalToToken = LinkedHashMap<String, String>()
        private val tempIdToTaskId = LinkedHashMap<String, Long>()
        private val tempIdToTask = LinkedHashMap<String, TaskEntity>()

        private var phoneCount = 0
        private var codeCount = 0
        private var cardCount = 0

        fun maskText(input: String): String {
            var out = input
            // 1. 手机号脱敏
            out = PHONE_REGEX.replace(out) { m ->
                getOrCreateToken(m.value, "PHONE") { ++phoneCount }
            }
            // 2. 带前缀的快递取件码/取货码/新码脱敏（如 取件码：3-2-104、新码884210、凭 662918）
            out = PREFIXED_PICKUP_CODE_REGEX.replace(out) { m ->
                val prefix = m.groupValues[1]
                val code = m.groupValues[2]
                prefix + getOrCreateToken(code, "CODE") { ++codeCount }
            }
            // 3. 无前缀的三段式货架取件码脱敏（如 3-2-104、A2-19-07）
            out = STANDALONE_HYPHEN_CODE_REGEX.replace(out) { m ->
                getOrCreateToken(m.value, "CODE") { ++codeCount }
            }
            // 4. 学号/证件/运单长数字脱敏（10~18位连续数字）
            out = LONG_ID_REGEX.replace(out) { m ->
                getOrCreateToken(m.value, "ID") { ++cardCount }
            }
            return out
        }

        fun registerTaskMapping(tempId: String, task: TaskEntity) {
            tempIdToTaskId[tempId] = task.id
            tempIdToTask[tempId] = task
        }

        fun resolveTaskId(tempId: String?): Long? = tempId?.let { tempIdToTaskId[it] }

        fun resolveTask(tempId: String?): TaskEntity? = tempId?.let { tempIdToTask[it] }

        fun restore(masked: String): String {
            var out = masked
            for ((token, original) in tokenToOriginal) {
                out = out.replace(token, original)
            }
            return out
        }

        fun restoreNullable(masked: String?): String? = masked?.let { restore(it) }

        fun maskedSummaryCount(): Int = tokenToOriginal.size

        private fun getOrCreateToken(original: String, type: String, counter: () -> Int): String {
            originalToToken[original]?.let { return it }
            val token = "<${type}_${counter()}>"
            originalToToken[original] = token
            tokenToOriginal[token] = original
            return token
        }
    }

    /**
     * 对整次解析请求进行候选初筛与全字段统一脱敏
     */
    fun buildMaskedBundle(
        rawText: String,
        activeTasks: List<TaskEntity>,
        maxCandidates: Int = 6
    ): MaskedRequestBundle {
        val session = MaskSession()
        val selected = selectRelevantCandidates(rawText, activeTasks, maxCandidates)

        val maskedText = session.maskText(rawText)
        val maskedCandidates = selected.mapIndexed { index, task ->
            val tempId = "T${index + 1}"
            session.registerTaskMapping(tempId, task)
            MaskedCandidate(
                tempId = tempId,
                maskedTitle = session.maskText(task.title),
                maskedDetail = session.maskText(task.detail),
                maskedPlace = task.placeKeyword?.let { session.maskText(it) },
                category = task.category,
                deadlineMillis = task.deadlineMillis
            )
        }
        return MaskedRequestBundle(
            maskedText = maskedText,
            candidates = maskedCandidates,
            session = session
        )
    }

    private fun selectRelevantCandidates(
        rawText: String,
        activeTasks: List<TaskEntity>,
        limit: Int
    ): List<TaskEntity> {
        if (limit <= 0) return emptyList()
        val lower = rawText.lowercase()
        val isDeliveryMsg = DELIVERY_HINT.containsMatchIn(rawText)
        return activeTasks.asSequence().filterNot { it.isCompleted }.map { task ->
            val title = task.title.trim().lowercase()
            val place = task.placeKeyword?.trim()?.lowercase()
            val overlap = title.windowed(2).distinct().count { it in lower }
            val deliveryMatch = isDeliveryMsg && task.category == TaskCategory.DELIVERY &&
                (listOf("丰巢", "菜鸟", "京东", "顺丰", "中通", "圆通", "韵达", "申通").any { it in lower && it in title } ||
                    PickupCodes.prefixed.findAll(task.detail).any { it.groupValues[2].lowercase() in lower })
            val score = when {
                title.length >= 2 && title in lower -> 10 + overlap
                overlap >= 2 -> 3 + overlap
                !place.isNullOrBlank() && place.length >= 3 && place in lower -> 3
                deliveryMatch -> 2
                else -> 0
            }
            task to score
        }.filter { it.second > 0 }.sortedByDescending { it.second }.take(minOf(limit, 6)).map { it.first }.toList()
    }

    companion object {
        private val PHONE_REGEX = Regex("""(?<!\d)1[3-9]\d{9}(?!\d)""")
        private val PREFIXED_PICKUP_CODE_REGEX = PickupCodes.prefixed
        private val STANDALONE_HYPHEN_CODE_REGEX = Regex(
            """(?<![A-Za-z0-9-])([A-Za-z]?\d{1,2}-\d{1,3}-\d{2,5})(?![A-Za-z0-9-])"""
        )
        private val LONG_ID_REGEX = Regex("""(?<!\d)\d{10,18}(?!\d)""")
        private val DELIVERY_HINT = Regex("""取件码|菜鸟|丰巢|驿站|快递|包裹|滞留|快递柜""")
    }
}
