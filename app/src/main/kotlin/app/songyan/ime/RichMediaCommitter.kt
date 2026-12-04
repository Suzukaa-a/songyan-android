package app.songyan.ime

import android.content.ClipDescription
import android.content.Context
import android.net.Uri
import android.util.Log
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import app.songyan.ime.ime.ClipMediaMime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * Commits a clipboard rich-media item (image, GIF, video, etc.) to the focused editor via
 * [InputConnectionCompat.commitContent].
 *
 * Copying the clipboard stream into our own `FileProvider` cache off the main thread guarantees:
 * 1. Zero main-thread disk/ContentResolver I/O (StrictMode stays clean).
 * 2. Reliable temporary read URI grants (`INPUT_CONTENT_GRANT_READ_URI_PERMISSION`) even when the
 *    originating app's provider refuses third-party re-grants.
 * 3. Safe fallback to `android.R.id.paste` when the target editor declines `commitContent`.
 */
internal class RichMediaCommitter(
    private val context: Context,
    private val scope: CoroutineScope,
    private val currentConnection: () -> InputConnection?,
    private val currentEditorInfo: () -> EditorInfo?,
) {
    private val authority: String = "${context.packageName}.richmedia"

    fun commit(
        uriString: String,
        mimeType: String,
        description: String,
    ) {
        val icNow = currentConnection() ?: return
        val expectedEditor = currentEditorInfo() ?: return
        val sourceUri = runCatching { Uri.parse(uriString) }.getOrNull()
        val hasContentUri = sourceUri != null && sourceUri.scheme.equals("content", ignoreCase = true)
        val editorMimes = EditorInfoCompat.getContentMimeTypes(expectedEditor).toList()
        val editorAcceptsRichMedia =
            editorMimes.isNotEmpty() &&
                (mimeType.isBlank() || editorMimes.any { ClipMediaMime.matches(mimeType, it) })
        if (!hasContentUri || !editorAcceptsRichMedia) {
            // Editors that omit `contentMimeTypes` (e.g. WeChat, QQ, Notes, many WebViews) or clips
            // without a `content://` URI still handle images through the standard paste menu action.
            runCatching { icNow.performContextMenuAction(android.R.id.paste) }
            return
        }
        scope.launch {
            val resolvedMime =
                withContext(Dispatchers.IO) {
                    resolveConcreteMime(sourceUri, mimeType)
                }
            val stagedUri =
                withContext(Dispatchers.IO) {
                    stageClipboardMedia(sourceUri, resolvedMime)
                }
            val ic = currentConnection() ?: return@launch
            val editorInfo = currentEditorInfo() ?: return@launch
            if (editorInfo.packageName != expectedEditor.packageName) return@launch
            val contentUri = stagedUri ?: sourceUri
            val info =
                InputContentInfoCompat(
                    contentUri,
                    ClipDescription(description.ifBlank { resolvedMime }, arrayOf(resolvedMime)),
                    null,
                )
            val committed =
                runCatching {
                    InputConnectionCompat.commitContent(
                        ic,
                        editorInfo,
                        info,
                        InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION,
                        null,
                    )
                }.getOrDefault(false)
            if (!committed) {
                runCatching { ic.performContextMenuAction(android.R.id.paste) }
            }
        }
    }

    private fun resolveConcreteMime(
        sourceUri: Uri,
        declaredMime: String,
    ): String {
        val clean = declaredMime.trim().lowercase()
        if (clean.isNotEmpty() && !clean.endsWith("/*")) return clean
        val resolved = runCatching { context.contentResolver.getType(sourceUri) }.getOrNull()?.trim()?.lowercase()
        if (!resolved.isNullOrEmpty() && !resolved.endsWith("/*")) return resolved
        return when {
            clean.startsWith("video/") -> "video/mp4"
            clean.startsWith("audio/") -> "audio/mpeg"
            else -> "image/png"
        }
    }

    private fun stageClipboardMedia(
        sourceUri: Uri,
        mimeType: String,
    ): Uri? =
        runCatching {
            val dir = File(context.cacheDir, CACHE_SUBDIR)
            if (!dir.isDirectory) dir.mkdirs()
            pruneOldFiles(dir)
            val ext = extensionForMime(mimeType)
            val dest = File(dir, "paste_${System.currentTimeMillis()}.$ext")
            val input = context.contentResolver.openInputStream(sourceUri) ?: return null
            var total = 0L
            input.use { stream ->
                FileOutputStream(dest).use { out ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val n = stream.read(buffer)
                        if (n <= 0) break
                        total += n
                        if (total > MAX_MEDIA_BYTES) {
                            dest.delete()
                            return null
                        }
                        out.write(buffer, 0, n)
                    }
                }
            }
            if (total <= 0L) {
                dest.delete()
                return null
            }
            FileProvider.getUriForFile(context, authority, dest)
        }.onFailure { err ->
            Log.w(TAG, "Failed to stage clipboard media ($mimeType)", err)
        }.getOrNull()

    private fun pruneOldFiles(dir: File) {
        val files = dir.listFiles()?.sortedByDescending { it.lastModified() } ?: return
        for (old in files.drop(KEEP_RECENT_FILES)) {
            old.delete()
        }
    }

    private fun extensionForMime(mimeType: String): String {
        val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType.lowercase())
        if (!ext.isNullOrBlank()) return ext
        return when (mimeType.lowercase()) {
            "image/png" -> "png"
            "image/jpeg", "image/jpg" -> "jpg"
            "image/gif" -> "gif"
            "image/webp" -> "webp"
            "image/heif", "image/heic" -> "heic"
            "video/mp4" -> "mp4"
            else -> "bin"
        }
    }

    companion object {
        private const val TAG = "RichMediaCommitter"
        private const val CACHE_SUBDIR = "rich_paste"
        private const val MAX_MEDIA_BYTES = 20L * 1024L * 1024L
        private const val KEEP_RECENT_FILES = 3
    }
}
