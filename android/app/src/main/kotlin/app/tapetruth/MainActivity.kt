package app.tapetruth

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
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
import app.tapetruth.ui.Asphalt
import app.tapetruth.ui.BigButton
import app.tapetruth.ui.BigOutlinedButton
import app.tapetruth.ui.Ground
import app.tapetruth.ui.Muted
import app.tapetruth.ui.Panel
import app.tapetruth.ui.StatusRow
import app.tapetruth.ui.TapeStripe
import app.tapetruth.ui.TapeTruthTheme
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
        // Asphalt status bar behind the top bars; each screen pads itself.
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(Asphalt.toArgb()))
        super.onCreate(savedInstanceState)
        setContent {
            TapeTruthTheme {
                Column(Modifier.fillMaxSize().background(Asphalt).statusBarsPadding()) {
                    Surface(Modifier.fillMaxSize().safeDrawingPadding(), color = Ground) { App() }
                }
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
        composable("history") { HistoryScreen(onBack = { nav.popBackStack() }) }
    }
}

private val ROLE = mapOf("inspector" to "Inspector", "supervisor" to "Supervisor", "fleet_owner" to "Fleet owner", "admin" to "Admin")

@Composable
private fun Home(vm: HomeViewModel, onInspect: () -> Unit, onHistory: () -> Unit, onLogout: () -> Unit) {
    val user by vm.session.user.collectAsStateWithLifecycle()
    val cfg by vm.config.collectAsStateWithLifecycle()
    val unsynced by vm.unsynced.collectAsStateWithLifecycle()
    val calibrated = cfg.profileForThisDevice() != null
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Column(Modifier.fillMaxWidth().background(Asphalt).padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 24.dp)) {
            Text("Tape-Truth", color = Color(0xFFA9B6BF), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(16.dp))
            Text(user?.let { it.name.ifBlank { it.phone } } ?: "", color = Color.White, style = MaterialTheme.typography.headlineMedium)
            user?.let { Text(ROLE[it.role] ?: it.role, color = Color(0xFFA9B6BF)) }
        }
        TapeStripe(height = 10.dp, segment = 16.dp)

        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            BigButton("Start inspection", onInspect, enabled = calibrated)
            BigOutlinedButton("Past inspections", onHistory)

            Text("This phone", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleMedium)
            Panel {
                StatusRow(
                    if (unsynced == 0) true else null,
                    if (unsynced == 0) "All records uploaded" else "$unsynced ${if (unsynced == 1) "record" else "records"} waiting to upload",
                    if (unsynced == 0) null else "They upload automatically when there's a connection.",
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                StatusRow(
                    calibrated,
                    if (calibrated) "Calibrated" else "Not calibrated",
                    if (calibrated) "${Build.MODEL} has a device profile." else "${Build.MODEL} has no device profile, so measuring is blocked. Ask an admin to add it.",
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                StatusRow(
                    !cfg.stale,
                    if (cfg.stale) "Rules are ${cfg.ageDays} days old" else "Rules up to date",
                    if (cfg.stale) "Connect to the internet to refresh thresholds and the card list." else "${cfg.thresholds.version}, config ${cfg.version}",
                )
            }
            TextButton(onLogout, Modifier.padding(top = 8.dp)) { Text("Sign out", color = Muted) }
        }
    }
}
