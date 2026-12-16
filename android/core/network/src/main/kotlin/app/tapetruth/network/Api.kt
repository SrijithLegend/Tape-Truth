package app.tapetruth.network

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import okhttp3.RequestBody
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path

/** Backend contract (spec §10.1); see backend/api/main.py. */
interface TapeTruthApi {
    @POST("auth/otp/request") suspend fun requestOtp(@Body body: OtpRequest): OtpRequested
    @POST("auth/otp/verify") suspend fun verifyOtp(@Body body: OtpVerify): LoginResponse
    @POST("devices") suspend fun registerDevice(@Body body: DeviceIn): DeviceRegistered
    @GET("config/latest") suspend fun latestConfig(): JsonObject
    @GET("cards/{batchId}") suspend fun card(@Path("batchId") batchId: String): CardStatus
    @POST("inspections") suspend fun createInspection(@Body body: InspectionUpload): InspectionCreated
    @POST("inspections/{id}/complete") suspend fun complete(@Path("id") id: String): Completed
}

@Serializable data class OtpRequest(val phone: String)
@Serializable data class OtpRequested(val sent: Boolean, @SerialName("dev_code") val devCode: String? = null)
@Serializable data class OtpVerify(val phone: String, val code: String)
@Serializable data class UserDto(val id: String, val role: String, @SerialName("org_id") val orgId: String, val name: String = "")
@Serializable data class LoginResponse(val token: String, val user: UserDto)
@Serializable data class DeviceIn(val model: String, @SerialName("public_key_pem") val publicKeyPem: String)
@Serializable data class DeviceRegistered(@SerialName("device_id") val deviceId: String)
@Serializable data class CardStatus(
    @SerialName("batch_id") val batchId: String,
    val valid: Boolean,
    @SerialName("patch_ra") val patchRa: Double? = null,
    @SerialName("expires_on") val expiresOn: String? = null,
    val reason: String? = null,
)
@Serializable data class InspectionUpload(
    val record: String,
    @SerialName("record_hash") val recordHash: String,
    val signature: String,
    @SerialName("device_id") val deviceId: String,
)
@Serializable data class FrameUrls(val off: String, val on: String)
@Serializable data class InspectionCreated(
    val id: String,
    val status: String,
    @SerialName("server_received_at") val serverReceivedAt: String,
    @SerialName("upload_urls") val uploadUrls: Map<String, FrameUrls> = emptyMap(),
)
@Serializable data class Completed(val id: String, val status: String)

/** PUT to a presigned URL. Separate client: an Authorization header would break S3 signatures. */
interface FrameUploader {
    suspend fun put(url: String, body: RequestBody)
}
