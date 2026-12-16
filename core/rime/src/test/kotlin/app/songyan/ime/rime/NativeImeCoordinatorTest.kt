package app.songyan.ime.rime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeImeCoordinatorTest {
    private fun makeSnapshot(
        generation: Long,
        lmRescored: Boolean = false,
        rawInput: String = "64426",
        preedit: String = "ni hao",
        candidates: List<NativeImeCandidate> =
            listOf(
                NativeImeCandidate(
                    text = "\u4F60\u597D",
                    canonicalSyllables = "ni hao",
                    spanStart = 0,
                    spanEnd = 5,
                    score = 1.5f,
                ),
            ),
        railLocked: List<NativeImeRailItem> = emptyList(),
        railOptions: List<NativeImeRailItem> =
            listOf(
                NativeImeRailItem(spelling = "ni", syllableId = 1, spanStart = 0, spanEnd = 2),
            ),
    ): NativeImeSnapshot =
        NativeImeSnapshot(
            generation = generation,
            lmRescored = lmRescored,
            preedit = preedit,
            committedPrefix = "",
            rawInput = rawInput,
            commitText = "",
            cursorPos = preedit.length,
            allowedPacksMask = 0x03,
            hasMore = false,
            totalLoaded = candidates.size,
            candidates = candidates,
            railLocked = railLocked,
            railOptions = railOptions,
        )

    @Test
    fun stage1ImmediatePublishAndStage2CurrentAcceptance() {
        val scheduler = NativeImeTwoStageScheduler()
        val stage1 = makeSnapshot(generation = 5L, lmRescored = false)
        val decision = scheduler.acceptStage1(stage1)

        assertTrue(decision.shouldPublish)
        assertEquals(5L, decision.rescoreGeneration)
        assertEquals(5L, scheduler.displayedGeneration)

        assertEquals(5L, scheduler.beginPendingStage2())
        assertNull(scheduler.beginPendingStage2())
        assertTrue(scheduler.isStage2Current(5L))

        val stage2 = makeSnapshot(generation = 5L, lmRescored = true)
        assertTrue(scheduler.acceptStage2(stage2))
        assertTrue(scheduler.isStillValidForMainThreadDelivery(5L))
        assertFalse(scheduler.isStage2Current(5L))
        assertFalse(scheduler.acceptStage2(stage2))
    }

    @Test
    fun mainThreadBumpAfterAcceptStage2DropsMainThreadDelivery() {
        val scheduler = NativeImeTwoStageScheduler()
        assertEquals(5L, scheduler.acceptStage1(makeSnapshot(generation = 5L)).rescoreGeneration)
        assertEquals(5L, scheduler.beginPendingStage2())
        assertTrue(scheduler.acceptStage2(makeSnapshot(generation = 5L, lmRescored = true)))
        assertTrue(scheduler.isStillValidForMainThreadDelivery(5L))

        // Main-thread keydown arrives between acceptStage2 on engine dispatcher and Dispatchers.Main delivery.
        val bumped = scheduler.bumpGenerationFromMainThread(nativeGeneration = 6L)
        assertTrue(bumped >= 6L)
        assertFalse(scheduler.isStillValidForMainThreadDelivery(5L))
    }

    @Test
    fun rapidBurstMainThreadBumpDropsQueuedAndInFlightStage2() {
        val scheduler = NativeImeTwoStageScheduler()
        assertEquals(5L, scheduler.acceptStage1(makeSnapshot(generation = 5L)).rescoreGeneration)
        assertEquals(5L, scheduler.beginPendingStage2())

        val bumped = scheduler.bumpGenerationFromMainThread(nativeGeneration = 6L)
        assertTrue(bumped >= 6L)
        assertFalse(scheduler.isStage2Current(5L))
        assertFalse(scheduler.acceptStage2(makeSnapshot(generation = 5L, lmRescored = true)))

        assertEquals(7L, scheduler.acceptStage1(makeSnapshot(generation = 7L)).rescoreGeneration)
        scheduler.bumpGenerationFromMainThread(nativeGeneration = 8L)
        assertNull(scheduler.beginPendingStage2())
    }

    @Test
    fun latestWinsCoalescingDuringFastTyping() {
        val scheduler = NativeImeTwoStageScheduler()
        assertEquals(1L, scheduler.acceptStage1(makeSnapshot(generation = 1L)).rescoreGeneration)
        assertEquals(2L, scheduler.acceptStage1(makeSnapshot(generation = 2L)).rescoreGeneration)
        assertEquals(3L, scheduler.acceptStage1(makeSnapshot(generation = 3L)).rescoreGeneration)

        assertEquals(3L, scheduler.beginPendingStage2())
        assertNull(scheduler.beginPendingStage2())
        assertTrue(scheduler.acceptStage2(makeSnapshot(generation = 3L, lmRescored = true)))
        assertTrue(scheduler.isStillValidForMainThreadDelivery(3L))
    }

    @Test
    fun outOfOrderStage1IsRejectedAndRescoredNeverRegresses() {
        val scheduler = NativeImeTwoStageScheduler()
        val d10 = scheduler.acceptStage1(makeSnapshot(generation = 10L))
        assertTrue(d10.shouldPublish)
        assertEquals(10L, d10.rescoreGeneration)

        val d9 = scheduler.acceptStage1(makeSnapshot(generation = 9L))
        assertFalse(d9.shouldPublish)
        assertNull(d9.rescoreGeneration)
        assertEquals(10L, scheduler.displayedGeneration)

        assertEquals(10L, scheduler.beginPendingStage2())
        assertTrue(scheduler.acceptStage2(makeSnapshot(generation = 10L, lmRescored = true)))
        val regressed = scheduler.acceptStage1(makeSnapshot(generation = 10L, lmRescored = false))
        assertFalse(regressed.shouldPublish)
    }

    @Test
    fun bindUserActionBindsExactDisplayedGenerationAndCancelsStage2() {
        val scheduler = NativeImeTwoStageScheduler()
        assertEquals(4L, scheduler.acceptStage1(makeSnapshot(generation = 4L)).rescoreGeneration)
        assertEquals(4L, scheduler.beginPendingStage2())

        val bound = scheduler.bindUserActionToDisplayedGeneration(nativeGeneration = 5L)
        assertEquals(4L, bound)
        assertFalse(scheduler.isStage2Current(4L))
        assertFalse(scheduler.acceptStage2(makeSnapshot(generation = 4L, lmRescored = true)))
        assertFalse(scheduler.isStillValidForMainThreadDelivery(4L))
    }

    @Test
    fun sessionEpochResetRejectsStaleSessionCallbacks() {
        val scheduler = NativeImeTwoStageScheduler()
        val epoch1 = scheduler.sessionEpoch
        assertEquals(2L, scheduler.acceptStage1(makeSnapshot(generation = 2L), epoch = epoch1).rescoreGeneration)

        val epoch2 = scheduler.resetForNewSession(initialGeneration = 0L)
        assertNotEquals(epoch1, epoch2)
        assertNull(scheduler.beginPendingStage2(expectedEpoch = epoch1))
        assertFalse(scheduler.acceptStage2(makeSnapshot(generation = 2L, lmRescored = true), epoch = epoch1))
        assertFalse(scheduler.isStillValidForMainThreadDelivery(2L, epoch = epoch1))

        val fresh = scheduler.acceptStage1(makeSnapshot(generation = 1L), epoch = epoch2)
        assertTrue(fresh.shouldPublish)
        assertEquals(1L, fresh.rescoreGeneration)
    }

    @Test
    fun emptyOrDisabledLmSkipsStage2() {
        val scheduler = NativeImeTwoStageScheduler()
        assertFalse(NativeImeSnapshot.EMPTY.isComposing)
        val emptyDecision = scheduler.acceptStage1(NativeImeSnapshot.EMPTY)
        assertTrue(emptyDecision.shouldPublish)
        assertNull(emptyDecision.rescoreGeneration)

        val noLmDecision = scheduler.acceptStage1(makeSnapshot(generation = 2L), allowStage2 = false)
        assertTrue(noLmDecision.shouldPublish)
        assertNull(noLmDecision.rescoreGeneration)
    }

    @Test
    fun decodeNativeImeSnapshotUnpacksAllFieldsAndBoundsSafely() {
        val score0 = -2.25f
        val score1 = 4.75f
        val header =
            longArrayOf(
                42L, // generation
                1L, // lm_rescored
                6L, // cursor_pos
                3L, // allowed_packs
                1L, // has_more
                24L, // total_loaded
                2L, // candidate_count
                1L, // rail_locked_count
                2L, // rail_options_count
            )
        val candInts =
            intArrayOf(
                0,
                5,
                (1 shl 0) or (1 shl 3),
                score0.toBits(),
                0,
                2,
                (1 shl 1) or (1 shl 2) or (1 shl 4),
                score1.toBits(),
            )
        val railInts =
            intArrayOf(
                11,
                0,
                2,
                1, // locked: exact=true, fuzzy=false
                22,
                2,
                5,
                1, // option 0: exact=true
                33,
                2,
                5,
                2, // option 1: exact=false, fuzzy=true
            )
        val strings =
            arrayOf<String?>(
                "ni hao",
                "",
                "64426",
                "",
                "\u4F60\u597D",
                "ni hao",
                "hi",
                "hi",
                "ni",
                "hao",
                "gao",
            )

        val decoded = RimeNative.decodeNativeImeSnapshot(header, candInts, railInts, strings)
        assertNotNull(decoded)
        decoded!!
        assertEquals(42L, decoded.generation)
        assertTrue(decoded.lmRescored)
        assertEquals("ni hao", decoded.preedit)
        assertEquals("64426", decoded.rawInput)
        assertEquals(6, decoded.cursorPos)
        assertEquals(3, decoded.allowedPacksMask)
        assertTrue(decoded.hasMore)
        assertEquals(24, decoded.totalLoaded)

        assertEquals(2, decoded.candidates.size)
        assertEquals("\u4F60\u597D", decoded.candidates[0].text)
        assertEquals("ni hao", decoded.candidates[0].canonicalSyllables)
        assertEquals(score0, decoded.candidates[0].score, 0f)
        assertTrue(decoded.candidates[0].isSentence)
        assertFalse(decoded.candidates[0].isEnglish)
        assertTrue(decoded.candidates[0].isUserWord)

        assertEquals("hi", decoded.candidates[1].text)
        assertEquals(score1, decoded.candidates[1].score, 0f)
        assertTrue(decoded.candidates[1].isEnglish)
        assertTrue(decoded.candidates[1].isCodeSwitched)
        assertTrue(decoded.candidates[1].isTypoRepaired)

        assertEquals(1, decoded.railLocked.size)
        assertEquals("ni", decoded.railLocked[0].spelling)
        assertEquals(11, decoded.railLocked[0].syllableId)
        assertTrue(decoded.railLocked[0].isExact)
        assertFalse(decoded.railLocked[0].isFuzzy)

        assertEquals(2, decoded.railOptions.size)
        assertEquals("hao", decoded.railOptions[0].spelling)
        assertEquals("gao", decoded.railOptions[1].spelling)
        assertFalse(decoded.railOptions[1].isExact)
        assertTrue(decoded.railOptions[1].isFuzzy)

        // Short header / strings fail closed cleanly.
        assertNull(RimeNative.decodeNativeImeSnapshot(LongArray(2), IntArray(0), IntArray(0), emptyArray()))
    }
}
