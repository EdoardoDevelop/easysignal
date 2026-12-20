package app.easysignal

/** Griglia della mappa di calore calcolata dal nucleo Rust. NaN = non misurato. */
class HeatGrid(val x0: Float, val y0: Float, val cell: Float, val cols: Int, val rows: Int, val values: FloatArray)

/** Funzioni del nucleo Rust (crate easysignal-ffi). */
object NativeCore {
    init { System.loadLibrary("easysignal_ffi") }

    private external fun heatmap(xs: FloatArray, ys: FloatArray, values: FloatArray,
                                 cell: Float, maxDist: Float, power: Float, margin: Float): FloatArray?

    fun heatmap(points: List<Triple<Float, Float, Float>>, cell: Float = 0.25f, maxDist: Float = 1.5f,
                power: Float = 2f, margin: Float = 1f): HeatGrid? {
        if (points.isEmpty()) return null
        val r = heatmap(
            FloatArray(points.size) { points[it].first }, FloatArray(points.size) { points[it].second },
            FloatArray(points.size) { points[it].third }, cell, maxDist, power, margin,
        ) ?: return null
        if (r.size < 5) return null
        val cols = r[3].toInt(); val rows = r[4].toInt()
        if (cols * rows != r.size - 5) return null
        return HeatGrid(r[0], r[1], r[2], cols, rows, r.copyOfRange(5, r.size))
    }
}
