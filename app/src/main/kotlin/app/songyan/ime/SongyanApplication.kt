package app.songyan.ime

import android.app.Application
import android.os.StrictMode
import app.songyan.ime.addons.AddonRegistryHolder
import app.songyan.ime.addons.AddonSettingsGatewayImpl
import app.songyan.ime.addons.createAddonRegistry
import app.songyan.ime.appearance.AppearanceRepository
import app.songyan.ime.content.DiagnosticsGatewayImpl
import app.songyan.ime.content.DictionaryImportGatewayImpl
import app.songyan.ime.content.EngineFeaturesGatewayImpl
import app.songyan.ime.content.EngineOptionsGatewayImpl
import app.songyan.ime.content.HotwordsGatewayImpl
import app.songyan.ime.content.LearningBackupGatewayImpl
import app.songyan.ime.content.LinkDownloadGatewayImpl
import app.songyan.ime.content.SchemeImportGatewayImpl
import app.songyan.ime.content.SongyanPinyinGatewayImpl
import app.songyan.ime.content.StoredSourcesGatewayImpl
import app.songyan.ime.content.VoiceModelDownloadGatewayImpl
import app.songyan.ime.deploy.RimeDeployRunner
import app.songyan.ime.engine.EngineOwnership
import app.songyan.ime.engine.PublishedEngineFactory
import app.songyan.ime.ime.DisplayFonts
import app.songyan.ime.learning.LearningBackupService
import app.songyan.ime.learning.LearningSnapshots
import app.songyan.ime.script.ScriptHostCapability
import app.songyan.ime.script.ScriptProxyRegistry
import app.songyan.ime.script.ScriptRegistryHolder
import app.songyan.ime.settings.state.AddonSettingsHolder
import app.songyan.ime.settings.state.DiagnosticsHolder
import app.songyan.ime.settings.state.DictionaryImportHolder
import app.songyan.ime.settings.state.EngineFeaturesHolder
import app.songyan.ime.settings.state.EngineOptionsHolder
import app.songyan.ime.settings.state.FontGatewayHolder
import app.songyan.ime.settings.state.HotwordsHolder
import app.songyan.ime.settings.state.LearningBackupHolder
import app.songyan.ime.settings.state.LinkDownloadHolder
import app.songyan.ime.settings.state.RimeConfigHolder
import app.songyan.ime.settings.state.SchemeImportHolder
import app.songyan.ime.settings.state.SettingsAppStateHolder
import app.songyan.ime.settings.state.SettingsPreferencesHolder
import app.songyan.ime.settings.state.SongyanPinyinHolder
import app.songyan.ime.settings.state.StoredSourcesHolder
import app.songyan.ime.settings.state.VoiceModelDownloadHolder
import app.songyan.ime.state.AppSettingsPreferences
import app.songyan.ime.state.AppSettingsStateSource
import app.songyan.ime.state.localizedContext
import app.songyan.ime.storage.AppStorage
import app.songyan.ime.storage.GenerationPublisher
import app.songyan.ime.storage.SourceCatalog
import app.songyan.ime.storage.SourceIds
import app.songyan.ime.storage.SourceKind
import app.songyan.ime.userconfig.RimeConfigGatewayImpl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

class SongyanApplication : Application() {
    lateinit var storage: AppStorage
        private set

    /** librime's `app_name`: must start with "rime." so old logs are recycled. */
    val rimeAppName: String = "rime.songyan"

    /** Applied keyboard appearance; owns loading so no Context ever lives in a static field. */
    val appearanceRepository: AppearanceRepository by lazy { AppearanceRepository.create(this, storage) }

    /** The layout catalog: settings edit it, the keyboard draws from it. */
    val layoutRepository: app.songyan.ime.layout.LayoutRepository by lazy {
        app.songyan.ime.layout.LayoutRepository
            .create(this, storage)
    }

    /** Preferences shared by the keyboard and settings screen. */
    val keyboardPreferences: app.songyan.ime.prefs.KeyboardPreferences by lazy {
        app.songyan.ime.prefs
            .KeyboardPreferences(this)
    }

    /** Imported fonts and the display font choices; the keyboard and the settings share it. */
    val fontStore: app.songyan.ime.fonts.FontStore by lazy {
        app.songyan.ime.fonts
            .FontStore(this, keyboardPreferences, storage.fontsDir)
    }

    /**
     * Full-deploy runner used by the :deploy process. Installed during
     * [onCreate] once the engine library is linked into the app.
     */
    var rimeDeployRunner: RimeDeployRunner? = null
        private set

    /**
     * Who may have a librime engine open in this (the input method's) process: the keyboard's
     * runtime, or learning-backup work that sets the keyboard's engine aside meanwhile.
     */
    val engineOwnership: EngineOwnership = EngineOwnership()

    /** Learning backup, import and merge; runs in this process with [engineOwnership]. */
    val learningBackupService: LearningBackupService by lazy {
        LearningBackupService(
            storage = storage,
            publisher = GenerationPublisher(storage),
            ownership = engineOwnership,
            engine =
                app.songyan.ime.rime.RimeBindings
                    .learningEngine(rimeAppName, BuildConfig.VERSION_NAME),
            sourceName = ::sourceDisplayName,
        )
    }

    /** Rotating automatic copies of the learning data; the keyboard takes one at a quiet moment. */
    val learningSnapshots: LearningSnapshots by lazy { LearningSnapshots(storage, learningBackupService) }

    /** IME-process engine factory for the published generation; null until bindings exist. */
    var publishedEngineFactory: PublishedEngineFactory? = null
        private set

    override fun onCreate() {
        super.onCreate()
        // Directory creation happens on the IO paths that own each directory (deploy,
        // publication, repositories); doing it here would write to disk on the main thread.
        storage = AppStorage(filesDir)
        // The script host lives in the app's processes; the proxy process itself must not install a
        // registry that would bind back into itself. Creating this object is cheap (no I/O, no
        // process, no engine): it only answers once asked, and catalog reads stay on the cache.
        // The input method offers text tools and records audio for voice input, so scripts that
        // declare `@input audio` are runnable here (their `availableOnThisHost` comes from this set).
        if (isMainProcess()) {
            ScriptRegistryHolder.install(
                ScriptProxyRegistry(
                    this,
                    setOf(ScriptHostCapability.TEXT, ScriptHostCapability.AUDIO),
                ),
            )
        }
        rimeDeployRunner = createRimeDeployRunner()
        publishedEngineFactory = createPublishedEngineFactory()
        if (BuildConfig.DEBUG) {
            StrictMode.setThreadPolicy(
                StrictMode.ThreadPolicy
                    .Builder()
                    .detectDiskReads()
                    .detectDiskWrites()
                    .detectNetwork()
                    .penaltyLog()
                    .build(),
            )
            StrictMode.setVmPolicy(
                StrictMode.VmPolicy
                    .Builder()
                    .detectLeakedClosableObjects()
                    .detectLeakedRegistrationObjects()
                    .penaltyLog()
                    .build(),
            )
        }
        // AndroidX DataStore is not multi-process safe and the :deploy process needs neither the
        // appearance nor the settings graph, so only the main process builds it. The appearance
        // repository is touched here so the asynchronous load starts before the IME service exists.
        if (isMainProcess()) {
            appearanceRepository
            layoutRepository
            SettingsAppStateHolder.install(AppSettingsStateSource(this, storage))
            SettingsPreferencesHolder.install(AppSettingsPreferences(this))
            FontGatewayHolder.install(fontStore)
            // The settings previews draw with the keyboard's views, which read the shared typefaces;
            // the keyboard itself applies the same choice and redraws when it changes.
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                fontStore.displayFonts.collect { DisplayFonts.configure(it) }
            }
            // A layout edit can regroup a keyboard's letters; the deploy request follows the catalog.
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                app.songyan.ime.ime.KeyboardLayoutCatalog.snapshot
                    .drop(1)
                    .collect { keyboardPreferences.refreshCompanionRequests() }
            }
            // Imports and source switches are settings actions only; the work itself (including any
            // download) runs in the :deploy process.
            DictionaryImportHolder.install(DictionaryImportGatewayImpl(this, storage))
            SchemeImportHolder.install(
                SchemeImportGatewayImpl(this, storage, learningService = { learningBackupService }),
            )
            StoredSourcesHolder.install(StoredSourcesGatewayImpl(this, storage))
            EngineFeaturesHolder.install(EngineFeaturesGatewayImpl(this, storage))
            SongyanPinyinHolder.install(SongyanPinyinGatewayImpl(this, storage))
            VoiceModelDownloadHolder.install(VoiceModelDownloadGatewayImpl(this, storage))
            HotwordsHolder.install(HotwordsGatewayImpl(this, storage))
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                val hw =
                    app.songyan.ime.storage
                        .HotwordsStore(storage)
                        .read()
                if (hw.enabled && hw.autoSyncEnabled) {
                    app.songyan.ime.deploy.HotwordsSyncJobService
                        .schedule(this@SongyanApplication, hw.wifiOnly)
                } else {
                    app.songyan.ime.deploy.HotwordsSyncJobService
                        .cancel(this@SongyanApplication)
                }
            }
            EngineOptionsHolder.install(EngineOptionsGatewayImpl(storage))
            LinkDownloadHolder.install(LinkDownloadGatewayImpl(this, storage))
            RimeConfigHolder.install(RimeConfigGatewayImpl(this, storage))
            DiagnosticsHolder.install(DiagnosticsGatewayImpl(this, storage))
            // External addons: the Extensions page and the keyboard share this process, so one registry
            // serves both. Warming only reads the cached handshakes; binding happens on the page's
            // scan and when the user runs a tool.
            val addons = createAddonRegistry(this)
            AddonRegistryHolder.install(addons)
            AddonSettingsHolder.install(AddonSettingsGatewayImpl(addons))
            addons.warm()
            LearningBackupHolder.install(
                LearningBackupGatewayImpl(
                    this,
                    learningBackupService,
                    GenerationPublisher(storage),
                    ::sourceDisplayName,
                    learningSnapshots,
                ),
            )
        }
    }

    /** The name settings shows for a stored source; read from its manifest, so call off the main thread. */
    private fun sourceDisplayName(sourceId: String): String {
        val manifest = SourceCatalog(storage).read(sourceId)
        return when {
            manifest?.kind == SourceKind.BUILTIN || sourceId == SourceIds.BUILTIN ->
                localizedContext(this).getString(R.string.source_builtin_name)
            manifest != null && manifest.displayName.isNotBlank() -> manifest.displayName
            else -> manifest?.schemes?.firstOrNull()?.schemaId ?: sourceId
        }
    }

    /** Whether this process is the app's main process (the one that hosts the IME and the UI). */
    private fun isMainProcess(): Boolean = currentProcessName() == packageName

    private fun currentProcessName(): String = getProcessName()

    /**
     * Returns null until the native engine is part of the build; the deploy
     * service reports the failure instead of crashing the process.
     */
    private fun createRimeDeployRunner(): RimeDeployRunner? =
        app.songyan.ime.rime.RimeBindings
            .deployRunner()

    /** Wired to the prebuilt engine once :core:rime is linkable in this build. */
    private fun createPublishedEngineFactory(): PublishedEngineFactory? =
        app.songyan.ime.rime.RimeBindings
            .engineFactory(storage.optionsDir)
}
