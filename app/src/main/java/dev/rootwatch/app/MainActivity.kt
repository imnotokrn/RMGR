package dev.rootwatch.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.rootwatch.app.ui.AuditScreen
import dev.rootwatch.app.ui.BatteryScreen
import dev.rootwatch.app.ui.NetworkScreen
import dev.rootwatch.app.ui.RootWatchTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            RootWatchTheme {
                RootWatchApp()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RootWatchApp(vm: MainViewModel = viewModel()) {
    var tabIndex by rememberSaveable { mutableIntStateOf(0) }
    val snackbar = remember { SnackbarHostState() }

    val battery by vm.battery.collectAsStateWithLifecycle()
    val network by vm.network.collectAsStateWithLifecycle()
    val audit by vm.audit.collectAsStateWithLifecycle()

    // runs the shell commands each time the app comes to the foreground (debounced in the ViewModel)
    LifecycleEventEffect(Lifecycle.Event.ON_START) { vm.onAppOpened() }
    LaunchedEffect(Unit) { vm.messages.collect { snackbar.showSnackbar(it) } }

    val tab = Tab.entries[tabIndex]
    val loading = when (tab) {
        Tab.Battery -> battery.loading
        Tab.Network -> network.loading
        Tab.Audit -> audit.loading
    }
    val icons = listOf(Icons.Default.Info, Icons.AutoMirrored.Filled.List, Icons.Default.Lock)

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text("RootWatch") },
                    actions = {
                        IconButton(onClick = { vm.refresh(tab) }) {
                            Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                        }
                    },
                )
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth()) else Spacer(Modifier.height(4.dp))
            }
        },
        bottomBar = {
            NavigationBar {
                Tab.entries.forEachIndexed { i, t ->
                    NavigationBarItem(
                        selected = tabIndex == i,
                        onClick = { tabIndex = i },
                        icon = { Icon(icons[i], contentDescription = null) },
                        label = { Text(t.title) },
                    )
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when (tab) {
                Tab.Battery -> BatteryScreen(
                    state = battery,
                    onRetry = { vm.refresh(Tab.Battery) },
                    onReset = { vm.resetBattery() },
                )
                Tab.Network -> NetworkScreen(network, onRetry = { vm.refresh(Tab.Network) })
                Tab.Audit -> AuditScreen(audit, onRetry = { vm.refresh(Tab.Audit) })
            }
        }
    }
}
