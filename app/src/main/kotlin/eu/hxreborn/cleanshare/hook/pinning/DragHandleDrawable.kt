package eu.hxreborn.cleanshare.hook.pinning

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable

// Three-line drag handle. Drawn in code: the module's own resources aren't loaded in the
// share sheet process.
internal class DragHandleDrawable(
    color: Int,
    private val density: Float,
) : Drawable() {
    private val paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = 2 * density
        }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val half = 8 * density
        val gap = 5 * density
        val cx = b.exactCenterX()
        val cy = b.exactCenterY()
        for (i in -1..1) {
            val y = cy + i * gap
            canvas.drawLine(cx - half, y, cx + half, y, paint)
        }
    }

    override fun getIntrinsicWidth(): Int = (24 * density).toInt()

    override fun getIntrinsicHeight(): Int = (24 * density).toInt()

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
