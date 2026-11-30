package io.github.chris1989sys.dienstzeittracker.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.content.ContextCompat
import io.github.chris1989sys.dienstzeittracker.R
import kotlin.math.roundToInt

/**
 * Zeichnet den Fortschrittsbalken mit dem mitfahrenden gelben Auto. Wird von der Startseite
 * ([CarProgressView]) benutzt und – als fertiges Bild – von der Dauerbenachrichtigung.
 */
class CarBar(context: Context, trackColor: Int) {

    private val car = requireNotNull(AppCompatResources.getDrawable(context, R.drawable.ic_car))
    private val normalColor = ContextCompat.getColor(context, R.color.progress_normal)
    private val overtimeColor = ContextCompat.getColor(context, R.color.progress_over)
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = trackColor }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    /** Höhe des Autos bei der gewünschten Breite (Seitenverhältnis der Zeichnung). */
    fun carHeight(carWidth: Float): Float = carWidth * car.intrinsicHeight / car.intrinsicWidth

    /** Breite des Autos bei der gewünschten Höhe. */
    fun carWidth(carHeight: Float): Float = carHeight * car.intrinsicWidth / car.intrinsicHeight

    /**
     * Zeichnet zwischen [left] und [right], unten bündig mit [bottom].
     * [fraction] 0..1 = Füllstand, [overtime] = ab 100 % (andere Farbe).
     */
    fun draw(
        canvas: Canvas,
        left: Float,
        right: Float,
        bottom: Float,
        carWidth: Float,
        trackHeight: Float,
        gap: Float,
        fraction: Float,
        overtime: Boolean,
    ) {
        // Der Balken ist links und rechts um eine halbe Autobreite eingerückt,
        // damit die Mitte des Autos genau am Ende der Füllung steht.
        val trackLeft = left + carWidth / 2f
        val trackRight = right - carWidth / 2f
        if (trackRight <= trackLeft) return
        val trackTop = bottom - trackHeight
        val radius = trackHeight / 2f
        val progress = fraction.coerceIn(0f, 1f)

        rect.set(trackLeft, trackTop, trackRight, bottom)
        canvas.drawRoundRect(rect, radius, radius, trackPaint)

        val x = trackLeft + (trackRight - trackLeft) * progress
        if (progress > 0f) {
            fillPaint.color = if (overtime) overtimeColor else normalColor
            canvas.save()
            canvas.clipRect(trackLeft, trackTop, x, bottom)
            canvas.drawRoundRect(rect, radius, radius, fillPaint)
            canvas.restore()
        }

        val carLeft = (x - carWidth / 2f).roundToInt()
        val carBottom = (trackTop - gap).roundToInt()
        car.setBounds(carLeft, carBottom - carHeight(carWidth).roundToInt(), carLeft + carWidth.roundToInt(), carBottom)
        car.draw(canvas)
    }

    companion object {
        /** Balken mit Auto als Bild, z. B. für eine Benachrichtigung. */
        fun bitmap(context: Context, widthPx: Int, heightPx: Int, fraction: Float, overtime: Boolean): Bitmap {
            val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
            // Halbdurchsichtiges Grau passt auf helle wie dunkle Benachrichtigungen.
            val bar = CarBar(context, trackColor = 0x55808080)
            val trackHeight = heightPx * 0.22f
            val gap = heightPx * 0.05f
            val carWidth = bar.carWidth(heightPx - trackHeight - gap)
            bar.draw(Canvas(bitmap), 0f, widthPx.toFloat(), heightPx.toFloat(), carWidth, trackHeight, gap, fraction, overtime)
            return bitmap
        }
    }
}
