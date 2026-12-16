package app.tapetruth.data

import android.content.Context
import android.os.Build
import app.tapetruth.network.DeviceIn
import app.tapetruth.network.OtpRequest
import app.tapetruth.network.OtpRequested
import app.tapetruth.network.OtpVerify
import app.tapetruth.network.TapeTruthApi
import app.tapetruth.network.TokenStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

data class SignedInUser(val id: String, val role: String, val orgId: String, val name: String, val phone: String, val deviceId: String)

/** Phone OTP login; registers this device's Keystore public key once per login (spec §8, §11). */
@Singleton
class Session @Inject constructor(
    @ApplicationContext ctx: Context,
    private val api: TapeTruthApi,
    private val tokens: TokenStore,
    private val signer: DeviceSigner,
) {
    private val prefs = ctx.getSharedPreferences("session", Context.MODE_PRIVATE)
    private val _user = MutableStateFlow(read())
    val user: StateFlow<SignedInUser?> = _user

    private fun read(): SignedInUser? {
        if (tokens.token == null) return null
        return SignedInUser(
            prefs.getString("id", null) ?: return null, prefs.getString("role", "")!!, prefs.getString("org", "")!!,
            prefs.getString("name", "")!!, prefs.getString("phone", "")!!, prefs.getString("device", null) ?: return null,
        )
    }

    suspend fun requestOtp(phone: String): OtpRequested = api.requestOtp(OtpRequest(phone))

    suspend fun verify(phone: String, code: String): SignedInUser {
        val r = api.verifyOtp(OtpVerify(phone, code))
        tokens.token = r.token
        val device = api.registerDevice(DeviceIn("${Build.MANUFACTURER} ${Build.MODEL}", signer.publicKeyPem())).deviceId
        prefs.edit().putString("id", r.user.id).putString("role", r.user.role).putString("org", r.user.orgId)
            .putString("name", r.user.name).putString("phone", phone).putString("device", device).apply()
        return read()!!.also { _user.value = it }
    }

    fun logout() {
        tokens.token = null
        prefs.edit().clear().apply()
        _user.value = null
    }
}
