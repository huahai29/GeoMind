package com.geomind.app.engine

import com.geomind.app.data.entity.TaskEntity

/**
 * 全请求统一隐私脱敏网关（DESIGN.md v2.1 核心隐私工程）
 *
 * 原则：
 * 1. 先在本地初筛最多 6 条相关候选事项，绝不把全库发送上云；
 * 2. 使用同一份 MaskSession 映射表，对本次解析的新消息文本与候选事项的
 *    title / detail / placeKeyword 统一脱敏，并用临时编号 T1..Tn 替代真实数据库 ID；
 * 3. 解析返回后在本地通过 restore() 无损还原真实取件码/手机号/目标 ID。
 */
class PrivacyMasker {

    data class MaskedCandidate(
        val tempId: String,
        val maskedTitle: String,
        val maskedDetail: String,
        val maskedPlace: String?,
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

        private var phoneCount = 0
        private var codeCount = 0
        private var cardCount = 0

        fun maskText(input: String): String {
            var out = input
            // 1. 手机号脱敏
            out = PHONE_REGEX.replace(out) { m ->
                getOrCreateToken(m.value, "PHONE") { ++phoneCount }
            }
            // 2. 快递取件码脱敏（如 3-2-104、A2-18、884210）
            out = PICKUP_CODE_REGEX.replace(out) { m ->
                val code = m.groupValues[2]
                val prefix = m.groupValues[1]
                prefix + getOrCreateToken(code, "CODE") { ++codeCount }
            }
            // 3. 学号/证件长数字脱敏（10~18位连续数字）
            out = LONG_ID_REGEX.replace(out) { m ->
                getOrCreateToken(m.value, "ID") { ++cardCount }
            }
            return out
        }

        fun registerTaskMapping(tempId: String, realTaskId: Long) {
            tempIdToTaskId[tempId] = realTaskId
        }

        fun resolveTaskId(tempId: String?): Long? = tempId?.let { tempIdToTaskId[it] }

        fun restore(masked: String): String {
            var out = masked
            for ((token, original) in tokenToOriginal) {
                out = out.replace(token, original)
            }
            return out
        }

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
            session.registerTaskMapping(tempId, task.id)
            MaskedCandidate(
                tempId = tempId,
                maskedTitle = session.maskText(task.title),
                maskedDetail = session.maskText(task.detail),
                maskedPlace = task.placeKeyword?.let { session.maskText(it) },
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
        if (activeTasks.size <= limit) return activeTasks
        val lower = rawText.lowercase()
        return activeTasks.sortedByDescending { task ->
            var score = 0
            // 简单词元重叠打分，优先送出最可能发生变更/重复的候选事项
            task.title.windowed(size = 2, step = 1, partialWindows = false).forEach { bigram ->
                if (lower.contains(bigram.lowercase())) score += 3
            }
            task.placeKeyword?.let { pk ->
                if (lower.contains(pk.lowercase())) score += 2
            }
            if (task.deadlineMillis != null) score += 1
            score
        }.take(limit)
    }

    companion object {
        private val PHONE_REGEX = Regex("""(?<!\d)1[3-9]\d{9}(?!\d)""")
        private val PICKUP_CODE_REGEX = Regex("""(取件码[为是：:\s]*|凭\s*)([A-Za-z0-9]{1,3}-[A-Za-z0-9]{1,3}-[A-Za-z0-9]{2,5}|\d{6,8})""")
        private val LONG_ID_REGEX = Regex("""(?<!\d)\d{10,18}(?!\d)""")
    }
}
