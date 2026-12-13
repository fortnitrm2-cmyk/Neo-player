package com.example.musicplayer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.random.Random

class ParticleBackgroundView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {
    private data class Dot(var x: Float, var y: Float, var radius: Float, var speed: Float, var phase: Float)
    private val random = Random(System.nanoTime())
    private val dots = Array(46) {
        Dot(random.nextFloat(), random.nextFloat(), 1.0f + random.nextFloat() * 2.2f,
            0.12f + random.nextFloat() * 0.28f, random.nextFloat() * 6.28f)
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var last = 0L

    init { isClickable = false; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val now = System.nanoTime()
        val dt = if (last == 0L) 0.016f else ((now - last) / 1_000_000_000f).coerceIn(0f, 0.05f)
        last = now
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)
        dots.forEach { dot ->
            dot.y -= dot.speed * dt
            if (dot.y < -0.02f) { dot.y = 1.02f; dot.x = random.nextFloat() }
            val alpha = (22 + (kotlin.math.sin(now / 900_000_000.0 + dot.phase) * 13).toInt()).coerceIn(8, 38)
            paint.color = Color.argb(alpha, 99, 230, 208)
            canvas.drawCircle(dot.x * w, dot.y * h, dot.radius, paint)
        }
        postInvalidateOnAnimation()
    }
}
