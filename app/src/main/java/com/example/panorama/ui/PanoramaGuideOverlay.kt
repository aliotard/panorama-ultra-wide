package com.example.panorama.ui

import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.example.panorama.R
import kotlin.math.abs

class PanoramaGuideOverlay @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    // Paints
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        strokeWidth = 4f
        style = Paint.Style.STROKE
    }

    private val activeDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.accent_color)
        style = Paint.Style.FILL
    }

    private val capturedDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.guide_green)
        style = Paint.Style.FILL
    }

    private val pendingDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 40f
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    // Orientation state
    private var currentYaw = 0f
    private var currentPitch = 0f
    private var currentRoll = 0f

    // Panorama state
    private var isRecording = false
    private var capturedTargets = mutableListOf<Float>()
    private var nextTarget: Float? = null

    // Layout configuration
    private val pixelsPerDegree = 12f // Sensitivity of visual movement
    private val alignmentThreshold = 1.5f // Degrees to consider aligned

    fun startRecording() {
        isRecording = true
        capturedTargets.clear()
        capturedTargets.add(0f) // The starting frame
        nextTarget = null
        invalidate()
    }

    fun stopRecording() {
        isRecording = false
        invalidate()
    }

    fun updateOrientation(yaw: Float, pitch: Float, roll: Float) {
        currentYaw = yaw
        currentPitch = pitch
        currentRoll = roll
        invalidate()
    }

    fun updateTargets(captured: List<Float>, next: Float?) {
        capturedTargets.clear()
        capturedTargets.addAll(captured)
        nextTarget = next
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val cx = width / 2f
        val cy = height / 2f

        // Draw central alignment box / "capture catcher"
        linePaint.color = if (abs(currentPitch) < alignmentThreshold && abs(currentRoll) < alignmentThreshold) {
            ContextCompat.getColor(context, R.color.guide_green)
        } else {
            Color.WHITE
        }
        
        // Catcher box
        canvas.drawCircle(cx, cy, 32f, linePaint)
        canvas.drawCircle(cx, cy, 8f, linePaint)

        // Draw horizontal guide bar (horizon line) representing device pitch & roll
        // If device is perfectly level, this line lies exactly in the center.
        canvas.save()
        // Rotate around center by roll (so it tilts as phone rolls)
        canvas.rotate(-currentRoll, cx, cy)
        // Shift vertically by pitch (if user tilts up, the horizon line goes down)
        val pitchOffset = -currentPitch * pixelsPerDegree
        
        linePaint.strokeWidth = 2f
        canvas.drawLine(cx - 150f, cy + pitchOffset, cx - 40f, cy + pitchOffset, linePaint)
        canvas.drawLine(cx + 40f, cy + pitchOffset, cx + 150f, cy + pitchOffset, linePaint)
        canvas.restore()

        if (!isRecording) {
            // Draw a beautiful prompt when not recording
            textPaint.color = Color.WHITE
            canvas.drawText("Appuyez sur le déclencheur pour commencer", cx, cy - 120f, textPaint)
            return
        }

        // Draw guidance instructions
        textPaint.color = Color.WHITE
        canvas.drawText("Tournez le téléphone lentement", cx, cy - 150f, textPaint)

        // Draw the target dots along the yaw axis
        // They slide horizontally depending on current relative yaw.
        // Also they slide vertically depending on current pitch so user corrects height.
        
        // Draw the horizontal tracking path
        linePaint.color = Color.parseColor("#40FFFFFF")
        linePaint.strokeWidth = 4f
        canvas.drawLine(cx - 300f, cy, cx + 300f, cy, linePaint)

        // Draw captured targets
        for (target in capturedTargets) {
            val tx = cx + (target - currentYaw) * pixelsPerDegree
            val ty = cy - currentPitch * pixelsPerDegree
            canvas.drawCircle(tx, ty, 20f, capturedDotPaint)
        }

        // Draw next target to align
        nextTarget?.let { target ->
            val tx = cx + (target - currentYaw) * pixelsPerDegree
            val ty = cy - currentPitch * pixelsPerDegree
            
            // Pulsing effect or distinct design
            val targetDistance = abs(target - currentYaw)
            if (targetDistance < alignmentThreshold && abs(currentPitch) < alignmentThreshold) {
                // Aligned! Let dot grow slightly or glow green
                activeDotPaint.color = ContextCompat.getColor(context, R.color.guide_green)
                canvas.drawCircle(tx, ty, 24f, activeDotPaint)
            } else {
                // Not aligned yet
                activeDotPaint.color = ContextCompat.getColor(context, R.color.accent_color)
                canvas.drawCircle(tx, ty, 20f, activeDotPaint)
                
                // Draw a outer ring representing alignment target
                linePaint.color = Color.WHITE
                linePaint.strokeWidth = 2f
                canvas.drawCircle(tx, ty, 30f, linePaint)
            }
        }
    }
}
