package app.songyan.ime.deploy

import app.songyan.ime.deploy.net.HotwordsFetchOutcome
import app.songyan.ime.deploy.net.HotwordsFetcher
import app.songyan.ime.deploy.net.LocalHotwords
import app.songyan.ime.packages.HotwordsContract
import app.songyan.ime.storage.GenerationPublisher
import app.songyan.ime.storage.HotwordsStore
import app.songyan.ime.storage.SourceIds
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** The hotwords sync as the :deploy process runs it, against a fake fetcher and the fake engine. */
class HotwordsSyncTest {
    private val storage = DeployFixtures.storage()
    private val runner = DeployFixtures.FakeRunner()
    private val publisher = GenerationPublisher(storage)
    private val store = HotwordsStore(storage)

    private var outcome: HotwordsFetchOutcome = HotwordsFetchOutcome.NotConfigured
    private var lastLocal: LocalHotwords? = null

    private val fetcher =
        object : HotwordsFetcher() {
            override fun fetchIfNewer(
                local: LocalHotwords,
                cancelled: () -> Boolean,
            ): HotwordsFetchOutcome {
                lastLocal = local
                return outcome
            }
        }

    private val coordinator = DeployFixtures.coordinator(storage, runner, DeployFixtures.assets())
    private val pipeline =
        DeployPipeline(storage, coordinator, SourceBuilder(DeployFixtures.assets()), hotwordsFetcher = fetcher)

    private val dict = "---\nname: dicts/songyan_hotwords\n...\n七日世界\tqi ri shi jie\t1\n".toByteArray()

    private fun updated(etag: String? = "\"v2\"") =
        HotwordsFetchOutcome.Updated(
            manifest =
                HotwordsContract.Manifest(
                    schemaVersion = 1,
                    id = "songyan_hotwords",
                    file = "songyan_hotwords.dict.yaml.gz",
                    updatedAt = "2026-12-08T00:00:00Z",
                    entryCount = 1,
                    dictSha256 = "zh2",
                    gzSha256 = "gz",
                    gzSizeBytes = 1,
                ),
            dictBytes = dict,
            etag = etag,
        )

    private suspend fun importSongyanPinyin() {
        DeployFixtures.pickSchemePackage(storage, "p", DeployFixtures.schemePackageFiles("songyan_pinyin", "松烟拼音"))
        val status = pipeline.run(DeployRequest("p", DeployMode.IMPORT_SCHEME))
        assertEquals(status.toString(), RequestState.SUCCEEDED, status.state)
    }

    private suspend fun sync() = pipeline.run(DeployRequest("s" + System.nanoTime(), DeployMode.SYNC_HOTWORDS))

    private fun hasDict(workDir: File) = File(workDir, HotwordsContract.DICT_RELATIVE_PATH).isFile

    @Test
    fun aDictionaryThatBreaksTheDeployIsRolledBackAndTheActiveGenerationStays() =
        runTest {
            importSongyanPinyin()
            val before = publisher.readActive()!!
            runner.failIf = ::hasDict
            outcome = updated()

            val status = sync()

            assertEquals(RequestState.FAILED, status.state)
            // Not silently the built-in package: the keyboard keeps what it had.
            assertEquals(before, publisher.readActive())
            assertNull(store.syncedDictFileOrNull())
            assertNull(store.read().dictSha256)
        }

    @Test
    fun aSuccessfulUpdateIsBuiltIntoANewGeneration() =
        runTest {
            importSongyanPinyin()
            val before = publisher.readActive()!!
            outcome = updated(etag = null)

            assertEquals(RequestState.SUCCEEDED, sync().state)

            assertTrue(runner.overlays.last().containsKey(HotwordsContract.DICT_RELATIVE_PATH))
            assertFalse(before.generation == publisher.readActive()!!.generation)
            // The response carried no ETag: an older one must not be kept for the new payload.
            assertNull(store.read().etag)
        }

    @Test
    fun anUpdateThatCommittedButWasNeverDeployedIsDeployedOnTheNextSync() =
        runTest {
            importSongyanPinyin()
            // The deploy process died after the files and metadata were committed.
            store.writeSyncedDict(dict, null) { it.copy(dictSha256 = "zh2", etag = "\"v2\"") }
            val stale = publisher.readActive()!!
            outcome = HotwordsFetchOutcome.NotModified("\"v2\"")

            val first = sync()

            assertEquals(RequestState.SUCCEEDED, first.state)
            assertNull(first.problem)
            assertTrue(runner.overlays.last().containsKey(HotwordsContract.DICT_RELATIVE_PATH))
            assertFalse(stale.generation == publisher.readActive()!!.generation)
            // Now the active generation matches the files: nothing more to do.
            val second = sync()
            assertEquals(DeployPipeline.UP_TO_DATE, second.problem)
        }

    @Test
    fun theFetcherIsToldOnlyAboutPayloadsThatStillExist() =
        runTest {
            store.update {
                it.copy(
                    dictSha256 = "zh",
                    enDictSha256 = "en",
                    etag = "\"v1\"",
                    updatedAt = "2026-12-01T00:00:00Z",
                )
            }
            outcome = HotwordsFetchOutcome.NotModified(null)

            sync()

            assertEquals(
                LocalHotwords(
                    null,
                    null,
                    "\"v1\"",
                    "2026-12-01T00:00:00Z",
                    recordedDictSha256 = "zh",
                    recordedEnDictSha256 = "en",
                ),
                lastLocal,
            )
        }

    @Test
    fun theShippedDictionaryDateIsTheFloorUntilSomethingIsSynced() =
        runTest {
            importSongyanPinyin()
            val sourceId = publisher.readActive()!!.sourceId
            File(storage.sourceDir(sourceId), HotwordsContract.DICT_RELATIVE_PATH).apply {
                parentFile!!.mkdirs()
                writeText("---\nname: dicts/songyan_hotwords\nversion: \"2026-12-08\"\n...\n")
            }
            outcome = HotwordsFetchOutcome.NotModified(null)

            sync()
            assertEquals(java.time.Instant.parse("2026-12-08T00:00:00Z"), lastLocal!!.shippedAt)

            store.update { it.copy(updatedAt = "2026-12-01T00:00:00Z") }
            sync()
            assertNull("a synced date is the floor, the header is not read", lastLocal!!.shippedAt)
        }

    @Test
    fun notModifiedRaisesTheStoredDateButNeverLowersIt() =
        runTest {
            store.update { it.copy(updatedAt = "2026-12-08T00:00:00Z") }

            outcome = HotwordsFetchOutcome.NotModified(null, "2026-12-09T00:00:00Z")
            sync()
            assertEquals("2026-12-09T00:00:00Z", store.read().updatedAt)

            outcome = HotwordsFetchOutcome.NotModified(null, "2026-12-01T00:00:00Z")
            sync()
            assertEquals("2026-12-09T00:00:00Z", store.read().updatedAt)

            outcome = HotwordsFetchOutcome.NotModified(null, null)
            sync()
            assertEquals("2026-12-09T00:00:00Z", store.read().updatedAt)
        }

    @Test
    fun anUpdateWithoutEnglishInstallsTheEmptyEnglishStubAndRecordsItsHash() =
        runTest {
            importSongyanPinyin()
            store.writeSyncedDict(
                dict,
                "old english".toByteArray(),
            ) { it.copy(dictSha256 = "zh1", enDictSha256 = "en1") }
            outcome = updated()

            assertEquals(RequestState.SUCCEEDED, sync().state)

            val stub = HotwordsContract.emptyEnStubDict()
            assertTrue(store.syncedEnDictFileOrNull()!!.readBytes().contentEquals(stub))
            assertEquals(HotwordsContract.sha256Hex(stub), store.read().enDictSha256)
            assertTrue(runner.overlays.last().containsKey(HotwordsContract.EN_DICT_RELATIVE_PATH))
        }

    @Test
    fun theStubHashRecordedForAManifestWithoutEnglishEndsTheSyncLoop() =
        runTest {
            val stubSha = HotwordsContract.sha256Hex(HotwordsContract.emptyEnStubDict())
            val manifest = updated().manifest
            assertEquals(
                HotwordsContract.FetchDecision.UP_TO_DATE,
                HotwordsContract.fetchDecision(manifest, manifest.dictSha256, stubSha, cached = true, floor = null),
            )
        }

    @Test
    fun redeployingWithoutTheBuiltInFallbackFailsAndKeepsTheActiveGeneration() =
        runTest {
            importSongyanPinyin()
            val before = publisher.readActive()!!
            runner.succeed = false

            assertTrue(coordinator.redeployActive(fallBackToBuiltin = false).isFailure)
            assertEquals(before, publisher.readActive())
        }

    @Test
    fun redeployingByDefaultFallsBackToTheBuiltInPackage() =
        runTest {
            importSongyanPinyin()
            runner.failIf = { it != storage.deployWorkDir(SourceIds.BUILTIN) }

            assertTrue(coordinator.redeployActive().isSuccess)
            assertEquals(SourceIds.BUILTIN, publisher.readActive()!!.sourceId)
        }

    @Test
    fun aStoreWriteFailureFailsTheRequestAndKeepsTheEarlierPayload() =
        runTest {
            importSongyanPinyin()
            store.writeSyncedDict(byteArrayOf(1), null) { it.copy(dictSha256 = "zh1") }
            val dir = storage.hotwordsDir
            dir.setWritable(false)
            try {
                assumeTrue(!dir.canWrite())
                outcome = updated()

                val status = sync()

                assertEquals(RequestState.FAILED, status.state)
                assertEquals(DeployPipeline.HOTWORDS_WRITE_FAILED, status.problem)
            } finally {
                dir.setWritable(true)
            }
            assertEquals("zh1", store.read().dictSha256)
            assertEquals(1, store.snapshot().dictBytes!!.size)
        }
}
