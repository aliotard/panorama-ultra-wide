package com.example.panorama.sensor

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.util.Log
import kotlin.math.abs

class SensorTracker(context: Context) : SensorEventListener {
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rotationVectorSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

    interface SensorListener {
        fun onOrientationChanged(yawDegrees: Float, pitchDegrees: Float, rollDegrees: Float)
        fun onTargetSnapped(targetAngle: Float)
    }

    var listener: SensorListener? = null

    private var initialYaw: Float? = null
    private var currentYaw = 0f
    private var currentPitch = 0f
    private var currentRoll = 0f

    // Targets tracking
    private val targetSpacing = 15f // Snap every 15 degrees
    private var nextTargetAngle = 0f
    private var isSweepDirectionRight: Boolean? = null
    private var capturedTargets = mutableListOf<Float>()

    fun startTracking() {
        initialYaw = null
        isSweepDirectionRight = null
        capturedTargets.clear()
        
        rotationVectorSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
    }

    fun stopTracking() {
        sensorManager.unregisterListener(this)
    }

    fun reset() {
        initialYaw = null
        isSweepDirectionRight = null
        capturedTargets.clear()
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type == Sensor.TYPE_ROTATION_VECTOR) {
            val rotationMatrix = FloatArray(9)
            SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)

            val orientation = FloatArray(3)
            SensorManager.getOrientation(rotationMatrix, orientation)

            // Convert to degrees and normalize
            var yaw = Math.toDegrees(orientation[0].toDouble()).toFloat()
            val pitch = Math.toDegrees(orientation[1].toDouble()).toFloat()
            val roll = Math.toDegrees(orientation[2].toDouble()).toFloat()

            // Normalize yaw to [0, 360)
            if (yaw < 0) yaw += 360f

            currentPitch = pitch
            currentRoll = roll

            val firstYaw = initialYaw
            if (firstYaw == null) {
                initialYaw = yaw
                currentYaw = 0f
                // First frame is at 0 degrees relative
                capturedTargets.add(0f)
                listener?.onOrientationChanged(0f, pitch, roll)
                return
            }

            // Calculate relative yaw in range [-180, 180]
            var relativeYaw = yaw - firstYaw
            if (relativeYaw > 180f) relativeYaw -= 360f
            if (relativeYaw < -180f) relativeYaw += 360f

            currentYaw = relativeYaw

            listener?.onOrientationChanged(relativeYaw, pitch, roll)
            checkAutoSnap(relativeYaw)
        }
    }

    private fun checkAutoSnap(relativeYaw: Float) {
        // Detect direction after moving 3 degrees from center
        if (isSweepDirectionRight == null) {
            if (relativeYaw > 3f) {
                isSweepDirectionRight = true
                nextTargetAngle = targetSpacing
                Log.d("SensorTracker", "Detected sweep direction: RIGHT")
            } else if (relativeYaw < -3f) {
                isSweepDirectionRight = false
                nextTargetAngle = -targetSpacing
                Log.d("SensorTracker", "Detected sweep direction: LEFT")
            }
            return
        }

        // If sweep is right, look for positive target increments
        // If sweep is left, look for negative target increments
        val isRight = isSweepDirectionRight ?: return
        if (isRight) {
            if (relativeYaw >= nextTargetAngle && !capturedTargets.contains(nextTargetAngle)) {
                capturedTargets.add(nextTargetAngle)
                listener?.onTargetSnapped(nextTargetAngle)
                nextTargetAngle += targetSpacing
            }
        } else {
            if (relativeYaw <= nextTargetAngle && !capturedTargets.contains(nextTargetAngle)) {
                capturedTargets.add(nextTargetAngle)
                listener?.onTargetSnapped(nextTargetAngle)
                nextTargetAngle -= targetSpacing
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}
}
