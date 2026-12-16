package app.tapetruth.measure

/** Reference card geometry in millimetres. Mirrors validation/analysis/tapetruth/card.py. */
object Card {
    const val WIDTH_MM = 200.0
    const val HEIGHT_MM = 130.0
    const val MARKER_MM = 30.0
    const val PATCH_INSET = 0.1
    const val CARD_MARGIN_MM = 5.0

    /** id -> top-left corner. Ids in order TL, TR, BR, BL (ArUco DICT_4X4_50). */
    val MARKERS = sortedMapOf(0 to Pt(10.0, 10.0), 1 to Pt(160.0, 10.0), 2 to Pt(160.0, 90.0), 3 to Pt(10.0, 90.0))
    val RETRO_PATCH = Rect(25.0, 48.0, 95.0, 82.0)
    val DIFFUSE_PATCH = Rect(105.0, 48.0, 175.0, 82.0)

    fun markerCenter(id: Int): Pt = MARKERS.getValue(id).let { Pt(it.x + MARKER_MM / 2, it.y + MARKER_MM / 2) }
    fun outline(margin: Double = 0.0) = Rect(-margin, -margin, WIDTH_MM + margin, HEIGHT_MM + margin).corners()
}

data class Pt(val x: Double, val y: Double)

data class Rect(val x0: Double, val y0: Double, val x1: Double, val y1: Double) {
    fun inset(f: Double = Card.PATCH_INSET): Rect {
        val dx = (x1 - x0) * f
        val dy = (y1 - y0) * f
        return Rect(x0 + dx, y0 + dy, x1 - dx, y1 - dy)
    }

    fun corners() = listOf(Pt(x0, y0), Pt(x1, y0), Pt(x1, y1), Pt(x0, y1))
}
