package com.stratum.alert

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import android.widget.Toast
import com.stratum.StratumApp
import com.stratum.location.LocationTracker
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Pure, JVM-testable accelerometer physics thresholds for phone drop and severe impact detection.
 * Tuned to prevent false-positive Emergency SOS alerts from normal walking, pocketing, or hand taps.
 */
object DropPhysicsEvaluator {
    const val FREE_FALL_THRESHOLD = 2.2f            // Near-zero gravity during free-fall (< 0.22g)
    const val MIN_FREE_FALL_SAMPLES = 4             // >= 4 consecutive samples (~120ms+)
    const val MIN_FREE_FALL_DURATION_MS = 120L      // True drop duration >= 120ms
    const val IMPACT_THRESHOLD = 28.0f              // Hard landing spike (> 2.85g)
    const val IMPACT_WINDOW_MAX_MS = 800L

    // Severe crash (without free-fall): requires either extreme single crash (~4.5g + high jerk)
    // or 2 consecutive severe shock samples (~3.7g + high jerk) to reject single hand taps / pocket bumps.
    const val EXTREME_SINGLE_IMPACT_THRESHOLD = 44.0f
    const val SEVERE_SUSTAINED_IMPACT_THRESHOLD = 36.0f
    const val SEVERE_JERK_THRESHOLD = 20.0f
    const val EXTREME_JERK_THRESHOLD = 24.0f

    fun isConfirmedAirborneDrop(
        consecutiveFreeFallSamples: Int,
        freeFallDurationMs: Long,
        elapsedSinceFreeFallEndMs: Long,
        impactMagnitude: Float
    ): Boolean {
        return consecutiveFreeFallSamples >= MIN_FREE_FALL_SAMPLES &&
            freeFallDurationMs >= MIN_FREE_FALL_DURATION_MS &&
            elapsedSinceFreeFallEndMs in 1L..IMPACT_WINDOW_MAX_MS &&
            impactMagnitude >= IMPACT_THRESHOLD
    }

    fun isConfirmedSevereImpact(
        magnitude: Float,
        jerk: Float,
        consecutiveSevereSamples: Int,
        isGestureGuarded: Boolean
    ): Boolean {
        if (isGestureGuarded) return false
        val extremeCrash = magnitude >= EXTREME_SINGLE_IMPACT_THRESHOLD && jerk >= EXTREME_JERK_THRESHOLD
        val sustainedShock = consecutiveSevereSamples >= 2 &&
            magnitude >= SEVERE_SUSTAINED_IMPACT_THRESHOLD &&
            jerk >= SEVERE_JERK_THRESHOLD
        return extremeCrash || sustainedShock
    }
}

/**
 * Fall / Drop Detector & Motion Sensor:
 * - When torch is OFF: Turns ON strictly on hard, forceful UP-TO-DOWN movement (cross & random movements rejected).
 * - When torch is ON: Turns OFF on slight downward movement (no other movements turn off the torch).
 * - Distress SOS countdown: Triggered ONLY on confirmed airborne phone drop OR severe violent impact,
 *   filtering out normal walking, pocketing, and single hand taps.
 */
class DropDetector private constructor(private val context: Context) : SensorEventListener {

    companion object {
        private const val TAG = "DropDetector"

        // Drop & Severe Impact SOS parameters
        private const val FREE_FALL_THRESHOLD = DropPhysicsEvaluator.FREE_FALL_THRESHOLD
        private const val DROP_DEBOUNCE_MS = 10_000L              // 10-second debounce between SOS countdowns
        private const val SOS_GESTURE_GUARD_MS = 3_000L           // Guard period: NO SOS countdown during/after torch gestures

        // Flashlight Turn ON parameters (Hard Up-to-Down only)
        private const val DOWNWARD_START_THRESHOLD = 4.5f       // Initial downward dynamic acceleration (m/s²)
        private const val HARD_STOP_THRESHOLD = 19.5f           // Hard stopping deceleration peak (m/s²)
        private const val HARD_DYNAMIC_MAG_THRESHOLD = 21.0f    // Peak dynamic magnitude (m/s²)
        private const val MAX_CROSS_LATERAL_THRESHOLD = 5.8f    // Max allowed device X-axis (cross) acceleration
        private const val MAX_CROSS_HORIZONTAL_THRESHOLD = 7.0f // Max allowed world horizontal (cross) acceleration
        private const val PURITY_RATIO_THRESHOLD = 2.2f         // Vertical / Cross purity ratio
        private const val MIN_STROKE_WINDOW_MS = 30L            // Min duration of downward phase
        private const val MAX_STROKE_WINDOW_MS = 450L           // Max duration of downward phase

        // Flashlight Turn OFF parameters (Slight downward movement only)
        private const val SLIGHT_DOWNWARD_THRESHOLD = 3.5f       // Slight downward motion (m/s²)
        private const val SLIGHT_MAX_LATERAL_THRESHOLD = 4.5f    // Reject cross movement when turning off
        private const val TURN_OFF_MIN_DELAY_MS = 800L           // Delay after turn-on before turn-off is allowed
        private const val GESTURE_DEBOUNCE_MS = 1_200L           // Cooldown between flashlight actions

        @Volatile
        private var instance: DropDetector? = null

        fun getInstance(context: Context): DropDetector {
            return instance ?: synchronized(this) {
                instance ?: DropDetector(context.applicationContext).also { instance = it }
            }
        }
    }

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val accelerometer = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    private var isListening = false
    private var consecutiveFreeFallCount = 0
    private var consecutiveSevereShockCount = 0
    private var freeFallStartTime = 0L
    private var lastFreeFallEndTime = 0L
    private var lastDropTriggerTime = 0L
    private var lastGestureTriggerTime = 0L

    // Jerk calculation state
    private var lastX = 0f
    private var lastY = 0f
    private var lastZ = 0f
    private var hasPrevSample = false

    // Gravity tracking low-pass filter
    private val gravity = FloatArray(3)
    private var isGravityInitialized = false

    // Up-to-Down stroke tracking for turn-on
    private var isDownwardStrokeActive = false
    private var downwardStrokeStartTime = 0L

    private val mainHandler = Handler(Looper.getMainLooper())

    fun startListening() {
        if (isListening || accelerometer == null) return
        TorchHelper.init(context)
        isGravityInitialized = false
        isDownwardStrokeActive = false
        hasPrevSample = false
        consecutiveFreeFallCount = 0
        sensorManager?.registerListener(this, accelerometer, SensorManager.SENSOR_DELAY_GAME)
        isListening = true
        Log.i(TAG, "Drop detector started listening to accelerometer")
    }

    fun stopListening() {
        if (!isListening) return
        sensorManager?.unregisterListener(this)
        isListening = false
        consecutiveFreeFallCount = 0
        hasPrevSample = false
        isDownwardStrokeActive = false
        Log.i(TAG, "Drop detector stopped listening")
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null || event.sensor.type != Sensor.TYPE_ACCELEROMETER) return

        val x = event.values[0]
        val y = event.values[1]
        val z = event.values[2]
        val magnitude = sqrt((x * x + y * y + z * z).toDouble()).toFloat()

        val now = System.currentTimeMillis()

        // Calculate sample-to-sample jerk (rate of change of acceleration)
        val jerk = if (hasPrevSample) {
            val dx = x - lastX
            val dy = y - lastY
            val dz = z - lastZ
            sqrt((dx * dx + dy * dy + dz * dz).toDouble()).toFloat()
        } else {
            hasPrevSample = true
            0f
        }
        lastX = x
        lastY = y
        lastZ = z

        // -------------------------------------------------------------
        // 1. TRUE AIRBORNE FREE-FALL DETECTION
        // -------------------------------------------------------------
        if (magnitude < FREE_FALL_THRESHOLD) {
            if (consecutiveFreeFallCount == 0) {
                freeFallStartTime = now
            }
            consecutiveFreeFallCount++
            lastFreeFallEndTime = now
            isDownwardStrokeActive = false
            return
        }

        // -------------------------------------------------------------
        // 2. HARD GROUND IMPACT FOLLOWING AIRBORNE FALL -> 5s SOS COUNTDOWN
        // -------------------------------------------------------------
        val elapsedSinceFall = now - lastFreeFallEndTime
        val freeFallDuration = lastFreeFallEndTime - freeFallStartTime

        if (DropPhysicsEvaluator.isConfirmedAirborneDrop(
                consecutiveFreeFallSamples = consecutiveFreeFallCount,
                freeFallDurationMs = freeFallDuration,
                elapsedSinceFreeFallEndMs = elapsedSinceFall,
                impactMagnitude = magnitude
            )
        ) {
            if (now - lastDropTriggerTime > DROP_DEBOUNCE_MS) {
                lastDropTriggerTime = now
                consecutiveFreeFallCount = 0
                consecutiveSevereShockCount = 0
                isDownwardStrokeActive = false
                Log.w(TAG, "CONFIRMED PHONE DROP: freeFallDuration=${freeFallDuration}ms, impact=$magnitude m/s^2! Starting 5-second SOS countdown.")
                mainHandler.post {
                    AlertManager.getInstance(context).startSosCountdown(
                        reason = "Mobile phone drop detected",
                        locationDetail = "Phone Drop Detected"
                    )
                }
                return
            }
        }

        // Reset free fall count if too much time has passed without impact
        if (elapsedSinceFall > DropPhysicsEvaluator.IMPACT_WINDOW_MAX_MS) {
            consecutiveFreeFallCount = 0
        }

        // -------------------------------------------------------------
        // 3. SEVERE VIOLENT IMPACT / CRASH -> 5s SOS COUNTDOWN
        // -------------------------------------------------------------
        // Guard: Never trigger countdown during torch gestures or normal handling
        val isGestureGuarded = (now - lastGestureTriggerTime) < SOS_GESTURE_GUARD_MS || isDownwardStrokeActive
        if (!isGestureGuarded && magnitude >= DropPhysicsEvaluator.SEVERE_SUSTAINED_IMPACT_THRESHOLD) {
            consecutiveSevereShockCount++
        } else {
            consecutiveSevereShockCount = 0
        }

        val isSevereImpact = DropPhysicsEvaluator.isConfirmedSevereImpact(
            magnitude = magnitude,
            jerk = jerk,
            consecutiveSevereSamples = consecutiveSevereShockCount,
            isGestureGuarded = isGestureGuarded
        )

        if (isSevereImpact) {
            if (now - lastDropTriggerTime > DROP_DEBOUNCE_MS) {
                lastDropTriggerTime = now
                consecutiveFreeFallCount = 0
                consecutiveSevereShockCount = 0
                isDownwardStrokeActive = false
                Log.w(TAG, "CONFIRMED SEVERE IMPACT: magnitude=$magnitude m/s^2, jerk=$jerk! Starting 5-second SOS countdown.")
                mainHandler.post {
                    AlertManager.getInstance(context).startSosCountdown(
                        reason = "Severe impact / sudden crash detected",
                        locationDetail = "Severe Impact Detected"
                    )
                }
                return
            }
        }

        // -------------------------------------------------------------
        // 4. GRAVITY & LINEAR DYNAMIC ACCELERATION PROJECTION
        // -------------------------------------------------------------
        if (!isGravityInitialized) {
            gravity[0] = x
            gravity[1] = y
            gravity[2] = z
            isGravityInitialized = true
        } else {
            gravity[0] = 0.85f * gravity[0] + 0.15f * x
            gravity[1] = 0.85f * gravity[1] + 0.15f * y
            gravity[2] = 0.85f * gravity[2] + 0.15f * z
        }

        val gMag = sqrt((gravity[0] * gravity[0] + gravity[1] * gravity[1] + gravity[2] * gravity[2]).toDouble()).toFloat()
        if (gMag < 0.001f) return

        val linX = x - gravity[0]
        val linY = y - gravity[1]
        val linZ = z - gravity[2]
        val dynamicMag = sqrt((linX * linX + linY * linY + linZ * linZ).toDouble()).toFloat()

        // World-frame downward projection
        val downX = gravity[0] / gMag
        val downY = gravity[1] / gMag
        val downZ = gravity[2] / gMag
        val aDown = linX * downX + linY * downY + linZ * downZ

        // World horizontal cross component (perpendicular to world down)
        val aHorizontal = sqrt(max(0.0, (dynamicMag * dynamicMag - aDown * aDown).toDouble())).toFloat()
        val absLinX = abs(linX)

        val isTorchCurrentlyOn = TorchHelper.isTorchOn

        // -------------------------------------------------------------
        // 5. TORCH IS ON -> SLIGHT DOWNWARD MOVEMENT TURNS IT OFF
        // -------------------------------------------------------------
        if (isTorchCurrentlyOn) {
            val isSlightDownward = aDown >= SLIGHT_DOWNWARD_THRESHOLD
            val isNotCross = absLinX <= SLIGHT_MAX_LATERAL_THRESHOLD && (aDown >= aHorizontal * 0.75f)

            if (isSlightDownward && isNotCross) {
                if (now - lastGestureTriggerTime > TURN_OFF_MIN_DELAY_MS) {
                    lastGestureTriggerTime = now
                    isDownwardStrokeActive = false
                    Log.i(TAG, "CONFIRMED SLIGHT DOWNWARD MOVEMENT: aDown=$aDown m/s^2, aHoriz=$aHorizontal, linX=$linX. Turning OFF torch.")

                    mainHandler.post {
                        TorchHelper.turnOffTorch(context)
                        triggerHapticFeedback()
                        Toast.makeText(
                            context,
                            "🔦 Slight Downward Movement: Flashlight turned OFF",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    return
                }
            }
            // Do not encourage any other movement when torch is on
            return
        }

        // -------------------------------------------------------------
        // 6. TORCH IS OFF -> HARD UP-TO-DOWN MOVEMENT TURNS IT ON
        // -------------------------------------------------------------
        // Strict cross movement rejection:
        val isCrossMovement = absLinX > MAX_CROSS_LATERAL_THRESHOLD || aHorizontal > MAX_CROSS_HORIZONTAL_THRESHOLD
        if (isCrossMovement) {
            isDownwardStrokeActive = false
            return
        }

        // Phase 1: Downward stroke start
        if (aDown > DOWNWARD_START_THRESHOLD && !isDownwardStrokeActive) {
            isDownwardStrokeActive = true
            downwardStrokeStartTime = now
            return
        }

        // Phase 2: Hard deceleration / impact stop at bottom of downward stroke
        if (isDownwardStrokeActive) {
            val strokeDuration = now - downwardStrokeStartTime

            if (strokeDuration in MIN_STROKE_WINDOW_MS..MAX_STROKE_WINDOW_MS) {
                val isHardStop = (abs(aDown) >= HARD_STOP_THRESHOLD || dynamicMag >= HARD_DYNAMIC_MAG_THRESHOLD)
                val purityRatio = abs(aDown) / (aHorizontal + 0.1f)

                if (isHardStop && purityRatio >= PURITY_RATIO_THRESHOLD) {
                    if (now - lastGestureTriggerTime > GESTURE_DEBOUNCE_MS) {
                        lastGestureTriggerTime = now
                        isDownwardStrokeActive = false

                        Log.i(TAG, "CONFIRMED HARD UP-TO-DOWN MOVEMENT: aDown=$aDown m/s^2, aHoriz=$aHorizontal, linX=$linX, dynamicMag=$dynamicMag, duration=${strokeDuration}ms. Turning ON torch.")

                        mainHandler.post {
                            TorchHelper.turnOnTorch(context)
                            triggerHapticFeedback()
                            Toast.makeText(
                                context,
                                "🔦 Hard Up-to-Down Movement: Flashlight turned ON",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        return
                    }
                }
            } else if (strokeDuration > MAX_STROKE_WINDOW_MS) {
                isDownwardStrokeActive = false
            }
        }
    }

    private fun triggerHapticFeedback() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vibratorManager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                val vibrator = vibratorManager?.defaultVibrator
                vibrator?.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK))
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                vibrator?.vibrate(VibrationEffect.createOneShot(100, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                vibrator?.vibrate(100)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Haptic vibration failed: ${e.message}")
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        // No-op
    }

    /**
     * Broadcast emergency message saying the worker is in danger
     */
    fun triggerWorkerInDangerBroadcast(
        reason: String = "Mobile phone drop detected",
        locationDetail: String = "Phone Drop Detected"
    ) {
        mainHandler.post {
            try {
                val app = context.applicationContext as? StratumApp
                val workerLabel = app?.let { "Worker ${it.workerId.takeLast(4)}" } ?: "Worker Unit"

                val locLabel = LocationTracker.getInstance(context).currentSnapshot().formattedLabel(locationDetail)
                val alertManager = AlertManager.getInstance(context)
                alertManager.broadcastWorkerInDangerAlert(
                    location = "$locLabel ($locationDetail)",
                    workerName = workerLabel,
                    notes = "EMERGENCY: $reason! Worker is in danger. Immediate assistance & backup required."
                )

                // 2. Show toast
                Toast.makeText(
                    context,
                    "🚨 EMERGENCY SOS BROADCAST: $reason — Worker is in danger!",
                    Toast.LENGTH_LONG
                ).show()

                Log.i(TAG, "Emergency broadcast sent successfully: $reason")
            } catch (e: Exception) {
                Log.e(TAG, "Failed triggering drop emergency alert: ${e.message}", e)
            }
        }
    }
}
