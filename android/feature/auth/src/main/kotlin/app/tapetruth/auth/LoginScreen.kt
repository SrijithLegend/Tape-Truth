package app.tapetruth.auth

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
                    else -> "No connection — login needs network once"
                }
            }
            state.update { it.copy(busy = false, error = err) }
        }
    }
}

@Composable
fun LoginScreen(onLoggedIn: () -> Unit, vm: LoginViewModel = hiltViewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Tape-Truth", style = MaterialTheme.typography.headlineLarge)
        Text("Sign in with your registered phone number.", style = MaterialTheme.typography.bodyMedium)
        OutlinedTextField(s.phone, vm::phone, Modifier.fillMaxWidth(), label = { Text("Phone") }, enabled = !s.codeSent,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone), singleLine = true)
        if (s.codeSent) {
            OutlinedTextField(s.code, vm::code, Modifier.fillMaxWidth(), label = { Text("6-digit code") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), singleLine = true)
            s.devCode?.let { Text("Dev server code: $it", color = MaterialTheme.colorScheme.tertiary) }
            Button({ vm.verify(onLoggedIn) }, Modifier.fillMaxWidth(), enabled = !s.busy && s.code.length == 6) { Text("Verify") }
            TextButton(vm::back) { Text("Change number") }
        } else {
            Button(vm::send, Modifier.fillMaxWidth(), enabled = !s.busy && s.phone.length >= 10) { Text("Send code") }
        }
        if (s.busy) CircularProgressIndicator()
        s.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}
