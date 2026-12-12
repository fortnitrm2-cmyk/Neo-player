package com.example.musicplayer

import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

class VisualizerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private class Particle {
        var x = 0f
        var y = 0f
        var radius = 0f
        var speed = 0f
        var life = 0f
        var active = false
    }

    private val particles = Array(110) { Particle() }
    private val random = Random(System.nanoTime())

    private val particlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.CYAN
        style = Paint.Style.FILL
        maskFilter = BlurMaskFilter(10f, BlurMaskFilter.Blur.NORMAL)
    }

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.CYAN
        strokeWidth = 4f
        strokeCap = Paint.Cap.ROUND
    }

    private val dimPaint = Paint().apply {
        color = Color.argb(24, 3, 8, 20)
    }

    @Volatile
    private var bassEnergy = 0f

    private var lastFrameNanos = 0L

    init {
        setLayerType(View.LAYER_TYPE_SOFTWARE, null)
    }

    fun onFftData(fft: ByteArray) {
        if (fft.size < 8) return

        var sum = 0f
        var count = 0
        var index = 2
        val limit = min(fft.size - 1, 34)

        while (index < limit) {
            val real = fft[index].toInt()
            val imaginary = fft[index + 1].toInt()
            sum += abs(real).toFloat() + abs(imaginary).toFloat()
            count++
            index += 2
        }

        if (count > 0) {
            bassEnergy = min(1f, sum / (count * 85f))
        }

        postInvalidateOnAnimation()
    }

    fun clearVisualizer() {
        bassEnergy = 0f
        for (particle in particles) particle.active = false
        postInvalidateOnAnimation()
    }

    private fun spawnParticle() {
        for (particle in particles) {
            if (!particle.active) {
                particle.x = random.nextFloat() * width.coerceAtLeast(1)
                particle.y = height.toFloat() - random.nextFloat() * 12f
                particle.radius = 2.5f + random.nextFloat() * 7f
                particle.speed = 1.2f + random.nextFloat() * 3.8f
                particle.life = 1f
                particle.active = true
                return
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val now = System.nanoTime()
        val delta = if (lastFrameNanos == 0L) 1f else
            min(2.5f, (now - lastFrameNanos) / 16_000_000f)
        lastFrameNanos = now

        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)

        val energy = bassEnergy
        if (energy > 0.10f) {
            val spawnCount = (energy * 7f).toInt() + 1
            var n = 0
            while (n < spawnCount) {
                spawnParticle()
                n++
            }
        }

        var active = false
        for (particle in particles) {
            if (!particle.active) continue

            particle.y -= particle.speed * delta
            particle.life -= 0.0085f * delta

            if (particle.life <= 0f || particle.y < -particle.radius) {
                particle.active = false
                continue
            }

            active = true
            particlePaint.alpha = (255f * particle.life).toInt().coerceIn(0, 255)
            canvas.drawCircle(
                particle.x,
                particle.y,
                particle.radius * (0.45f + particle.life * 0.55f),
                particlePaint
            )
        }

        if (energy > 0.04f) {
            val step = width / 22f
            var i = 0
            while (i < 20) {
                val heightFactor = 1f - i / 24f
                val barHeight = energy * height * 0.13f * heightFactor
                val x = i * step
                canvas.drawLine(
                    x,
                    height.toFloat() - 4f,
                    x,
                    height.toFloat() - barHeight,
                    barPaint
                )
                i++
            }
        }

        if (active || energy > 0.02f) postInvalidateOnAnimation()
    }
}
