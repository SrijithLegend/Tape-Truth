package app.tapetruth.capture

import app.tapetruth.measure.Frame
import app.tapetruth.measure.Pt
import org.opencv.android.OpenCVLoader
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.objdetect.ArucoDetector
import org.opencv.objdetect.Objdetect
import org.opencv.objdetect.QRCodeDetector

/**
 * ArUco + batch-QR detection on a luma frame. The only OpenCV user: everything after
 * detection is plain math in :core:measure, shared with the lab tooling.
 * Not thread-safe; use one instance per analysis thread.
 */
class MarkerDetector {
    init {
        check(OpenCVLoader.initLocal()) { "OpenCV failed to load" }
    }

    private val aruco = ArucoDetector(Objdetect.getPredefinedDictionary(Objdetect.DICT_4X4_50))
    private val qr = QRCodeDetector()

    private fun mat(f: Frame) = Mat(f.height, f.width, CvType.CV_8UC1).apply {
        put(0, 0, ByteArray(f.codes.size) { f.codes[it].toByte() })
    }

    /** id -> 4 corners in ArUco order. Only the card's ids (0..3) are kept. */
    fun markers(f: Frame): Map<Int, List<Pt>> {
        val m = mat(f)
        val corners = ArrayList<Mat>()
        val ids = Mat()
        aruco.detectMarkers(m, corners, ids)
        val out = HashMap<Int, List<Pt>>()
        for (i in 0 until ids.rows()) {
            val id = ids.get(i, 0)[0].toInt()
            if (id !in 0..3) continue
            val c = corners[i]
            out[id] = (0 until 4).map { k -> c.get(0, k).let { Pt(it[0], it[1]) } }
        }
        m.release(); ids.release(); corners.forEach { it.release() }
        return out
    }

    /** Batch ID from the card's QR, or null. */
    fun batchId(f: Frame): String? {
        val m = mat(f)
        return qr.detectAndDecode(m).also { m.release() }.takeIf { it.isNotBlank() }
    }
}
