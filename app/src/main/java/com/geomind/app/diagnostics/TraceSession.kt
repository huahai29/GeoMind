package com.geomind.app.diagnostics

import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class Entry { LISTENER, QQ, WECHAT, OTHER_SELECTED_APP, REFRESH, REFRESH_QQ, REFRESH_WECHAT, PREVIEW_OFF, PREVIEW_ON, PASTE, SCREENSHOT, SHARED_TEXT, SHARED_IMAGE }
internal enum class Step {
    COLD_START, FOREGROUND, ACCESS, DESTROYED, RECOVERY_MS, BUSY, COOLDOWN, SELECTED, SUMMARY, RANK, CHAT, SHORTCUT, CHANNEL, SAFE_TITLE, PENDING, BODY_MASK, BODY_SOURCE, TRUNCATED,
    SERVICE_CREATED, SERVICE_BOUND, CONNECT_CALLBACK, BINDING_RESET, BINDING_RESET_FAILED,
    REBIND_AUTO, REBIND_MANUAL, REBIND_TIMEOUT, REBIND_ERROR, REBIND_SKIPPED, REBIND_RETRY,
    CLOUD_IO, CLOUD_HTTP, CLOUD_TIMEOUT, CLOUD_INVALID, TITLE_POLISHED,
    START, MASTER_OFF, NO_ACCESS, DISCONNECTED, CONNECTED, NO_ACTIVE_MATCH, REFRESH_READ_FAILED,
    OLD_ANDROID, GROUP_SUMMARY, NO_RANK, NOT_CONVERSATION, NO_SHORTCUT, NO_CHANNEL,
    IDENTITY_MISMATCH, VERIFIED_KEY, MISSING_TITLE, VERIFIED_CANDIDATE, ALREADY_FOLLOWED,
    VISIBLE_BEFORE_SEARCH, VISIBLE_AFTER_SEARCH, NO_EXTRAS, DENIED_CONVERSATION, READER_RETURNED, READ_FAILED,
    FILTERED, EMPTY_SHELL, PARTIAL_BODY, DUPLICATE, QUEUE_FULL, QUEUED, REVOKED,
    REFERENCE_NOW, MODEL_ENABLED, CLOUD_AVAILABLE, ASSIST_SCORE, AB_NO_FRAGMENTS, AB_UNAVAILABLE, AB_TOO_LONG, AB_SCORED, AB_HINTS, AB_NO_FEATURES, AB_SKIPPED, AB_THRESHOLD_PPM, AB_SHOWN_SCORE_PPM,
    PHOTO_RETAINED, PHOTO_NOT_RETAINED, OCR_INPUT, OCR_OK, OCR_FAILED, OCR_TRUNCATED, SEGMENTS, SOURCE_TIME_KNOWN, SOURCE_TIME_UNKNOWN,
    L1, LOCAL_COMPLETION, LOCAL_SHORTCUT, NO_CLOUD_OR_NO_AUTH, CLOUD_FILTERED, CLOUD_ROUTE,
    CLOUD_RESULT, CLOUD_FALLBACK, UNCERTAIN_TIME, RESULT, NO_RESULT, CANCELLED, FAILED,
    COMMITTED, NO_NEW_ROW
}
internal data class Token(val id: UUID, val generation: Long, val entry: Entry, val start: Long, val sample: Boolean, val photo: Boolean = false, val sampleEpoch: Long = 0)
internal data class TraceEvent(val id: UUID, val entry: Entry, val step: Step, val count: Int,
                              val wallMillis: Long, val elapsedMillis: Long)
internal data class Sample(val id: UUID, val entry: Entry, val input: String, val output: String, val correction: String = "",
                           val decisions: List<TraceEvent> = emptyList(), val predicted: List<Prediction> = emptyList(), val detectedCount: Int? = null)
internal data class Prediction(val action: String, val category: String?, val timeUncertain: Boolean,
                              val hasTime: Boolean, val hasPlace: Boolean)
internal data class SessionPanel(
    val active: Boolean = false, val armed: Boolean = false, val photoArmed: Boolean = false, val photos: List<UUID> = emptyList(), val eventCount: Int = 0,
    val evicted: Long = 0, val last: TraceEvent? = null, val recent: List<TraceEvent> = emptyList(),
    val draft: Sample? = null, val samples: List<Sample> = emptyList()
)

/** RAM only. Recording APIs cannot receive a notification string, ID, coords, URI or exception. */
internal class TraceSession(private val eventLimit: Int = 1000, private val supported: Boolean = true) {
    private var epoch = 0L
    private var sampleEpoch = 0L
    private val images = linkedMapOf<UUID, Original>()
    private val ring = ArrayDeque<TraceEvent>()
    private val state = MutableStateFlow(SessionPanel())
    val panel = state.asStateFlow()

    @Synchronized fun start() {
        if (!supported || state.value.active) return
        clear()
        state.value = SessionPanel(active = true, armed = true)
    }
    @Synchronized fun stop() {
        epoch++
        state.value = state.value.copy(active = false, armed = false, photoArmed = false, draft = null)
    }
    @Synchronized fun clear() {
        epoch++
        ring.clear()
        images.clear()
        state.value = SessionPanel()
    }
    @Synchronized fun arm(value: Boolean) {
        if (state.value.active) {
            sampleEpoch++ // Don’t let a previous opt-in retain text after revocation. Metadata traces continue.
            state.value = state.value.copy(armed = value, photoArmed = false, draft = null)
        }
    }
    @Synchronized fun begin(entry: Entry): Token? {
        if (!state.value.active) return null
        val sample = state.value.armed && entry in setOf(Entry.PASTE, Entry.SCREENSHOT, Entry.PREVIEW_OFF, Entry.PREVIEW_ON)
        val photo = sample && entry == Entry.SCREENSHOT && state.value.photoArmed
        if (photo) state.value = state.value.copy(photoArmed = false)
        return Token(UUID.randomUUID(), epoch, entry, System.nanoTime(), sample, photo, sampleEpoch).also { mark(it, Step.START) }
    }
    private fun current(t: Token?) = t != null && state.value.active && t.generation == epoch
    @Synchronized fun mark(t: Token?, step: Step, count: Int = 1) {
        if (!current(t)) return
        t ?: return
        val e = TraceEvent(t.id, t.entry, step, count.coerceAtLeast(0), System.currentTimeMillis(),
            (System.nanoTime() - t.start).coerceAtLeast(0) / 1_000_000)
        val removed = if (ring.size >= eventLimit) { ring.removeFirst(); 1 } else 0
        ring.addLast(e)
        state.value = state.value.copy(eventCount = ring.size, evicted = state.value.evicted + removed, last = e, recent = (listOf(e) + state.value.recent).take(6))
    }
    @Synchronized fun armPhoto(value: Boolean) {
        if (state.value.active && state.value.armed) state.value = state.value.copy(photoArmed = value)
    }
    @Synchronized fun keepPhoto(t: Token?, photo: Original): Boolean {
        if (!current(t) || t?.photo != true || t.sampleEpoch != sampleEpoch || t.entry != Entry.SCREENSHOT || photo.bytes.size > MAX_ORIGINAL) return false
        images[t.id] = photo
        while (images.size > 2) images.remove(images.keys.first())
        state.value = state.value.copy(photos = images.keys.toList())
        return true
    }
    @Synchronized fun deletePhoto(id: UUID) {
        images.remove(id)
        state.value = state.value.copy(photos = images.keys.toList())
    }
    @Synchronized fun photo(id: UUID) = images[id]
    @Synchronized fun events() = ring.toList()
    @Synchronized fun offer(t: Token?, input: String, output: String, predicted: List<Prediction> = emptyList(), count: Int? = null) {
        if (!current(t) || t?.sample != true || t.sampleEpoch != sampleEpoch || t.entry !in setOf(Entry.PASTE, Entry.SCREENSHOT, Entry.PREVIEW_OFF, Entry.PREVIEW_ON)) return
        val row = Sample(t.id, t.entry, Scrubber.clean(input), Scrubber.clean(output), decisions = ring.filter { it.id == t.id }.takeLast(200), predicted = predicted.take(25), detectedCount = count)
        state.value = state.value.copy(samples = (listOf(row) + state.value.samples).take(100))
    }
    @Synchronized fun edit(id: UUID) { state.value = state.value.copy(draft = state.value.samples.find { it.id == id }) }
    @Synchronized fun discard() { state.value = state.value.copy(draft = null) }
    @Synchronized fun save(id: UUID, input: String, output: String, correction: String) {
        val draft = state.value.draft?.takeIf { it.id == id } ?: return
        val row = draft.copy(input = Scrubber.clean(input), output = Scrubber.clean(output),
            correction = Scrubber.clean(correction))
        state.value = state.value.copy(draft = null, samples = (listOf(row) + state.value.samples.filterNot { it.id == id }).take(100))
    }
    @Synchronized fun delete(id: UUID) {
        state.value = state.value.copy(samples = state.value.samples.filterNot { it.id == id }, draft = state.value.draft?.takeUnless { it.id == id })
    }
}
internal data class Original(val bytes: ByteArray, val mime: String)
internal const val MAX_ORIGINAL = 3 * 1024 * 1024
internal val flowTrace = TraceSession(supported = com.geomind.app.BuildConfig.DEBUG && com.geomind.app.BuildConfig.ENABLE_DIAGNOSTICS)
