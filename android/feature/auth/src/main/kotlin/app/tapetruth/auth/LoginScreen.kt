package app.tapetruth.auth

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import app.tapetruth.ui.Asphalt
import app.tapetruth.ui.BigButton
import app.tapetruth.ui.Muted
import app.tapetruth.ui.TapeStripe
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.tapetruth.data.Session
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import retrofit2.HttpException
import javax.inject.Inject

data class LoginState(
    val phone: String = "+91",
    val code: String = "",
    val codeSent: Boolean = false,
    val devCode: String? = null,
    val busy: Boolean = false,
    val error: String? = null,
)

@HiltViewModel
class LoginViewModel @Inject constructor(private val session: Session) : ViewModel() {
    val state = MutableStateFlow(LoginState())

    fun phone(v: String) = state.update { it.copy(phone = v.filter { c -> c.isDigit() || c == '+' }, error = null) }
    fun code(v: String) = state.update { it.copy(code = v.filter(Char::isDigit).take(6), error = null) }
    fun back() = state.update { it.copy(codeSent = false, code = "", devCode = null) }

    fun send() = run { val r = session.requestOtp(state.value.phone); state.update { it.copy(codeSent = true, devCode = r.devCode) } }
    fun verify(onDone: () -> Unit) = run { session.verify(state.value.phone, state.value.code); onDone() }

    private fun run(block: suspend () -> Unit) {
        state.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            val err = runCatching { block() }.exceptionOrNull()?.let {
                when {
                    it is HttpException && it.code() == 401 -> "Wrong or expired code"
                    it is HttpException -> "Server error ${it.code()}"
                    else -> "No connection. Signing in needs the internet once."
                }
            }
            state.update { it.copy(busy = false, error = err) }
        }
    }
}

@Composable
fun LoginScreen(onLoggedIn: () -> Unit, vm: LoginViewModel = hiltViewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Column(Modifier.fillMaxWidth().background(Asphalt).padding(start = 24.dp, end = 24.dp, top = 28.dp, bottom = 32.dp)) {
            Text("Tape-Truth", color = Color(0xFFA9B6BF), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(40.dp))
            Text("Check reflective tape with your phone.", color = Color.White, style = MaterialTheme.typography.headlineMedium)
        }
        TapeStripe(height = 14.dp, segment = 20.dp)

        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (s.codeSent) {
                Text("Enter the code", style = MaterialTheme.typography.headlineSmall)
                Text("We sent a 6-digit code to ${s.phone}.", color = Muted)
                s.devCode?.let {
                    Surface(color = Color(0xFFFFF7D6), shape = MaterialTheme.shapes.small, border = BorderStroke(1.dp, Color(0xFFECD27A))) {
                        Text("Test server, no SMS sent. Your code is $it", Modifier.fillMaxWidth().padding(12.dp), fontWeight = FontWeight.Bold)
                    }
                }
                OutlinedTextField(s.code, vm::code, Modifier.fillMaxWidth(), label = { Text("Code") },
                    textStyle = MaterialTheme.typography.titleLarge.copy(letterSpacing = 6.sp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), singleLine = true)
                BigButton(if (s.busy) "Checking…" else "Sign in", { vm.verify(onLoggedIn) }, enabled = !s.busy && s.code.length == 6)
                TextButton(vm::back) { Text("Use a different number") }
            } else {
                Text("Sign in", style = MaterialTheme.typography.headlineSmall)
                Text("Use the phone number your organisation registered for you.", color = Muted)
                OutlinedTextField(s.phone, vm::phone, Modifier.fillMaxWidth(), label = { Text("Phone number") },
                    textStyle = MaterialTheme.typography.titleMedium,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone), singleLine = true)
                BigButton(if (s.busy) "Sending…" else "Send code", vm::send, enabled = !s.busy && s.phone.length >= 10)
            }
            s.error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold) }
        }
    }
}
