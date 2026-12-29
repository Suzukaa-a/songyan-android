package app.songyan.ime.voice

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

/**
 * Stage voice.zip and paired WAV/TXT fixtures in the test app's files directory; without the ZIP the
 * test is skipped. Use fluent clips for mandarin and mixed. With -e longSpeech true, both phrases are
 * replayed across a pause.
 */
@RunWith(AndroidJUnit4::class)
class DeviceSpeechTest {
    private fun packets(
        audio: ByteArray,
        live: Boolean = false,
        startByte: Int = 44,
        ready: suspend () -> Unit = {},
    ) = flow {
        ready()
        val startTime = SystemClock.elapsedRealtime()
        for (start in startByte until audio.size step 640) {
            val end = minOf(start + 640, audio.size)
            if (live) delay(startTime + (end - startByte) / 32 - SystemClock.elapsedRealtime())
            emit(audio.copyOfRange(start, end))
        }
    }

    @Test
    fun mixedLanguageTextUsesChinesePunctuationCapitalsAndTheChosenSpacing() {
        fun format(
            text: String,
            spaced: Boolean,
        ) = requireNotNull(VoiceNative.format(text.encodeToByteArray(), spaced)).decodeToString()

        val heard = "请打开 wifi,然后把 usb插上.😀"
        assertEquals("请打开wifi，然后把USB插上。😀", format(heard, spaced = false))
        assertEquals("请打开 wifi，然后把 USB 插上。😀", format(heard, spaced = true))
        assertEquals("plan B, okay.", format("plan b, okay.", spaced = false))
        assertEquals("", format("", spaced = true))
    }

    @Test
    fun importedModelTranscribesMandarinAndMixedSpeechAndIgnoresSilence() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = context.filesDir
        val archive = folder.resolve("voice.zip")
        assumeTrue("No voice.zip fixture", archive.isFile)

        val word = Regex("[a-z]+|[0-9]+|[\\p{L}\\p{N}]")

        fun canonical(text: String): List<String> = word.findAll(text.lowercase()).map { it.value }.toList()

        runBlocking {
            val choice = VoiceChoice()
            val polishing = choice.copy(polish = true)
            val started = SystemClock.elapsedRealtime()
            try {
                val model = DeviceSpeech.install(context, Uri.fromFile(archive))
                assertEquals(VoiceModel(hasPolish = true), model)
                assertEquals(model, DeviceSpeech.installed(context))
                Log.i("VoicePackageTest", "Imported in ${SystemClock.elapsedRealtime() - started} ms")
                // Cancel a long take while the native decoder is active. The next
                // short dictation must be usable.
                val signal = CompletableDeferred<Unit>()
                val wavFile = folder.resolve("mandarin.wav").readBytes()
                val phrase = wavFile.copyOfRange(44, wavFile.size)
                val longAudio = ByteArray(45 * 32_000) { phrase[it % phrase.size] }
                val previous =
                    async {
                        DeviceSpeech.transcribe(
                            context,
                            choice,
                            flow {
                                signal.complete(Unit)
                                emit(longAudio)
                            },
                        )
                    }
                signal.await()
                delay(120)
                val cancelled = SystemClock.elapsedRealtime()
                previous.cancelAndJoin()
                Log.i("VoicePackageTest", "Cancelled in ${SystemClock.elapsedRealtime() - cancelled} ms")
                assertTrue(previous.isCancelled)
                for (name in listOf("mandarin", "mixed")) {
                    val wav = folder.resolve("$name.wav").readBytes()
                    val expected = canonical(folder.resolve("$name.txt").readText())
                    val begin = SystemClock.elapsedRealtime()
                    var ready = begin
                    val raw =
                        requireNotNull(
                            DeviceSpeech.transcribe(
                                context,
                                choice,
                                packets(wav) { ready = SystemClock.elapsedRealtime() },
                            ),
                        )
                    val elapsed = SystemClock.elapsedRealtime() - ready
                    Log.i("VoicePackageTest", "$name opened in ${ready - begin} ms, recognized in $elapsed ms")
                    assertTrue(expected.isNotEmpty() && canonical(raw) == expected)
                    val drafts = mutableListOf<String>()
                    val speech = wav.copyOfRange(44, wav.size)
                    // Supply audible speech before the first preview. An unpaced
                    // Flow can deliver the entire clip during a single cooldown.
                    val split = minOf(2 * 32_000, speech.size)
                    val capture =
                        flow {
                            emit(speech.copyOfRange(0, split))
                            assertTrue("No words while recording $name", drafts.any { it.isNotBlank() })
                            if (split < speech.size) emit(speech.copyOfRange(split, speech.size))
                        }
                    val edited =
                        requireNotNull(
                            DeviceSpeech.transcribe(context, polishing, capture, onAlternatives = {}) { drafts += it },
                        )
                    assertTrue("Polishing changed the words in $name", canonical(edited) == expected)
                }
                // A busy decoder can have several seconds of speech already waiting.
                val previews = mutableListOf<String>()
                val queued =
                    flow {
                        val lastPacket = phrase.size - 640
                        emit(phrase.copyOfRange(0, lastPacket))
                        assertTrue(previews.isEmpty())
                        emit(phrase.copyOfRange(lastPacket, phrase.size))
                        assertTrue(previews.any { it.isNotBlank() })
                    }
                val caughtUp =
                    DeviceSpeech.transcribe(context, choice, queued, receivedBytes = { phrase.size }) {
                        previews += it
                    }
                assertEquals(canonical(folder.resolve("mandarin.txt").readText()), canonical(requireNotNull(caughtUp)))
                val longSpeech = InstrumentationRegistry.getArguments().getString("longSpeech") == "true"

                suspend fun replay(
                    name: String,
                    recording: ByteArray,
                    startByte: Int = 44,
                ): List<String> {
                    var sawPreview = false
                    var liveChoices: String? = null
                    val recognized =
                        DeviceSpeech.transcribe(
                            context,
                            choice,
                            packets(recording, live = true, startByte = startByte),
                            onAlternatives = { liveChoices = it },
                        ) { if (it.isNotBlank()) sawPreview = true }
                    assertTrue("Missing live preview for $name", sawPreview)
                    val words = canonical(requireNotNull(recognized))
                    val pcm = recording.copyOfRange(startByte, recording.size)
                    var directChoices: String? = null
                    val direct =
                        DeviceSpeech.transcribe(
                            context,
                            choice,
                            flowOf(pcm),
                            onAlternatives = { directChoices = it },
                        )
                    assertEquals("Live preview changed $name", direct, recognized)
                    assertEquals("Live preview changed the alternatives for $name", directChoices, liveChoices)
                    return words
                }

                // Optional AISHELL-3 aishell3_000_011540 fixture. Both pronouns sound the same.
                if (InstrumentationRegistry.getArguments().getString("voiceReview") != null) {
                    val pcm = folder.resolve("review.pcm").readBytes()
                    val direct = DeviceSpeech.transcribe(context, polishing, flowOf(pcm))
                    var options: String? = null
                    val reviewed =
                        requireNotNull(
                            DeviceSpeech.transcribe(
                                context,
                                polishing,
                                flowOf(pcm),
                                onAlternatives = { options = it },
                            ),
                        )
                    assertEquals(direct, reviewed)
                    val entries = JSONArray(requireNotNull(options))
                    assertTrue(
                        "Expected a choice of pronoun in the AISHELL clip: $reviewed, $entries",
                        (0 until entries.length()).any {
                            val entry = entries.getJSONObject(it)
                            val original = reviewed.substring(entry.getInt("start"), entry.getInt("end"))
                            setOf(original, entry.getString("replacement")) == setOf("他", "她")
                        },
                    )
                }
                val mixed = folder.resolve("mixed.wav").readBytes()
                val tight = requireNotNull(DeviceSpeech.transcribe(context, choice, packets(mixed)))
                val spaced =
                    requireNotNull(DeviceSpeech.transcribe(context, choice.copy(spaced = true), packets(mixed)))
                assertFalse(tight, Regex("\\p{IsHan} [A-Za-z]|[A-Za-z] \\p{IsHan}").containsMatchIn(tight))
                assertFalse(spaced, Regex("\\p{IsHan}[A-Za-z]|[A-Za-z]\\p{IsHan}").containsMatchIn(spaced))
                assertEquals(canonical(tight), canonical(spaced))
                val separated = ByteArray(14 * 32_000)
                phrase.copyInto(separated)
                mixed.copyInto(separated, destinationOffset = 8 * 32_000, startIndex = 44)
                val expected = folder.resolve("mandarin.txt").readText() + folder.resolve("mixed.txt").readText()
                val combined =
                    if (longSpeech) {
                        // The pause lets a clause be prepared while the second phrase is still arriving.
                        replay("separated phrases", separated, startByte = 0)
                    } else {
                        canonical(requireNotNull(DeviceSpeech.transcribe(context, choice, flowOf(separated))))
                    }
                assertEquals(canonical(expected), combined)
                val silence = ByteArray(44 + 32000)
                val silentDrafts = mutableListOf<String>()
                assertEquals("", DeviceSpeech.transcribe(context, choice, packets(silence)) { silentDrafts += it })
                // A short falling alarm can sound like a single spoken syllable.
                val alarm = ByteBuffer.allocate(10400 * 2).order(ByteOrder.LITTLE_ENDIAN)
                repeat(10400) { sample ->
                    val t = sample / 16000.0
                    alarm.putShort((950 * sin(2 * PI * (1600 * t - 312.5 * t * t))).toInt().toShort())
                }
                assertEquals("", DeviceSpeech.transcribe(context, choice, flowOf(alarm.array())) { silentDrafts += it })
                assertTrue(silentDrafts.isEmpty())
                val removed =
                    DeviceSpeech.transcribe(context, choice, packets(silence) { DeviceSpeech.remove(context) })
                assertEquals(null, removed)
            } finally {
                DeviceSpeech.remove(context)
            }
            assertEquals(null, DeviceSpeech.installed(context))
        }
    }
}
