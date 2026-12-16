package app.tapetruth

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import app.tapetruth.auth.LoginScreen
import app.tapetruth.config.ConfigRepository
import app.tapetruth.data.InspectionRepository
import app.tapetruth.data.Session
import app.tapetruth.history.HistoryScreen
import app.tapetruth.inspect.InspectScreen
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class HomeViewModel @Inject constructor(
    val session: Session,
    private val configRepo: ConfigRepository,
    repo: InspectionRepository,
) : ViewModel() {
    val config = configRepo.config
    val unsynced = repo.unsyncedCount().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    /** Config on app start (spec §10.2); daily refresh runs in WorkManager. */
    fun refreshConfig() = viewModelScope.launch { configRepo.refresh() }
}

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize().safeDrawingPadding()) { App() }
            }
        }
    }
}

@Composable
private fun App(home: HomeViewModel = hiltViewModel()) {
    val nav = rememberNavController()
    val user by home.session.user.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { home.refreshConfig() }
    NavHost(nav, startDestination = if (user == null) "login" else "home") {
        composable("login") { LoginScreen(onLoggedIn = { nav.navigate("home") { popUpTo("login") { inclusive = true } } }) }
        composable("home") {
            Home(home, onInspect = { nav.navigate("inspect") }, onHistory = { nav.navigate("history") },
                onLogout = { home.session.logout(); nav.navigate("login") { popUpTo("home") { inclusive = true } } })
        }
        composable("inspect") { InspectScreen(onDone = { nav.popBackStack() }) }
        composable("history") { HistoryScreen() }
    }
}

@Composable
private fun Home(vm: HomeViewModel, onInspect: () -> Unit, onHistory: () -> Unit, onLogout: () -> Unit) {
    val user by vm.session.user.collectAsStateWithLifecycle()
    val cfg by vm.config.collectAsStateWithLifecycle()
    val unsynced by vm.unsynced.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Tape-Truth", style = MaterialTheme.typography.headlineLarge)
        user?.let { Text("${it.name.ifBlank { it.phone }} · ${it.role}") }
        Button(onInspect, Modifier.fillMaxWidth()) { Text("New inspection") }
        OutlinedButton(onHistory, Modifier.fillMaxWidth()) { Text("History") }
        Text(if (unsynced == 0) "All records uploaded" else "$unsynced record(s) waiting to upload")
        Text("Config ${cfg.version} · thresholds ${cfg.thresholds.version}" + if (cfg.stale) " · STALE (${cfg.ageDays} d)" else "",
            color = if (cfg.stale) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.bodySmall)
        if (cfg.profileForThisDevice() == null) Text("This phone isn't calibrated yet — measurements are blocked.", color = MaterialTheme.colorScheme.error)
        TextButton(onLogout) { Text("Sign out") }
    }
}
