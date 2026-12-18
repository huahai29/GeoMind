package com.geomind.app.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Build
import java.io.FileNotFoundException
import java.io.IOException
import kotlin.math.abs
import kotlin.math.min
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

    // OCR 有时把上下两条通知识别为同一行。只拆有明确来源标记和取件码的后半段。
    private val pickupHeader = Regex("【(?:菜鸟驿站|菜鸟|丰巢|快递柜)】")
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
        zone: ZoneId = ZoneId.systemDefault(),
        located: Boolean = false,
        preserveParagraphs: Boolean = false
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
            if (line.isEmpty()) {
                if (preserveParagraphs && cleaned.isNotEmpty() && cleaned.last().isNotEmpty()) cleaned.add("")
                return@forEachIndexed
            }
            if (located && Regex("""\d{1,2}[:：]\d{2}""").matches(line)) {
                // 有几何信息时，状态栏已在合并时过滤。正文中的单独时刻可能是活动时间。
                if (cleaned.isNotEmpty()) cleaned[cleaned.lastIndex] += " " + line else cleaned.add(line)
                return@forEachIndexed
            }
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
            val boundary = pickupHeader.find(line)?.range?.first
            if (boundary != null && boundary > 0 && CampusNotice.startsEvent(line.take(boundary)) &&
                PickupCodes.readNotice(line.drop(boundary)) != null) {
                cleaned.add(line.take(boundary).trim())
                cleaned.add(line.drop(boundary))
            } else cleaned.add(line)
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
internal data class OcrRow(val text: String, val y: Int, val x: Int, val height: Int, val tile: Int)

internal object OcrTiles {
    private val clock = Regex("""\d{1,2}[:：]\d{2}""")
    private val statusIndicator = Regex(
        """(?:[45]G\+?|LTE|Wi-?Fi|VoLTE|HD|\d{1,3}%|中国移动|中国联通|中国电信|中国广电)""",
        RegexOption.IGNORE_CASE
    )

    // A clock alone near the top of a cropped image can be the event's actual time.
    // Prefer geometry (small inset at the very top/edge or next to system indicators).
    private fun isStatusBar(row: OcrRow, rows: List<OcrRow>, width: Int): Boolean {
        if (width <= 0 || row.y !in 0..(width * 0.06).toInt()) return false
        val text = row.text.trim()
        if (statusIndicator.matches(text)) return true
        if (!clock.matches(text)) return false
        return (row.y <= width * 0.025 && (row.x <= width * 0.10 || row.x >= width * 0.75)) ||
            rows.any { other ->
                other.tile == row.tile && abs(other.y - row.y) <= maxOf(8, row.height / 2) &&
                    statusIndicator.matches(other.text.trim())
            }
    }
    fun slices(height: Int): List<IntRange> = buildList {
        var start = 0
        while (start < height) {
            val end = min(height, start + 1920)
            add(start until end)
            if (end == height) break
            start = end - 192
        }
    }

    fun merged(rows: List<OcrRow>, width: Int): List<String> {
        val result = mutableListOf<OcrRow>()
        for (row in rows.sortedWith(compareBy<OcrRow> { it.y }.thenBy { it.x })) {
            if (isStatusBar(row, rows, width)) continue
            val duplicate = result.asReversed().asSequence().takeWhile { row.y - it.y <= 120 }.any {
                it.tile != row.tile && it.text.trim() == row.text.trim() && abs(it.x - row.x) <= 32 &&
                    row.y - it.y < maxOf(it.height, row.height, 10)
            }
            if (!duplicate) result.add(row)
        }
        return result.map { it.text }
    }
}

internal object OcrRasterBudget {
    const val MAX_PIXELS = 14_000_000L

    fun targetSize(width: Int, height: Int): Pair<Int, Int> {
        require(width > 0 && height > 0)
        val scale = minOf(1.0, 1440.0 / width, kotlin.math.sqrt(MAX_PIXELS.toDouble() / width / height))
        val w = (width * scale).toInt().coerceAtLeast(1)
        val h = (height * scale).toInt().coerceIn(1, (MAX_PIXELS / w).toInt())
        return w to h
    }

    fun sampleSize(width: Int, height: Int): Int {
        require(width > 0 && height > 0)
        var sample = 1
        while (true) {
            val w = (width.toLong() + sample - 1) / sample
            val h = (height.toLong() + sample - 1) / sample
            if (w <= 1600 && w * h <= MAX_PIXELS) return sample
            sample *= 2
        }
    }
}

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
                    bitmap = decodeBitmap(context, uri)
                    val rows = mutableListOf<OcrRow>()
                    val width = if (bitmap == null) {
                        val image = InputImage.fromFilePath(context, uri)
                        check(image.width.toLong() * image.height <= OcrRasterBudget.MAX_PIXELS) {
                            "分块解码不可用且原图超过安全识字尺寸"
                        }
                        rows.addAll(lines(recognizer.recognizeSuspend(image), 0))
                        image.width
                    } else {
                        for (slice in OcrTiles.slices(bitmap.height)) {
                            coroutineContext.ensureActive()
                            val part = Bitmap.createBitmap(bitmap, 0, slice.first, bitmap.width, slice.last - slice.first + 1)
                            try {
                                rows.addAll(lines(recognizer.recognizeSuspend(InputImage.fromBitmap(part, 0)), slice.first))
                            } finally {
                                if (part !== bitmap) part.recycle()
                            }
                        }
                        bitmap.width
                    }
                    coroutineContext.ensureActive()
                    val segments = OcrChatTextProcessor.cleanAndExtract(OcrTiles.merged(rows, width), located = true)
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
                            errorMessage = when (t) {
                                is SecurityException -> "图片访问授权已失效，请重新分享"
                                is FileNotFoundException -> "无法打开图片地址，请重新选择或先下载云相册原图"
                                is IOException -> "原图暂不可读，请确认云相册图片已下载"
                                else -> "图片解码或离线识字失败，请改用清晰的本机图片"
                            }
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

    private fun decodeBitmap(context: Context, uri: Uri): Bitmap? {
        val resolver = context.contentResolver
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                return ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val target = OcrRasterBudget.targetSize(info.size.width, info.size.height)
                    decoder.setTargetSize(target.first, target.second)
                }
            } catch (error: Exception) {
                if (error is CancellationException || error is SecurityException) throw error
                // 内容提供方可能只支持流式读取。
            }
        }
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            val probe = resolver.openInputStream(uri) ?: throw FileNotFoundException()
            probe.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val options = BitmapFactory.Options().apply {
                inSampleSize = OcrRasterBudget.sampleSize(bounds.outWidth, bounds.outHeight)
            }
            val stream = resolver.openInputStream(uri) ?: throw FileNotFoundException()
            stream.use { BitmapFactory.decodeStream(it, null, options) }
        } catch (error: IOException) {
            // A different provider access mode may still succeed in the final InputImage fallback.
            // If that also fails, preserve the final exception's permission/availability diagnosis.
            null
        }
    }

    private fun lines(text: Text, offset: Int) = text.textBlocks.flatMap { it.lines }.map {
        val box = it.boundingBox
        OcrRow(it.text, offset + (box?.top ?: 0), box?.left ?: 0, box?.height() ?: 0, offset)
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
