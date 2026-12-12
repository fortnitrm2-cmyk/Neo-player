package com.example.musicplayer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.random.Random

class VisualizerView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private class Particle { var x=0f; var y=0f; var radius=0f; var speed=0f; var life=0f; var active=false }
    private val particles = Array(130) { Particle() }
    private val spectrum = FloatArray(48)
    private val random = Random(System.nanoTime())
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color=Color.CYAN; style=Paint.Style.FILL }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color=Color.CYAN; strokeWidth=5f; strokeCap=Paint.Cap.ROUND }
    private val backgroundPaint = Paint()
    @Volatile private var bassEnergy=0f
    @Volatile private var sensitivity=1f
    @Volatile private var particleSpeed=1f
    @Volatile private var glow=1f
    private var backgroundTint=0xFF080D1B.toInt()
    private var frameTime=0L

    init { setLayerType(View.LAYER_TYPE_SOFTWARE, null) }
    fun setSensitivity(value: Float) { sensitivity=value.coerceIn(0.2f,2f) }
    fun setParticleSpeed(value: Float) { particleSpeed=value.coerceIn(0.2f,2f) }
    fun setGlow(value: Float) { glow=value.coerceIn(0.2f,2f) }
    fun setBackgroundTint(color: Int) { backgroundTint=color; invalidate() }
    fun onFftData(fft: ByteArray) {
        if (fft.size < 16) return
        var bass = 0f
        for (band in spectrum.indices) {
            val index = 2 + band * 2
            if (index + 1 >= fft.size) { spectrum[band] *= 0.82f; continue }
            val real = fft[index].toInt()
            val imaginary = fft[index + 1].toInt()
            val magnitude = sqrt((real * real + imaginary * imaginary).toFloat()) / 128f
            val shaped = (magnitude * sensitivity * (1f + band * 0.018f)).coerceIn(0f, 1f)
            spectrum[band] = maxOf(spectrum[band] * 0.28f, shaped)
            if (band < 7) bass += shaped
        }
        bassEnergy = (bass / 7f).coerceIn(0f, 1f)
        postInvalidateOnAnimation()
    }
    fun clearVisualizer() { bassEnergy=0f; particles.forEach { it.active=false }; postInvalidateOnAnimation() }
    private fun spawn() {
        for(p in particles) if(!p.active) {
            p.x=random.nextFloat()*width.coerceAtLeast(1); p.y=height.toFloat()-random.nextFloat()*16f
            p.radius=2f+random.nextFloat()*9f; p.speed=(1f+random.nextFloat()*4f)*particleSpeed; p.life=1f; p.active=true; return
        }
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val now=System.nanoTime(); val dt=if(frameTime==0L) 1f else min(2.5f,(now-frameTime)/16_000_000f); frameTime=now
        backgroundPaint.color=Color.argb(18,Color.red(backgroundTint),Color.green(backgroundTint),Color.blue(backgroundTint))
        canvas.drawRect(0f,0f,width.toFloat(),height.toFloat(),backgroundPaint)
        val energy=bassEnergy
        if(energy>0.08f) repeat((energy*9f).toInt()+1) { spawn() }
        val center=height*0.56f
        // Soft reactive halo rings create depth behind the spectrum.
        paint.color=Color.argb((energy*45f*glow).toInt().coerceIn(0,70),0,220,255)
        canvas.drawCircle(width*0.52f,center,width*(0.12f+energy*0.24f),paint)
        var active=false
        for(p in particles) if(p.active) {
            p.y-=p.speed*dt; p.life-=0.0075f*dt
            if(p.life<=0f || p.y < -p.radius) { p.active=false; continue }
            active=true; paint.color=Color.argb((255*p.life).toInt().coerceIn(0,255),0,220,255)
            canvas.drawCircle(p.x,p.y,p.radius*(0.4f+p.life*0.6f)*glow,paint)
        }
        val bars=spectrum.size; val step=width.toFloat()/bars
        for(i in 0 until bars) {
            val level=spectrum[i]
            val h=(height*0.012f+height*level*0.72f).coerceAtMost(height*0.42f)
            val x=i*step+step*0.5f
            barPaint.color=Color.argb((105+level*145f).toInt().coerceIn(105,250),18,(175+level*70f).toInt().coerceIn(175,245),255)
            barPaint.strokeWidth=(step*0.58f).coerceAtLeast(2f)
            canvas.drawLine(x,center-h/2f,x,center+h/2f,barPaint)
            if (level > 0.62f) {
                paint.color=Color.argb((level*110f).toInt(),90,245,255)
                canvas.drawCircle(x,center-h/2f,2.2f+level*2f,paint)
            }
        }
        for (i in spectrum.indices) spectrum[i] *= 0.975f\n        bassEnergy = energy * 0.975f\n        if(active || energy>0.02f) postInvalidateOnAnimation()
    }
}
