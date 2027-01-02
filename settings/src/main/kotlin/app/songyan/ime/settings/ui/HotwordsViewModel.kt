package app.songyan.ime.settings.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.songyan.ime.settings.state.HotwordsActionResult
import app.songyan.ime.settings.state.HotwordsGateway
import app.songyan.ime.settings.state.HotwordsHolder
import app.songyan.ime.settings.state.HotwordsSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface HotwordsNotice {
    data class Updated(
        val entryCount: Int,
    ) : HotwordsNotice

    data object UpToDate : HotwordsNotice

    data class Failed(
        val message: String?,
    ) : HotwordsNotice
}

data class HotwordsUiState(
    val available: Boolean = false,
    val loading: Boolean = true,
    val syncing: Boolean = false,
    val snapshot: HotwordsSnapshot = HotwordsSnapshot(),
    val notice: HotwordsNotice? = null,
)

class HotwordsViewModel(
    private val gateway: HotwordsGateway = HotwordsHolder.current,
) : ViewModel() {
    private val mutable = MutableStateFlow(HotwordsUiState(available = gateway.available))
    val uiState: StateFlow<HotwordsUiState> = mutable.asStateFlow()

    init {
        reload()
    }

    fun reload() {
        if (!gateway.available) {
            mutable.update { it.copy(available = false, loading = false) }
            return
        }
        viewModelScope.launch {
            val snap = gateway.load()
            mutable.update { it.copy(available = true, loading = false, snapshot = snap) }
        }
    }

    fun syncNow() {
        if (!gateway.available || mutable.value.syncing) return
        mutable.update { it.copy(syncing = true, notice = null) }
        viewModelScope.launch {
            when (val res = gateway.syncNow()) {
                is HotwordsActionResult.Updated ->
                    mutable.update {
                        it.copy(
                            syncing = false,
                            snapshot = res.snapshot,
                            notice = HotwordsNotice.Updated(res.snapshot.entryCount),
                        )
                    }

                is HotwordsActionResult.UpToDate ->
                    mutable.update {
                        it.copy(
                            syncing = false,
                            snapshot = res.snapshot,
                            notice = HotwordsNotice.UpToDate,
                        )
                    }

                is HotwordsActionResult.Failed ->
                    mutable.update {
                        it.copy(
                            syncing = false,
                            notice = HotwordsNotice.Failed(res.message),
                        )
                    }
            }
        }
    }

    fun setEnabled(enabled: Boolean) {
        if (!gateway.available || mutable.value.syncing) return
        mutable.update { it.copy(syncing = true, notice = null) }
        viewModelScope.launch {
            when (val res = gateway.setEnabled(enabled)) {
                is HotwordsActionResult.Updated ->
                    mutable.update { it.copy(syncing = false, snapshot = res.snapshot) }

                is HotwordsActionResult.UpToDate ->
                    mutable.update { it.copy(syncing = false, snapshot = res.snapshot) }

                is HotwordsActionResult.Failed ->
                    mutable.update { it.copy(syncing = false, notice = HotwordsNotice.Failed(res.message)) }
            }
        }
    }

    fun setAutoSync(
        enabled: Boolean,
        wifiOnly: Boolean,
    ) {
        if (!gateway.available) return
        viewModelScope.launch {
            val snap = gateway.setAutoSync(enabled, wifiOnly)
            mutable.update { it.copy(snapshot = snap) }
        }
    }

    fun consumeNotice() {
        mutable.update { it.copy(notice = null) }
    }

    companion object {
        val Factory: ViewModelProvider.Factory =
            viewModelFactory {
                initializer { HotwordsViewModel(HotwordsHolder.current) }
            }
    }
}
