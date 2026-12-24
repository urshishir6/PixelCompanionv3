package com.pixel.companion

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import kotlin.math.sqrt

/**
 * Detects a rapid shake with the accelerometer (a gyroscope isn't needed: shaking is linear acceleration).
 * Needs three strong jolts within about one second. If the tablet has no accelerometer, [available] is false and
 * the face view's two-finger long-press acts as the "shake" fallback.
 */
class ShakeDetector(ctx: Context, private val onShake: () -> Unit) : SensorEventListener {
    private val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val accel: Sensor? = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    val available get() = accel != null
    private val hits = ArrayDeque<Long>()
    private var lastFire = 0L

    fun start() { accel?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) } }
    fun stop() { sm.unregisterListener(this); hits.clear() }

    override fun onSensorChanged(e: SensorEvent) {
        val g = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2]) / SensorManager.GRAVITY_EARTH
        if (g < 2.3f) return
        val now = SystemClock.uptimeMillis()
        if (hits.isNotEmpty() && now - hits.last() < 120) return      // one jolt = one hit
        hits.addLast(now)
        while (hits.isNotEmpty() && now - hits.first() > 1000) hits.removeFirst()
        if (hits.size >= 3 && now - lastFire > 4000) { lastFire = now; hits.clear(); onShake() }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
