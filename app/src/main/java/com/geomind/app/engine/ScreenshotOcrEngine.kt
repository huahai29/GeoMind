package com.geomind.app.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import java.time.LocalDate
import java.time.ZoneId
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.suspendCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class MessageTimeConfidence {
    /**
     * 从聊天界面 OCR 明确提取到含具体日期+时刻的时间条（如 2026年12月11日 18:05）
     */
    EXACT_CHAT_HEADER,
    INFERRED_YEAR,

    /**
     * 截图时间（EXIF/导入时间）不等于消息发送时间，无法确定原消息日期，交由用户核对
     */
    UNKNOWN
}

data class OcrMessageSegment(
    val cleanedText: String,
    val extractedMessageTimestampMillis: Long?,
    val timeConfidence: MessageTimeConfidence,
    val detectedHeaderText: String? = null,
    val referenceTimestampMillis: Long? = extractedMessageTimestampMillis
)

data class BatchLimitOutcome<T>(
    val accepted: List<T>,
    val totalRequested: Int,
    val truncatedCount: Int
) {
    val wasTruncated: Boolean get() = truncatedCount > 0
}

/**
 * 批量截屏导入上限策略（最多 9 张）
 */
object OcrBatchLimitPolicy {
    const val MAX_BATCH_IMAGES = 9

    fun <T> enforceLimit(items: List<T>, maxCount: Int = MAX_BATCH_IMAGES): BatchLimitOutcome<T> {
        val safeMax = maxCount.coerceAtLeast(1)
        val accepted = items.take(safeMax)
        val truncated = (items.size - accepted.size).coerceAtLeast(0)
        return BatchLimitOutcome(
            accepted = accepted,
            totalRequested = items.size,
            truncatedCount = truncated
        )
    }
}

/**
 * 纯 Kotlin OCR 文本清洗与聊天时间条解析器（100% JVM 可单测）：
 * 1. 过滤手机顶部状态栏噪声（电量/5G/运营商/状态栏时钟），防止误当成课程时间；
 * 2. 严格区分截图时间与消息发送时间：仅在聊天时间条明确写出“年月日/月日 + 时刻”时才提取可信消息时间戳，
 *    对于“昨天 21:15”或仅“18:05”一律返回 null（UNKNOWN），绝不拿导入时间冒充消息发送时间。
 */
object OcrChatTextProcessor {

    private val STATUS_BAR_NOISE_REGEX = Regex(
        """^(?:\d{1,2}:\d{2}|[45]G\+?|LTE|Wi-?Fi|HD|VoLTE|\d{1,3}%|中国移动|中国联通|中国电信|中国广电|返回|发送|按住说话|语音|表情|\+)$""",
        RegexOption.IGNORE_CASE
    )

    // 明确完整年月日+时刻：2026年12月11日 18:05 / 2026-12-11 18:05 / 2026/12/11 18:05
    private val FULL_DATE_TIME_HEADER = Regex(
        """^\s*(\d{4})\s*[年/\-.]\s*(\d{1,2})\s*[月/\-.]\s*(\d{1,2})\s*日?\s*(?:上午|下午|晚上|凌晨)?\s*(\d{1,2})[:：](\d{2})\s*$"""
    )

    // 明确月日+时刻（聊天记录独立时间条）：12月11日 18:05 / 12-11 18:05
    private val MONTH_DAY_TIME_HEADER = Regex(
        """^\s*(\d{1,2})\s*[月/\-]\s*(\d{1,2})\s*日?\s*(?:上午|下午|晚上|凌晨)?\s*(\d{1,2})[:：](\d{2})\s*$"""
    )

    private val UNANCHORED_HEADER = Regex(
        """^(?:(?:今天|昨天|前天|(?:星期|周)[一二三四五六日天])\s*)?(?:上午|下午|晚上|凌晨)?\s*\d{1,2}[:：]\d{2}$"""
    )

    fun cleanAndExtract(
        rawLines: List<String>,
        referenceDate: LocalDate = LocalDate.now(),
        zone: ZoneId = ZoneId.systemDefault()
    ): List<OcrMessageSegment> {
        val segments = mutableListOf<OcrMessageSegment>()
        val cleaned = mutableListOf<String>()
        var timestamp: Long? = null
        var reference: Long? = null
        var header: String? = null

        fun finishSegment() {
            if (cleaned.isEmpty()) return
            segments += OcrMessageSegment(
                cleanedText = cleaned.joinToString("\n"),
                extractedMessageTimestampMillis = timestamp,
                timeConfidence = when {
                    timestamp != null -> MessageTimeConfidence.EXACT_CHAT_HEADER
                    reference != null -> MessageTimeConfidence.INFERRED_YEAR
                    else -> MessageTimeConfidence.UNKNOWN
                },
                detectedHeaderText = header,
                referenceTimestampMillis = reference
            )
            cleaned.clear()
        }

        rawLines.forEachIndexed { index, raw ->
            val line = raw.trim()
            if (line.isEmpty()) return@forEachIndexed
            // 正文之间的独立时钟也可能是聊天时间条。
            if (index < 5 && header == null && cleaned.isEmpty() && STATUS_BAR_NOISE_REGEX.matches(line)) {
                return@forEachIndexed
            }

            val full = FULL_DATE_TIME_HEADER.matchEntire(line)
            val short = MONTH_DAY_TIME_HEADER.matchEntire(line)
            if (full != null || short != null || UNANCHORED_HEADER.matches(line)) {
                finishSegment()
                reference = when {
                    full != null -> parseTimestamp(full, line, referenceDate, zone, hasYear = true)
                    short != null -> parseTimestamp(short, line, referenceDate, zone, hasYear = false)
                    else -> null
                }
                timestamp = reference.takeIf { full != null }
                header = line
                return@forEachIndexed
            }
            cleaned.add(line)
        }
        finishSegment()
        return segments
    }

    private fun parseTimestamp(
        match: MatchResult,
        line: String,
        referenceDate: LocalDate,
        zone: ZoneId,
        hasYear: Boolean
    ): Long? {
        val fields = match.groupValues.drop(1).map { it.toInt() }
        val (month, day, hour, minute) = fields.takeLast(4)
        val year = when {
            hasYear -> fields.first()
            month > referenceDate.monthValue || (month == referenceDate.monthValue && day > referenceDate.dayOfMonth) ->
                referenceDate.year - 1
            else -> referenceDate.year
        }
        val hourOfDay = when {
            (line.contains("下午") || line.contains("晚上")) && hour in 1..11 -> hour + 12
            (line.contains("上午") || line.contains("凌晨")) && hour == 12 -> 0
            else -> hour
        }
        return runCatching {
            val date = LocalDate.of(year, month, day)
            if (date.isAfter(referenceDate)) return null
            date.atTime(hourOfDay, minute).atZone(zone).toInstant().toEpochMilli()
        }.getOrNull()
    }
}

data class SingleScreenshotOcrItem(
    val indexOneBased: Int,
    val totalInBatch: Int,
    val uriString: String,
    val segments: List<OcrMessageSegment> = emptyList(),
    val elapsedMs: Long,
    val errorMessage: String? = null
)

data class BatchOcrSummary(
    val items: List<SingleScreenshotOcrItem>,
    val totalRequested: Int,
    val truncatedCount: Int,
    val successCount: Int,
    val emptyCount: Int,
    val failedCount: Int
)

/**
 * Google ML Kit 随 APK 打包（bundled）端侧离线中文 OCR 引擎：
 * - 100% 本地识字，原始图片绝不上传任何服务器；
 * - 支持单次最多 9 张截屏顺序识别并回调进度。
 */
class ScreenshotOcrEngine {

    suspend fun recognizeBatch(
        context: Context,
        uris: List<Uri>,
        onProgress: (current: Int, total: Int) -> Unit = { _, _ -> }
    ): BatchOcrSummary {
        val limited = OcrBatchLimitPolicy.enforceLimit(uris, OcrBatchLimitPolicy.MAX_BATCH_IMAGES)
        if (limited.accepted.isEmpty()) {
            return BatchOcrSummary(emptyList(), limited.totalRequested, limited.truncatedCount, 0, 0, 0)
        }

        val recognizer = try {
            TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            val total = limited.accepted.size
            val failedItems = limited.accepted.mapIndexed { idx, uri ->
                SingleScreenshotOcrItem(
                    indexOneBased = idx + 1,
                    totalInBatch = total,
                    uriString = uri.toString(),
                    elapsedMs = 0L,
                    errorMessage = "离线中文OCR引擎初始化失败(${t.javaClass.simpleName}): ${t.message ?: "请检查设备架构或真机运行"}"
                )
            }
            return BatchOcrSummary(
                items = failedItems,
                totalRequested = limited.totalRequested,
                truncatedCount = limited.truncatedCount,
                successCount = 0,
                emptyCount = 0,
                failedCount = total
            )
        }

        val results = mutableListOf<SingleScreenshotOcrItem>()
        var successCount = 0
        var emptyCount = 0
        var failedCount = 0

        try {
            val total = limited.accepted.size
            limited.accepted.forEachIndexed { idx, uri ->
                coroutineContext.ensureActive()
                onProgress(idx + 1, total)
                val startNs = System.nanoTime()
                var bitmap: Bitmap? = null
                try {
                    bitmap = decodeSampledBitmap(context, uri, maxSidePx = 1920)
                    val image = InputImage.fromBitmap(bitmap ?: error("无法读取图片"), 0)
                    val visionText = recognizer.recognizeSuspend(image)
                    coroutineContext.ensureActive()
                    val orderedLines = extractOrderedLines(visionText)
                    val segments = OcrChatTextProcessor.cleanAndExtract(orderedLines)
                    val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                    if (segments.isEmpty()) {
                        emptyCount++
                    } else {
                        successCount++
                    }
                    results.add(
                        SingleScreenshotOcrItem(
                            indexOneBased = idx + 1,
                            totalInBatch = total,
                            uriString = uri.toString(),
                            segments = segments,
                            elapsedMs = elapsedMs
                        )
                    )
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    failedCount++
                    val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                    results.add(
                        SingleScreenshotOcrItem(
                            indexOneBased = idx + 1,
                            totalInBatch = total,
                            uriString = uri.toString(),
                            elapsedMs = elapsedMs,
                            errorMessage = "${t.javaClass.simpleName}: ${t.message ?: "图片读取或离线识字失败"}"
                        )
                    )
                } finally {
                    bitmap?.let { if (!it.isRecycled) it.recycle() }
                }
            }
        } finally {
            runCatching { recognizer.close() }
        }

        return BatchOcrSummary(
            items = results,
            totalRequested = limited.totalRequested,
            truncatedCount = limited.truncatedCount,
            successCount = successCount,
            emptyCount = emptyCount,
            failedCount = failedCount
        )
    }

    /**
     * 安全降采样解码，避免批量导入多张高清长截屏时在模拟器/中低端机触发 OOM 闪退
     */
    private fun decodeSampledBitmap(context: Context, uri: Uri, maxSidePx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        } ?: return null

        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sampleSize = 1
        val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
        while (maxDim / sampleSize > maxSidePx) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)
        }
    }

    private fun extractOrderedLines(visionText: Text): List<String> {
        return visionText.textBlocks.flatMap { it.lines }.sortedWith(
            compareBy<Text.Line> { it.boundingBox?.top ?: Int.MAX_VALUE }
                .thenBy { it.boundingBox?.left ?: Int.MAX_VALUE }
        ).map { it.text }
    }

    // ML Kit 可能在协程取消后继续读取图片，等识别完成再回收 Bitmap。
    private suspend fun com.google.mlkit.vision.text.TextRecognizer.recognizeSuspend(
        image: InputImage
    ): Text = suspendCoroutine { cont ->
        process(image)
            .addOnSuccessListener { cont.resume(it) }
            .addOnFailureListener { cont.resumeWithException(it) }
            .addOnCanceledListener { cont.resumeWithException(CancellationException("离线识字已取消")) }
    }

}
