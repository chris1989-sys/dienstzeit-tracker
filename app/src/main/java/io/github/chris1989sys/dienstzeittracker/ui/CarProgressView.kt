package io.github.chris1989sys.dienstzeittracker.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.content.ContextCompat
import com.google.android.material.color.MaterialColors
import io.github.chris1989sys.dienstzeittracker.R
import kotlin.math.roundToInt

/**
 * Fortschrittsbalken, auf dem das gelbe Auto mitfährt: Bei 80 % steht das Auto bei 80 % der
 * Balkenbreite. Ab 100 % bleibt der Balken voll und wechselt die Farbe (Überstunden).
 */
class CarProgressView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val density = resources.displayMetrics.density
    private val car = requireNotNull(AppCompatResources.getDrawable(context, R.drawable.ic_car))

    private val carWidth = 72f * density
    private val carHeight = carWidth * car.intrinsicHeight / car.intrinsicWidth
    private val trackHeight = 14f * density
    private val gap = 3f * density

    private val normalColor = ContextCompat.getColor(context, R.color.progress_normal)
    private val overtimeColor = ContextCompat.getColor(context, R.color.progress_over)

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MaterialColors.getColor(this@CarProgressView, com.google.android.material.R.attr.colorSurfaceVariant)
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = normalColor }
    private val rect = RectF()

    private var fraction = 0f
    private var overtime = false

    /** [fraction] 0..1 = Füllstand, [overtime] = ab 100 % (andere Farbe). */
    fun setProgress(fraction: Float, overtime: Boolean) {
        val clamped = fraction.coerceIn(0f, 1f)
        if (clamped == this.fraction && overtime == this.overtime) return
        this.fraction = clamped
        this.overtime = overtime
        fillPaint.color = if (overtime) overtimeColor else normalColor
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val wanted = (carHeight + gap + trackHeight).roundToInt() + paddingTop + paddingBottom
        setMeasuredDimension(
            getDefaultSize(suggestedMinimumWidth, widthMeasureSpec),
            resolveSize(wanted, heightMeasureSpec),
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        // Der Balken ist links und rechts um eine halbe Autobreite eingerückt,
        // damit die Mitte des Autos genau am Ende der Füllung steht.
        val left = paddingLeft + carWidth / 2f
        val right = width - paddingRight - carWidth / 2f
        if (right <= left) return
        val trackBottom = (height - paddingBottom).toFloat()
        val trackTop = trackBottom - trackHeight
        val radius = trackHeight / 2f

        rect.set(left, trackTop, right, trackBottom)
        canvas.drawRoundRect(rect, radius, radius, trackPaint)

        val x = left + (right - left) * fraction
        if (fraction > 0f) {
            canvas.save()
            canvas.clipRect(left, trackTop, x, trackBottom)
            canvas.drawRoundRect(rect, radius, radius, fillPaint)
            canvas.restore()
        }

        val carLeft = (x - carWidth / 2f).roundToInt()
        val carBottom = (trackTop - gap).roundToInt()
        car.setBounds(carLeft, carBottom - carHeight.roundToInt(), carLeft + carWidth.roundToInt(), carBottom)
        car.draw(canvas)
    }
}
