package app.songyan.ime.packages

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

class HotwordsFetchDecisionTest {
    private fun manifest(
        updatedAt: String,
        zh: String,
        en: String?,
    ) = HotwordsContract.Manifest(
        schemaVersion = 1,
        id = "songyan_hotwords",
        file = "z.gz",
        updatedAt = updatedAt,
        entryCount = 1,
        dictSha256 = zh,
        gzSha256 = "g",
        gzSizeBytes = 1,
        enFile = en?.let { "e.gz" },
        enEntryCount = en?.let { 1 },
        enDictSha256 = en,
        enGzSha256 = en?.let { "g" },
        enGzSizeBytes = en?.let { 1 },
    )

    private val floor = Instant.parse("2026-12-08T00:00:00Z")

    @Test
    fun differentFilesMustBeStrictlyNewerThanTheFloor() {
        fun decide(date: String) =
            HotwordsContract.fetchDecision(manifest(date, "new", "en"), "old", "en", cached = true, floor = floor)
        assertEquals(HotwordsContract.FetchDecision.ROLLBACK, decide("2026-12-08T00:00:00Z"))
        assertEquals(HotwordsContract.FetchDecision.ROLLBACK, decide("2026-12-07T00:00:00Z"))
        assertEquals(HotwordsContract.FetchDecision.DOWNLOAD, decide("2026-12-08T00:00:01Z"))
        assertEquals(
            HotwordsContract.FetchDecision.DOWNLOAD,
            HotwordsContract.fetchDecision(manifest("2020-01-01T00:00:00Z", "n", "e"), null, null, false, null),
        )
    }

    @Test
    fun sameFilesAreUpToDateOrFetchedAgainWhateverTheDate() {
        val same = manifest("2026-12-08T00:00:00Z", "AA", "bb")
        assertEquals(
            HotwordsContract.FetchDecision.UP_TO_DATE,
            HotwordsContract.fetchDecision(same, "aa", "BB", cached = true, floor = floor),
        )
        assertEquals(
            HotwordsContract.FetchDecision.DOWNLOAD,
            HotwordsContract.fetchDecision(same, "aa", "bb", cached = false, floor = floor),
        )
    }

    @Test
    fun aManifestWithoutEnglishMatchesOnlyTheEmptyEnglishStub() {
        val noEnglish = manifest("2026-12-09T00:00:00Z", "aa", null)
        assertEquals(
            HotwordsContract.FetchDecision.DOWNLOAD,
            HotwordsContract.fetchDecision(noEnglish, "aa", "old-english", cached = true, floor = null),
        )
        val stub = HotwordsContract.sha256Hex(HotwordsContract.emptyEnStubDict())
        assertEquals(
            HotwordsContract.FetchDecision.UP_TO_DATE,
            HotwordsContract.fetchDecision(noEnglish, "aa", stub, cached = true, floor = null),
        )
    }

    @Test
    fun versionDateReadsTheHeaderDay() {
        val header =
            "# Rime\n---\nname: dicts/songyan_hotwords\nversion: \"2026-12-08\"\nsort: by_weight\n...\n"
                .toByteArray()
        assertEquals(Instant.parse("2026-12-08T00:00:00Z"), HotwordsContract.versionDate(header))
        assertEquals(
            Instant.parse("2026-12-08T12:30:00Z"),
            HotwordsContract.versionDate("---\nversion: '2026-12-08T12:30:00Z'\n...\n".toByteArray()),
        )
    }

    @Test
    fun versionDateIsNullForTheDisabledStubOrAHeaderWithoutOne() {
        assertNull(HotwordsContract.versionDate(HotwordsContract.emptyStubDict()))
        assertNull(HotwordsContract.versionDate("---\nname: x\n...\nversion: \"2026-12-08\"\n".toByteArray()))
    }
}
