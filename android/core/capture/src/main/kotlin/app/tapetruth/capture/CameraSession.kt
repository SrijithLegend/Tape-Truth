package app.tapetruth.capture

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Surface
import app.tapetruth.measure.Frame
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** A luma frame plus the capture result that produced it. */
class TaggedFrame(val frame: Frame, val result: CaptureResult, val timestampNs: Long)

class CaptureSettings(val exposureNs: Long, val iso: Int, val whiteBalance: String, val focusDistance: Double)

class CapturedPair(val off: Frame, val on: Frame, val settings: CaptureSettings, val gapMs: Long)

class UnsupportedDevice(msg: String) : Exception(msg)

/**
 * Camera2 control for the measurement (spec §6.1 steps 2–3): live preview + analysis frames,
 * then exposure/ISO/WB/focus locked and a torch-OFF / torch-ON pair taken back to back.
 *
 * Uses the continuous torch (FLASH_MODE_TORCH), not the flash pulse: controllable everywhere,
 * no flash-sync timing. Frames are the YUV luma plane; linearisation uses the device profile's
 * gamma curve. ponytail: no RAW stream in the app (the lab capture app records RAW); add a
 * RAW_SENSOR reader when profiles show YUV gamma isn't stable enough.
 */
class CameraSession private constructor(
    private val device: CameraDevice,
    private val session: CameraCaptureSession,
    private val reader: ImageReader,
    private val preview: Surface,
    private val thread: HandlerThread,
    private val handler: Handler,
    val analysisSize: Size,
    /** Focal length in analysis-frame pixels, for distance estimation. */
    val focalPx: Double,
    val sensorOrientation: Int,
) {
    private val _frames = MutableSharedFlow<TaggedFrame>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    /** Every analysis frame, paired with its capture result. */
    val frames: SharedFlow<TaggedFrame> = _frames
    private val pendingFrames = ConcurrentHashMap<Long, Frame>()
    private val pendingResults = ConcurrentHashMap<Long, TotalCaptureResult>()
    @Volatile private var lastResult: TotalCaptureResult? = null

    private val callback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult) {
            lastResult = result
            val ts = result.get(CaptureResult.SENSOR_TIMESTAMP) ?: return
            pendingFrames.remove(ts)?.let { emit(it, result, ts) } ?: pendingResults.put(ts, result)
            if (pendingResults.size > 16) pendingResults.keys.sorted().take(8).forEach(pendingResults::remove)
        }
    }

    /** Most recent analysis frame (e.g. for plate OCR). */
    @Volatile var latest: TaggedFrame? = null
        private set

    private fun emit(f: Frame, r: CaptureResult, ts: Long) {
        val t = TaggedFrame(f, r, ts)
        latest = t
        _frames.tryEmit(t)
    }

    init {
        reader.setOnImageAvailableListener({ rd ->
            val img = rd.acquireNextImage() ?: return@setOnImageAvailableListener
            val ts = img.timestamp
            val plane = img.planes[0]
            val buf = plane.buffer
            val w = img.width
            val h = img.height
            val codes = IntArray(w * h)
            for (y in 0 until h) for (x in 0 until w) codes[y * w + x] = buf.get(y * plane.rowStride + x * plane.pixelStride).toInt() and 0xFF
            img.close()
            val f = Frame(w, h, codes)
            pendingResults.remove(ts)?.let { emit(f, it, ts) } ?: pendingFrames.put(ts, f)
            if (pendingFrames.size > 8) pendingFrames.keys.sorted().take(4).forEach(pendingFrames::remove)
        }, handler)
        startPreview()
    }

    private fun startPreview() {
        val req = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
            addTarget(preview); addTarget(reader.surface)
            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
        }.build()
        session.setRepeatingRequest(req, callback, handler)
    }

    /**
     * Lock settings from the current auto-exposure, then take the OFF/ON pair.
     * [exposureScale] leaves headroom for the torch return off retro material (calibration knob).
     */
    suspend fun capturePair(exposureScale: Double = 0.5, timeoutMs: Long = 4000): CapturedPair = withTimeout(timeoutMs) {
        val auto = lastResult ?: frames.first().let { lastResult!! }
        val exposure = ((auto.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 10_000_000L) * exposureScale).toLong()
        val iso = auto.get(CaptureResult.SENSOR_SENSITIVITY) ?: 100
        val focus = auto.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: 0f
        val gains = auto.get(CaptureResult.COLOR_CORRECTION_GAINS)
        fun manual(torch: Boolean) = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
            addTarget(preview); addTarget(reader.surface)
            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            set(CaptureRequest.SENSOR_EXPOSURE_TIME, exposure)
            set(CaptureRequest.SENSOR_SENSITIVITY, iso)
            set(CaptureRequest.CONTROL_AWB_LOCK, true)
            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            set(CaptureRequest.LENS_FOCUS_DISTANCE, focus)
            set(CaptureRequest.FLASH_MODE, if (torch) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
        }.build()

        try {
            session.setRepeatingRequest(manual(false), callback, handler)
            val off = frames.first { it.isManual() && it.result.get(CaptureResult.FLASH_STATE) != CaptureResult.FLASH_STATE_FIRED }
            session.setRepeatingRequest(manual(true), callback, handler)
            // First FIRED frame can still be mid-ramp on some LEDs: take the one after it.
            var fired = 0
            val on = frames.first { it.isManual() && it.result.get(CaptureResult.FLASH_STATE) == CaptureResult.FLASH_STATE_FIRED && ++fired == 2 }
            CapturedPair(
                off.frame, on.frame,
                CaptureSettings(exposure, iso, gains?.let { "${it.red},${it.greenEven},${it.greenOdd},${it.blue}" } ?: "locked", focus.toDouble()),
                (on.timestampNs - off.timestampNs) / 1_000_000,
            )
        } finally {
            startPreview()
        }
    }

    private fun TaggedFrame.isManual() = result.get(CaptureResult.CONTROL_AE_MODE) == CaptureResult.CONTROL_AE_MODE_OFF

    fun close() {
        runCatching { session.close() }
        runCatching { device.close() }
        reader.close()
        thread.quitSafely()
    }

    companion object {
        /** Opens the back camera with a torch. Caller holds CAMERA permission. */
        @SuppressLint("MissingPermission")
        suspend fun open(ctx: Context, previewTexture: SurfaceTexture): CameraSession {
            val mgr = ctx.getSystemService(CameraManager::class.java)
            val id = mgr.cameraIdList.firstOrNull { cid ->
                val c = mgr.getCameraCharacteristics(cid)
                c.get(CameraCharacteristics.LENS_FACING) == CameraMetadata.LENS_FACING_BACK &&
                    c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: throw UnsupportedDevice("No back camera with a torch")
            val ch = mgr.getCameraCharacteristics(id)
            val caps = ch.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
            if (CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR !in caps)
                throw UnsupportedDevice("This camera can't lock exposure (no MANUAL_SENSOR)")

            val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
            val size = map.getOutputSizes(ImageFormat.YUV_420_888)
                .filter { it.width * 3 == it.height * 4 && it.width <= 1600 }
                .maxByOrNull { it.width } ?: throw UnsupportedDevice("No 4:3 YUV stream")
            val previewSize = map.getOutputSizes(SurfaceTexture::class.java)
                .filter { it.width * 3 == it.height * 4 && it.width <= 1440 }
                .maxByOrNull { it.width } ?: size
            previewTexture.setDefaultBufferSize(previewSize.width, previewSize.height)

            // ponytail: assumes the 4:3 stream spans the full sensor width; use LENS_INTRINSIC_CALIBRATION
            // where present if profiles show a crop.
            val fMm = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)!!.first()
            val sensorW = ch.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)!!.width
            val focalPx = fMm / sensorW * size.width.toDouble()

            val thread = HandlerThread("camera").apply { start() }
            val handler = Handler(thread.looper)
            val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 6)
            val preview = Surface(previewTexture)

            val device = suspendCancellableCoroutine { cont ->
                mgr.openCamera(id, object : CameraDevice.StateCallback() {
                    override fun onOpened(d: CameraDevice) = cont.resume(d)
                    override fun onDisconnected(d: CameraDevice) { d.close(); if (cont.isActive) cont.resumeWithException(UnsupportedDevice("Camera disconnected")) }
                    override fun onError(d: CameraDevice, e: Int) { d.close(); if (cont.isActive) cont.resumeWithException(UnsupportedDevice("Camera error $e")) }
                }, handler)
            }
            @Suppress("DEPRECATION")
            val session = suspendCancellableCoroutine { cont ->
                device.createCaptureSession(listOf(preview, reader.surface), object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) = cont.resume(s)
                    override fun onConfigureFailed(s: CameraCaptureSession) = cont.resumeWithException(UnsupportedDevice("Camera session failed"))
                }, handler)
            }
            return CameraSession(device, session, reader, preview, thread, handler, size, focalPx,
                ch.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90)
        }
    }
}
