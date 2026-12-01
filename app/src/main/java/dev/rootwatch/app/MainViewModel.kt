package dev.rootwatch.app

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.rootwatch.app.data.AppResolver
import dev.rootwatch.app.data.AuditReport
import dev.rootwatch.app.data.BatteryReport
import dev.rootwatch.app.data.Connection
import dev.rootwatch.app.data.Repository
import dev.rootwatch.app.data.TabState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class Tab(val title: String) { Battery("Battery"), Network("Network"), Audit("Audit") }

/**
 * Shell commands only run from here, and only when the app opens or the user taps Refresh/Reset.
 * No services, receivers, workers or alarms exist anywhere in the app.
 */
class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val resolver = AppResolver(app)
    private val shellLock = Mutex()
    private var lastAutoRefresh = 0L

    private val _battery = MutableStateFlow(TabState<BatteryReport>())
    val battery: StateFlow<TabState<BatteryReport>> = _battery.asStateFlow()

    private val _network = MutableStateFlow(TabState<List<Connection>>())
    val network: StateFlow<TabState<List<Connection>>> = _network.asStateFlow()

    private val _audit = MutableStateFlow(TabState<AuditReport>())
    val audit: StateFlow<TabState<AuditReport>> = _audit.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    /** Called when the app comes to the foreground. Debounced so a rotation does not rerun everything. */
    fun onAppOpened() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastAutoRefresh < 3_000) return
        lastAutoRefresh = now
        Tab.entries.forEach { refresh(it) }
    }

    fun refresh(tab: Tab) {
        when (tab) {
            Tab.Battery -> load(_battery) { Repository.loadBattery(resolver) }
            Tab.Network -> load(_network) { Repository.loadNetwork(resolver) }
            Tab.Audit -> load(_audit) { Repository.loadAudit(resolver) }
        }
    }

    fun resetBattery() {
        viewModelScope.launch {
            val result = shellLock.withLock {
                runCatching {
                    Repository.ensureRoot()
                    Repository.resetBattery()
                }
            }
            result
                .onSuccess {
                    _messages.tryEmit(if (it.ok) "Battery stats reset" else "Reset failed: ${it.errorText()}")
                }
                .onFailure {
                    if (it is CancellationException) throw it
                    _messages.tryEmit(it.message ?: "Reset failed")
                }
            refresh(Tab.Battery)
        }
    }

    private fun <T> load(flow: MutableStateFlow<TabState<T>>, block: suspend () -> T) {
        flow.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            val result = shellLock.withLock {
                runCatching {
                    Repository.ensureRoot()
                    withContext(Dispatchers.Default) { block() }
                }
            }
            result
                .onSuccess { flow.value = TabState(loading = false, data = it, error = null) }
                .onFailure {
                    if (it is CancellationException) throw it
                    flow.value = TabState(
                        loading = false,
                        data = null,
                        error = it.message ?: it.javaClass.simpleName,
                    )
                }
        }
    }
}
