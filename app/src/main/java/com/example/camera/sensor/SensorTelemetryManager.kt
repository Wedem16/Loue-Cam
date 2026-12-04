package com.example.camera.sensor

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import com.example.camera.model.TelemetryState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

class SensorTelemetryManager(context: Context) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val gyroSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val rotationSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val accelSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    private val _telemetry = MutableStateFlow(
        TelemetryState(hasGyroscopeSensor = gyroSensor != null)
    )
    val telemetry: StateFlow<TelemetryState> = _telemetry.asStateFlow()

    private val rotationMatrix = FloatArray(9)
    private val orientationAngles = FloatArray(3)
    private var lastGyroTimestampNs: Long = 0L
    private var lastEmitElapsedMs: Long = 0L
    private var integratedOffsetX = 0f
    private var integratedOffsetY = 0f

    @Volatile
    var eisEnabled: Boolean = true

    @Volatile
    var horizonLockEnabled: Boolean = false

    @Volatile
    var cropMarginPercent: Int = 15

    fun start() {
        val manager = sensorManager ?: return
        lastGyroTimestampNs = 0L
        lastEmitElapsedMs = 0L
        gyroSensor?.let {
            manager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
        if (rotationSensor != null) {
            manager.registerListener(this, rotationSensor, SensorManager.SENSOR_DELAY_UI)
        } else {
            accelSensor?.let {
                manager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
            }
        }
    }

    fun stop() {
        sensorManager?.unregisterListener(this)
        lastGyroTimestampNs = 0L
        integratedOffsetX = 0f
        integratedOffsetY = 0f
    }

    fun updateHistogram(bins: List<Float>) {
        _telemetry.update { it.copy(lumaHistogram = bins) }
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_GYROSCOPE -> handleGyroscope(event)
            Sensor.TYPE_ROTATION_VECTOR -> handleRotationVector(event)
            Sensor.TYPE_ACCELEROMETER -> if (rotationSensor == null) handleAccelerometer(event)
        }
    }

    private fun handleGyroscope(event: SensorEvent) {
        if (!eisEnabled) {
            if (integratedOffsetX != 0f || integratedOffsetY != 0f) {
                integratedOffsetX = 0f
                integratedOffsetY = 0f
                _telemetry.update { it.copy(eisOffsetX = 0f, eisOffsetY = 0f) }
            }
            return
        }
        val wx = event.values[0]
        val wy = event.values[1]
        val wz = event.values[2]
        val magnitude = sqrt(wx * wx + wy * wy + wz * wz)

        if (lastGyroTimestampNs != 0L) {
            val dt = ((event.timestamp - lastGyroTimestampNs) / 1_000_000_000f).coerceIn(0f, 0.05f)
            // High-pass leaky integrator for EIS hand-shake compensation within crop margin
            val maxShift = (cropMarginPercent / 100f).coerceIn(0.05f, 0.25f) * 0.45f
            integratedOffsetX = (integratedOffsetX * 0.88f - wy * dt * 0.35f)
                .coerceIn(-maxShift, maxShift)
            integratedOffsetY = (integratedOffsetY * 0.88f + wx * dt * 0.35f)
                .coerceIn(-maxShift, maxShift)
        }
        lastGyroTimestampNs = event.timestamp

        val nowMs = android.os.SystemClock.elapsedRealtime()
        if (nowMs - lastEmitElapsedMs < 16L) return
        lastEmitElapsedMs = nowMs

        _telemetry.update {
            it.copy(
                eisOffsetX = integratedOffsetX,
                eisOffsetY = integratedOffsetY,
                gyroMagnitudeRadSec = magnitude
            )
        }
    }

    private fun handleRotationVector(event: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
        SensorManager.getOrientation(rotationMatrix, orientationAngles)
        val pitchDeg = Math.toDegrees(orientationAngles[1].toDouble()).toFloat()
        val rollDeg = Math.toDegrees(orientationAngles[2].toDouble()).toFloat()
        val horizonComp = if (horizonLockEnabled) {
            (-rollDeg).coerceIn(-45f, 45f)
        } else {
            0f
        }
        val nowMs = android.os.SystemClock.elapsedRealtime()
        if (nowMs - lastEmitElapsedMs < 20L) return
        lastEmitElapsedMs = nowMs

        _telemetry.update {
            it.copy(
                pitchDeg = pitchDeg,
                rollDeg = rollDeg,
                isLevelAligned = abs(rollDeg) < 1.2f,
                horizonCompensationDeg = horizonComp
            )
        }
    }

    private fun handleAccelerometer(event: SensorEvent) {
        val ax = event.values[0]
        val ay = event.values[1]
        val az = event.values[2]
        val rollDeg = Math.toDegrees(atan2(ax.toDouble(), ay.toDouble())).toFloat()
        val pitchDeg = Math.toDegrees(
            atan2(az.toDouble(), sqrt((ax * ax + ay * ay).toDouble()))
        ).toFloat()
        val horizonComp = if (horizonLockEnabled) (-rollDeg).coerceIn(-45f, 45f) else 0f
        val nowMs = android.os.SystemClock.elapsedRealtime()
        if (nowMs - lastEmitElapsedMs < 25L) return
        lastEmitElapsedMs = nowMs

        _telemetry.update {
            it.copy(
                pitchDeg = pitchDeg,
                rollDeg = rollDeg,
                isLevelAligned = abs(rollDeg) < 1.5f,
                horizonCompensationDeg = horizonComp
            )
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
