package app.tapetruth.config

import android.content.Context
import android.os.Build
import app.tapetruth.measure.CardBatch
import app.tapetruth.measure.DeviceProfile
import app.tapetruth.measure.MeasureConfig
import app.tapetruth.network.TapeTruthApi
import app.tapetruth.verdict.Rule
import app.tapetruth.verdict.ThresholdSet
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/** Parsed, versioned server config (spec §1.6): thresholds, measure params, device profiles, card batches. */
data class AppConfig(
    val version: String,
    val thresholds: ThresholdSet,
    val measure: MeasureConfig,
    val profiles: Map<String, DeviceProfile>,
    val cards: Map<String, CardBatch>,
    val fetchedAtMs: Long,
) {
    /** Unknown device -> null -> "Device not calibrated" (spec §6.3). */
    fun profileForThisDevice(): DeviceProfile? = profiles[Build.MODEL]
    val ageDays get() = (System.currentTimeMillis() - fetchedAtMs) / 86_400_000L
    val stale get() = ageDays > MAX_AGE_DAYS

    companion object {
        const val MAX_AGE_DAYS = 7
    }
}

@Singleton
class ConfigRepository @Inject constructor(
    @ApplicationContext private val ctx: Context,
    private val api: TapeTruthApi,
) {
    private val cache = File(ctx.filesDir, "config.json")
    private val _config = MutableStateFlow(load())
    val config: StateFlow<AppConfig> = _config

    /** Pull latest config (app start + daily). Keeps the cached copy on any failure. */
    suspend fun refresh(): Result<AppConfig> = runCatching {
        val body = api.latestConfig().toString()
        val parsed = parse(body, System.currentTimeMillis())
        withContext(Dispatchers.IO) {
            File(ctx.filesDir, "config.json.tmp").apply { writeText(body) }.renameTo(cache)
        }
        parsed.also { _config.value = it }
    }

    private fun load(): AppConfig =
        if (cache.exists()) runCatching { parse(cache.readText(), cache.lastModified()) }.getOrNull() ?: bundled()
        else bundled()

    // Seed shipped in the APK (backend/config/latest.json) so a fresh install works offline; marked stale.
    private fun bundled() = parse(ctx.assets.open("latest.json").bufferedReader().readText(), 0L)

    companion object {
        fun parse(text: String, fetchedAtMs: Long): AppConfig {
            val o = Json.parseToJsonElement(text).jsonObject
            fun JsonObject.d(k: String) = getValue(k).jsonPrimitive.double
            fun JsonObject.s(k: String) = getValue(k).jsonPrimitive.content
            val t = o.getValue("thresholds").jsonObject
            val m = o.getValue("measure").jsonObject
            return AppConfig(
                version = o.s("version"),
                thresholds = ThresholdSet(t.s("version"), t.getValue("rules").jsonObject.mapValues { (_, r) ->
                    Rule(r.jsonObject.d("min_ra"), r.jsonObject.d("marginal_band"))
                }),
                measure = MeasureConfig(
                    m.d("target_observation_angle_deg"), m.d("distance_tolerance"), m.d("max_tilt_deg"),
                    m.d("max_saturated_fraction"), m.d("noise_floor"), m.d("max_diffuse_ratio"),
                    m.d("max_marker_shift_px"), m.d("min_sharpness"), m.getValue("min_tape_px").jsonPrimitive.int,
                    m.d("seg_fraction"), m.getValue("min_component_px").jsonPrimitive.int, m.d("min_aspect"),
                ),
                profiles = o.getValue("device_profiles").jsonArray.map { it.jsonObject }.associate { p ->
                    p.s("model") to DeviceProfile(
                        p.s("model"), p.d("flash_lens_offset_mm"), p.getValue("raw_supported").jsonPrimitive.boolean,
                        p.d("black_level"), p.d("white_level"),
                        p.getValue("gamma_curve").jsonArray.map { it.jsonArray[0].jsonPrimitive.double to it.jsonArray[1].jsonPrimitive.double },
                        p.d("geometry_correction"), p.getValue("version").jsonPrimitive.int,
                    )
                },
                cards = o.getValue("card_batches").jsonArray.map { it.jsonObject }.associate { c ->
                    c.s("batch_id") to CardBatch(c.s("batch_id"), c.d("patch_ra"), LocalDate.parse(c.s("expires_on")))
                },
                fetchedAtMs = fetchedAtMs,
            )
        }
    }
}
