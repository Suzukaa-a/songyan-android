package app.songyan.ime.benchmark

import android.content.ContentValues
import android.content.Intent
import android.graphics.Point
import android.os.SystemClock
import android.provider.MediaStore
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The user journeys that the Macrobenchmarks measure and the Baseline Profile covers: open the
 * settings 试打 screen, show the keyboard, type pinyin and pick the first candidate.
 *
 * uiautomator cannot see the input method window, so key and candidate positions come from the
 * `key_bound` / `cand0` lines ImePerf logs while `log.tag.SongyanPerf` is DEBUG (the same source
 * scripts/collect-ime-perf.sh uses). The trace sections the metrics read are emitted either way.
 */
object ImeJourney {
    const val PACKAGE = "app.songyan.ime.benchmark"
    const val SHOW_SECTION = "songyan.ime.show"
    const val KEY_SECTION = "songyan.ime.key"
    const val COMMIT_SECTION = "songyan.ime.commit"

    private const val IME_ID = "$PACKAGE/app.songyan.ime.SongyanInputMethodService"
    private const val PERF_TAG = "SongyanPerf"
    private val NOISE_FREE =
        Regex("mCurId|mCurAttribute|mCurClient|mServedInputConnection|mCurFocusedWindow|inputType|mInputShown")
    private val NOISY =
        Regex("gsa|WindowMagnification|AudioFlinger|googlequicksearchbox|JobScheduler|ProcessStats|Cronet")
    private val APP_LOG = Regex("(?i)songyan|rime|AndroidRuntime|deploy|FATAL")
    private const val UI_TIMEOUT_MS = 15_000L
    private const val OPEN_TRIES = 3
    private const val STABLE_READS = 4
    private const val SETTLE_TIMEOUT_MS = 20_000L
    private const val TOUCH_SETTLE_MS = 400L

    /** A first install deploys the built-in engine data before the keyboard can draw. */
    private const val KEYBOARD_TIMEOUT_MS = 120_000L

    /** "ni hao": every prefix is a valid pinyin spelling, so each tap updates the candidates. */
    val LETTERS = listOf("n", "i", "h", "a", "o")

    /** "ni hao" on the 9-key: 6 4 4 2 6, each prefix a valid key sequence with its own rail. */
    val NINE_KEY_DIGITS = listOf("6", "4", "4", "2", "6")

    /** The settings rows that pick the keyboard shape the journeys type on. */
    const val LAYOUT_26 = "26 键"
    const val LAYOUT_9 = "9 键"

    /** Device state the journeys need; idempotent, so every setup block may call it. */
    fun MacrobenchmarkScope.prepareDevice() {
        // The journeys find the settings rows by their Chinese labels.
        shell("cmd locale set-app-locales $PACKAGE --user 0 --locales zh-CN")
        // The first-launch notification prompt would cover the settings screen.
        shell("pm grant $PACKAGE android.permission.POST_NOTIFICATIONS")
        // A slow emulator makes system apps miss their ANR deadline; the dialog would cover the app.
        shell("settings put global hide_error_dialogs 1")
        shell("ime enable $IME_ID")
        shell("ime set $IME_ID")
        shell("setprop log.tag.$PERF_TAG DEBUG")
    }

    /**
     * Brings the 试打 screen with its text field to the front. A cold emulator can be slow to draw
     * the first screen, or show a system dialog over it, so a few tries are made before giving up
     * with what is on screen.
     */
    fun MacrobenchmarkScope.openTryout(): Keyboard {
        repeat(OPEN_TRIES) {
            // An ANR dialog that appeared before the setting took effect.
            device.findObject(By.text("Wait"))?.click()
            startActivityAndWait()
            awaitEngineReady()
            // The editor requests focus as soon as it appears. Clearing after
            // navigation would lose the only key positions for this layout.
            shell("logcat -c")
            device.wait(Until.findObject(By.text("试打")), UI_TIMEOUT_MS)?.click()
            // The settings home has a search field of its own; only the 试打 screen has the 输入类型 chips.
            if (device.wait(Until.hasObject(By.text("输入类型")), UI_TIMEOUT_MS)) {
                if (device.wait(Until.hasObject(By.clazz("android.widget.EditText")), UI_TIMEOUT_MS)) {
                    return awaitKeyboard()
                }
            }
            device.pressBack()
        }
        val hierarchy =
            java.io
                .ByteArrayOutputStream()
                .also { device.dumpWindowHierarchy(it) }
                .toString()
        error("the 试打 text field did not appear; on screen: " + hierarchy.take(4000))
    }

    /**
     * A fresh install prepares the built-in input scheme in the background and shows a progress row
     * on the settings home; the rows below it move when it disappears, which would swallow a tap.
     */
    private fun MacrobenchmarkScope.awaitEngineReady() {
        device.wait(Until.gone(By.text("正在准备输入方案…")), KEYBOARD_TIMEOUT_MS)
    }

    // Clean installs hide the internal fallback scheme. Import the same offline
    // dictionary through the settings app so both journeys use a real layout.
    private fun MacrobenchmarkScope.importPinyin() {
        val context = InstrumentationRegistry.getInstrumentation().context
        val resolver = context.contentResolver
        val metadata =
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "songyan-benchmark.zip")
                put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
            }
        val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, metadata))
        try {
            val assets = context.createPackageContext(PACKAGE, 0).assets
            ZipOutputStream(checkNotNull(resolver.openOutputStream(uri))).use { out ->
                for (name in listOf("songyan_quanpin.schema.yaml", "songyan_basic.dict.yaml")) {
                    out.putNextEntry(ZipEntry(name))
                    assets.open("rime/builtin/$name").use { it.copyTo(out) }
                    out.closeEntry()
                }
            }
            context.startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setClassName(PACKAGE, "app.songyan.ime.SongyanSettingsActivity")
                    .setDataAndType(uri, "application/zip")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION),
            )
            checkNotNull(device.wait(Until.findObject(By.text("导入")), UI_TIMEOUT_MS)) { "No package prompt" }.click()
            check(device.wait(Until.hasObject(By.textContains("内置全拼")), KEYBOARD_TIMEOUT_MS)) { "Pinyin import failed" }
            device.pressBack()
        } finally {
            resolver.delete(uri, null, null)
        }
    }

    /**
     * Picks the keyboard shape on the settings 我的键盘 screen; the choice is stored, so every
     * journey sets the one it measures.
     */
    fun MacrobenchmarkScope.useLayout(name: String) {
        repeat(OPEN_TRIES) {
            startActivityAndWait()
            awaitEngineReady()
            // A first launch opens on the setup guide; Back leads to the settings home.
            val row = device.wait(Until.findObject(By.text("我的键盘")), UI_TIMEOUT_MS / 3)
            if (row == null) {
                device.pressBack()
                return@repeat
            }
            if (device.hasObject(By.text("尚未安装输入方案。"))) {
                importPinyin()
                return@repeat
            }
            row.click()
            // Importing a schema activates only its default layout.
            val add = checkNotNull(device.wait(Until.findObject(By.text("添加键盘")), UI_TIMEOUT_MS))
            if (!device.hasObject(By.text(name))) {
                add.click()
                checkNotNull(device.wait(Until.findObject(By.text(name)), UI_TIMEOUT_MS)) { "no $name option" }.click()
                checkNotNull(device.wait(Until.findObject(By.text("添加 (1)")), UI_TIMEOUT_MS)).click()
                check(device.wait(Until.gone(By.text("添加 (1)")), UI_TIMEOUT_MS)) { "could not add $name" }
            }
            checkNotNull(device.wait(Until.findObject(By.text(name)), UI_TIMEOUT_MS)) { "no $name row" }.click()
            device.waitForIdle()
            device.pressBack()
            // The settings home names the keyboard in use, which confirms the choice was stored.
            if (device.wait(Until.hasObject(By.text("正在使用：内置全拼 · $name")), UI_TIMEOUT_MS / 3)) return
            device.waitForIdle()
            return@repeat
        }
        error("the 我的键盘 row did not appear")
    }

    /** Taps the text field and waits until the keyboard is drawn and accepts taps. */
    fun MacrobenchmarkScope.showKeyboard(): Keyboard {
        shell("logcat -c")
        val field =
            checkNotNull(device.findObject(By.clazz("android.widget.EditText"))) { "no text field to focus" }
        field.click()
        return awaitKeyboard()
    }

    private fun MacrobenchmarkScope.awaitKeyboard(): Keyboard {
        val deadline = SystemClock.uptimeMillis() + KEYBOARD_TIMEOUT_MS
        while (SystemClock.uptimeMillis() < deadline) {
            val lines = perfLines()
            // Key boxes are logged once per layout, not on every show of the same layout.
            parseKeys(lines).takeIf { it.isNotEmpty() }?.let { lastKeys = it }
            val keys = lastKeys
            // A new editor session logs "ready"; showing again for the same editor only logs show_us.
            if (keys != null && lines.any { it.endsWith(": ready") || " show_us=" in it || ": show_us=" in it }) {
                // The first injected tap can land before the window accepts touches.
                SystemClock.sleep(TOUCH_SETTLE_MS)
                return Keyboard(settledKeys(keys))
            }
            SystemClock.sleep(100)
        }
        error("the keyboard did not become ready; check that the engine deployed")
    }

    /**
     * The key boxes are logged again whenever the keyboard window moves (insets, resize), so the
     * newest lines win; waits until several reads in a row agree (the window animation can take seconds on a slow emulator).
     */
    private fun MacrobenchmarkScope.settledKeys(first: Map<String, Point>): Map<String, Point> {
        var current = first
        var stable = 0
        val deadline = SystemClock.uptimeMillis() + SETTLE_TIMEOUT_MS
        while (stable < STABLE_READS && SystemClock.uptimeMillis() < deadline) {
            SystemClock.sleep(TOUCH_SETTLE_MS)
            val latest = parseKeys(perfLines()).takeIf { it.isNotEmpty() } ?: break
            if (latest == current) {
                stable++
            } else {
                current = latest
                stable = 0
            }
        }
        lastKeys = current
        return current
    }

    /** Hides the keyboard with Back and lets the window animation finish. */
    fun MacrobenchmarkScope.hideKeyboard() {
        device.pressBack()
        device.waitForIdle()
        SystemClock.sleep(500)
    }

    /** Types [letters] and returns once the candidate bar shows candidates for the last one. */
    fun MacrobenchmarkScope.type(
        keyboard: Keyboard,
        letters: List<String>,
    ): Point {
        val before = candidateLines().size
        for (letter in letters) {
            val key = checkNotNull(currentKeys(keyboard)[letter]) { "no key for '$letter'" }
            tap(key)
            SystemClock.sleep(120)
        }
        val deadline = SystemClock.uptimeMillis() + UI_TIMEOUT_MS
        while (SystemClock.uptimeMillis() < deadline) {
            val candidates = candidateLines()
            if (candidates.size > before) return parsePoint(candidates.last())
            SystemClock.sleep(50)
        }
        saveScreenshot("no-candidates")
        error("no candidates after typing " + letters.joinToString(""))
    }

    /** Commits the first candidate. */
    fun MacrobenchmarkScope.pickCandidate(candidate: Point) {
        tap(candidate)
        SystemClock.sleep(300)
    }

    /**
     * Makes sure taps compose pinyin: a keyboard left in English mode inserts letters without
     * candidates, and the key and commit metrics would measure nothing. A first install is also
     * silent until the engine data is deployed, which takes minutes on a slow emulator, so the
     * attempts run until a deadline; each failed attempt flips the language, so once the engine
     * answers one of two consecutive attempts is in pinyin.
     */
    fun MacrobenchmarkScope.ensureChinese(
        shown: Keyboard,
        probe: List<String> = LETTERS.take(2),
    ) {
        var keyboard = shown
        val deadline = SystemClock.uptimeMillis() + KEYBOARD_TIMEOUT_MS
        var attempts = 0
        val trail = ArrayList<String>()
        while (SystemClock.uptimeMillis() < deadline) {
            attempts++
            val ok = runCatching { type(keyboard, probe) }.isSuccess
            if (!ok && attempts <= 2) saveScreenshot("compose-attempt$attempts")
            if (!ok) {
                val text = device.findObject(By.clazz("android.widget.EditText"))?.text
                trail +=
                    "#$attempts text=$text cand=${candidateLines().size} ${probe[0]}=${keyboard.keys[probe[0]]} lang=${keyboard.languageSwitch}"
            }
            // On-screen taps, not hardware key events: those make the app treat a hardware keyboard as
            // the active one.
            currentKeys(keyboard)[BACKSPACE]?.let { backspace -> repeat(3) { tap(backspace) } }
            if (ok) return
            val switch = checkNotNull(currentKeys(keyboard)[LANGUAGE_SWITCH]) { "no language key to switch to pinyin" }
            tap(switch)
            SystemClock.sleep(500)
            // Key boxes are logged once per show; a language that changes the board (the 9-key
            // shell and its English letters) needs a new show for the new boxes.
            hideKeyboard()
            keyboard = showKeyboard()
        }
        saveScreenshot("compose-failure")
        error(
            "the keyboard does not compose pinyin after $attempts attempts $trail; perf log: " +
                perfLines().filter { "key_bound" !in it }.takeLast(15) +
                "; ime: " + shell("settings get secure default_input_method").trim() +
                "; ${probe[0]} lines: " +
                perfLines().filter { " value=${probe[0]} " in it }.map { it.substringAfter("value=") } +
                "; window: " +
                shell("dumpsys window windows").lines().filter { "InputMethod" in it || "mFrame" in it }.take(12) +
                "; imm: " +
                shell("dumpsys input_method").lines().filter { NOISE_FREE.containsMatchIn(it) }.take(25) +
                "; warnings: " +
                shell("logcat -d -v brief *:W").lines().filter { !NOISY.containsMatchIn(it) }.takeLast(25) +
                "; app log: " +
                shell(
                    "logcat -d -v brief *:I",
                ).lines().filter { APP_LOG.containsMatchIn(it) && "key_" !in it }.takeLast(40),
        )
    }

    /** Keeps a screenshot next to the benchmark output, so a CI failure shows what the device displayed. */
    private fun MacrobenchmarkScope.saveScreenshot(name: String) {
        val arguments =
            androidx.test.platform.app.InstrumentationRegistry
                .getArguments()
        val directory =
            arguments.getString("additionalTestOutputDir")?.let(::File)
                ?: androidx.test.platform.app.InstrumentationRegistry
                    .getInstrumentation()
                    .context.externalMediaDirs
                    .first()
        directory.mkdirs()
        device.takeScreenshot(File(directory, "$name.png"))
    }

    /** Key centres of the current layout by letter, plus the language key. */
    class Keyboard(
        val keys: Map<String, Point>,
        val languageSwitch: Point? = keys[LANGUAGE_SWITCH],
    )

    private const val LANGUAGE_SWITCH = "\u0000language"
    private const val BACKSPACE = "\u0000backspace"

    /** The test process outlives the app process, so a later show can reuse the boxes it logged. */
    private var lastKeys: Map<String, Point>? = null

    /**
     * The window can still move after the boxes settled (a late inset change on a slow emulator), so
     * every tap uses the newest logged boxes; a stale box lands on another key.
     */
    private fun MacrobenchmarkScope.currentKeys(keyboard: Keyboard): Map<String, Point> {
        val latest = parseKeys(perfLines()).takeIf { it.isNotEmpty() } ?: return keyboard.keys
        lastKeys = latest
        return latest
    }

    private fun MacrobenchmarkScope.shell(command: String): String = device.executeShellCommand(command)

    /**
     * `input tap` holds for about 0 ms. UiAutomator's click holds about 100 ms, and key_us counts
     * from ACTION_DOWN, so that hold would swamp the latency being measured.
     */
    private fun MacrobenchmarkScope.tap(point: Point) {
        shell("input tap " + point.x + " " + point.y)
    }

    private fun MacrobenchmarkScope.perfLines(): List<String> =
        shell("logcat -d -v brief -s $PERF_TAG").lines().filter { it.isNotBlank() }

    private fun MacrobenchmarkScope.candidateLines(): List<String> = perfLines().filter { " cand0 " in it }

    private fun parseKeys(lines: List<String>): Map<String, Point> {
        val keys = HashMap<String, Point>()
        for (line in lines) {
            if (" key_bound " !in line) continue
            val kind = field(line, "kind")
            val value = field(line, "value")
            val point = parsePoint(line)
            if (kind == "LANGUAGE_SWITCH") keys[LANGUAGE_SWITCH] = point
            if (kind == "BACKSPACE") keys[BACKSPACE] = point
            if (!value.isNullOrEmpty()) keys[value] = point
        }
        return keys
    }

    private fun parsePoint(line: String): Point =
        Point(checkNotNull(field(line, "cx")).toInt(), checkNotNull(field(line, "cy")).toInt())

    private fun field(
        line: String,
        name: String,
    ): String? = Regex("""(?:^|\s)$name=(\S*)""").find(line)?.groupValues?.get(1)
}
