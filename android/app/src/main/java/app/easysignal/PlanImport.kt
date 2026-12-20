package app.easysignal

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import kotlin.math.max

/** Carica una pianta da immagine o PDF (prima pagina) e propone una posizione iniziale. */
object PlanImport {
    private const val MAX_PX = 2048

    fun load(context: Context, uri: Uri): Bitmap? {
        val type = context.contentResolver.getType(uri) ?: ""
        return if (type == "application/pdf" || uri.toString().endsWith(".pdf", true)) loadPdf(context, uri) else loadImage(context, uri)
    }

    private fun loadImage(context: Context, uri: Uri): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > MAX_PX) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
    }

    private fun loadPdf(context: Context, uri: Uri): Bitmap? {
        val fd = context.contentResolver.openFileDescriptor(uri, "r") ?: return null
        fd.use {
            PdfRenderer(it).use { r ->
                if (r.pageCount == 0) return null
                r.openPage(0).use { page ->
                    val scale = MAX_PX.toFloat() / max(page.width, page.height)
                    val bmp = Bitmap.createBitmap((page.width * scale).toInt(), (page.height * scale).toInt(), Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    return bmp
                }
            }
        }
    }

    /** Pianta centrata sul percorso e larga un po' più di lui: da lì l'utente la allinea con le dita. */
    fun initialPlacement(s: SavedSurvey, b: Bitmap): PlanInfo {
        val xs = s.path.map { it.x }.ifEmpty { listOf(0f) }; val ys = s.path.map { it.y }.ifEmpty { listOf(0f) }
        val w = max((xs.max() - xs.min()) * 1.3f, 6f); val h = max((ys.max() - ys.min()) * 1.3f, 6f)
        val sc = max(w / b.width, h / b.height)
        val cx = (xs.max() + xs.min()) / 2; val cy = (ys.max() + ys.min()) / 2
        return PlanInfo("", cx - b.width * sc / 2, cy - b.height * sc / 2, sc, 0f)
    }
}
