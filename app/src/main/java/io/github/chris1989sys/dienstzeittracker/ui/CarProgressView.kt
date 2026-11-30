package io.github.chris1989sys.dienstzeittracker.ui

import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.view.View
import com.google.android.material.color.MaterialColors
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
    private val bar = CarBar(
        context,
        trackColor = MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurfaceVariant),
    )

    private val carWidth = 72f * density
    private val carHeight = bar.carHeight(carWidth)
    private val trackHeight = 14f * density
    private val gap = 3f * density

    private var fraction = 0f
    private var overtime = false

    /** [fraction] 0..1 = Füllstand, [overtime] = ab 100 % (andere Farbe). */
    fun setProgress(fraction: Float, overtime: Boolean) {
        val clamped = fraction.coerceIn(0f, 1f)
        if (clamped == this.fraction && overtime == this.overtime) return
        this.fraction = clamped
        this.overtime = overtime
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
        bar.draw(
            canvas,
            left = paddingLeft.toFloat(),
            right = (width - paddingRight).toFloat(),
            bottom = (height - paddingBottom).toFloat(),
            carWidth = carWidth,
            trackHeight = trackHeight,
            gap = gap,
            fraction = fraction,
            overtime = overtime,
        )
    }
}
