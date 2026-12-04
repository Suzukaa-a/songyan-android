package app.songyan.ime.ime

import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Feeds the toolbar's copied-text and rich-media chip from the Android clipboard.
 *
 * The keyboard is the default input method while it is shown, so it may read the clipboard; the
 * rules of [ToolbarChipPolicy] decide when it does. Only the clip's description is looked at first
 * (reading a description never announces a paste), and no stream is ever opened on the main thread.
 * When a `text/uri-list` clip carries an opaque `content://` URI, [resolveUriMime] resolves its
 * MIME off the main thread. The owner calls [onInputStarted] / [onInputFinished] around each
 * editor; a clip copied while the keyboard was hidden is picked up when it next shows, and one
 * copied while it is shown by the listener. Main thread only.
 */
class CopiedChipSource(
    private val clipboard: ClipboardManager?,
    ttlMs: Long = ToolbarChipPolicy.DEFAULT_TTL_MS,
    private val clock: () -> Long = System::currentTimeMillis,
    private val handler: Handler = Handler(Looper.getMainLooper()),
    private val scope: CoroutineScope? = null,
    private val resolveUriMime: (suspend (String) -> String?)? = null,
) : ClipboardManager.OnPrimaryClipChangedListener {
    private val policy = ToolbarChipPolicy(ttlMs)
    private var listening = false
    private var uriLookupJob: Job? = null
    private var pendingUriLookupTimestamp: Long = Long.MIN_VALUE

    /** Something about the chip changed (it appeared, was used or expired); the owner redraws the band. */
    var onChanged: () -> Unit = {}

    private val expire = Runnable { onChanged() }

    /** A new editor is on screen. A private field never gets a chip, and nothing of it is read. */
    fun onInputStarted(
        privateInput: Boolean,
        acceptedMediaMimeTypes: List<String> = emptyList(),
        allowMedia: Boolean = !privateInput,
    ) {
        policy.setAllowed(!privateInput)
        policy.setMediaAllowed(!privateInput && allowMedia)
        policy.setAcceptedMediaMimeTypes(if (privateInput) emptyList() else acceptedMediaMimeTypes)
        if (!privateInput && !listening) {
            clipboard?.addPrimaryClipChangedListener(this)
            listening = true
        }
        if (privateInput) stopListening()
        refresh()
        schedule()
    }

    /** The keyboard hid: the chip is dropped and the clipboard is no longer watched. */
    fun onInputFinished() {
        policy.setAllowed(false)
        stopListening()
        cancelUriLookup()
        handler.removeCallbacks(expire)
    }

    fun stop() = onInputFinished()

    /** The chip to show now, or null. */
    fun current(): ToolbarChip? = policy.current(clock())

    fun used() {
        policy.used()
        cancelUriLookup()
        handler.removeCallbacks(expire)
    }

    fun dismiss() {
        policy.dismiss()
        cancelUriLookup()
        handler.removeCallbacks(expire)
    }

    override fun onPrimaryClipChanged() {
        refresh()
        schedule()
        onChanged()
    }

    private fun stopListening() {
        if (!listening) return
        clipboard?.removePrimaryClipChangedListener(this)
        listening = false
    }

    private fun cancelUriLookup() {
        uriLookupJob?.cancel()
        uriLookupJob = null
        pendingUriLookupTimestamp = Long.MIN_VALUE
    }

    private fun refresh() {
        val description = runCatching { clipboard?.primaryClipDescription }.getOrNull()
        val observation = observe(description)
        val now = clock()
        if (!policy.shouldRead(observation, now)) return
        val payload = readPayload()
        val directMediaMime = policy.preferredMediaMime(observation)
        if (directMediaMime != null) {
            if (policy.offerMedia(observation, payload.uri, directMediaMime, now) != null) return
        }
        val uri = payload.uri
        if (uri != null && policy.mayCarryMedia(observation)) {
            val inferredMime = ClipMediaMime.inferFromUri(uri)
            if (inferredMime != null) {
                if (policy.offerMedia(observation, uri, inferredMime, now) != null) return
            } else if (resolveUriMime != null && scope != null && pendingUriLookupTimestamp != observation.timestamp) {
                startAsyncUriMimeLookup(observation, uri)
                return
            }
        }
        if (observation.textMimeType) {
            policy.offer(observation, payload.text, now)
        } else if (directMediaMime != null || (uri != null && observation.hasUriList && resolveUriMime == null)) {
            policy.rejectMedia(observation)
        }
    }

    private fun startAsyncUriMimeLookup(
        observation: ClipObservation,
        uri: String,
    ) {
        cancelUriLookup()
        pendingUriLookupTimestamp = observation.timestamp
        uriLookupJob =
            scope?.launch {
                val resolved = runCatching { resolveUriMime?.invoke(uri) }.getOrNull()
                if (pendingUriLookupTimestamp != observation.timestamp) return@launch
                pendingUriLookupTimestamp = Long.MIN_VALUE
                val now = clock()
                if (resolved != null && ClipMediaMime.isRichMedia(resolved)) {
                    if (policy.offerMedia(observation, uri, resolved, now) != null) {
                        schedule()
                        onChanged()
                    }
                } else {
                    policy.rejectMedia(observation)
                }
            }
    }

    private fun schedule() {
        handler.removeCallbacks(expire)
        val chip = policy.current(clock()) ?: return
        handler.postDelayed(expire, (chip.expiresAt - clock()).coerceAtLeast(0L) + 1)
    }

    private fun observe(description: ClipDescription?): ClipObservation {
        if (description == null) return ClipObservation(false, false, false, 0L)
        val sensitive = description.isSensitiveClip()
        val mediaMimes =
            buildList {
                for (i in 0 until description.mimeTypeCount) {
                    val mime = description.getMimeType(i)
                    if (ClipMediaMime.isRichMedia(mime)) add(mime)
                }
            }
        return ClipObservation(
            available = true,
            textMimeType = description.hasMimeType("text/plain") || description.hasMimeType("text/html"),
            sensitive = sensitive,
            timestamp = description.timestamp,
            mediaMimeTypes = mediaMimes,
            hasUriList = description.hasMimeType(ClipDescription.MIMETYPE_TEXT_URILIST),
        )
    }

    private data class ClipPayload(
        val text: String?,
        val uri: String?,
    )

    /** Reads text and content URI string without opening any stream; never crashes on denied clipboard. */
    private fun readPayload(): ClipPayload =
        runCatching {
            val clip = clipboard?.primaryClip
            if (clip == null || clip.itemCount == 0) {
                ClipPayload(null, null)
            } else {
                var text: String? = null
                var uri: String? = null
                for (i in 0 until clip.itemCount) {
                    val item = clip.getItemAt(i)
                    if (text.isNullOrBlank()) {
                        text = item.text?.toString()?.takeIf { it.isNotBlank() }
                    }
                    if (uri == null) {
                        uri = item.uri?.takeIf { it.scheme.equals("content", ignoreCase = true) }?.toString()
                    }
                    if (text != null && uri != null) break
                }
                ClipPayload(text = text, uri = uri)
            }
        }.getOrElse { ClipPayload(null, null) }
}

/** The host flagged the clip with `EXTRA_IS_SENSITIVE` (or its pre-API 33 spelling); its content is never read. */
internal fun ClipDescription.isSensitiveClip(): Boolean {
    val extras = extras ?: return false
    return extras.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) || extras.getBoolean(LEGACY_SENSITIVE, false)
}

/** Pre-API 33 spelling of [ClipDescription.EXTRA_IS_SENSITIVE]. */
private const val LEGACY_SENSITIVE = "android.content.extra.IS_SENSITIVE"
