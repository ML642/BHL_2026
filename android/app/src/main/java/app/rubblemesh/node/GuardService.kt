package app.rubblemesh.node

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.rubblemesh.RubbleMeshApp
import app.rubblemesh.data.Role
import app.rubblemesh.location.HeightChange
import app.rubblemesh.location.PressureHistory
import app.rubblemesh.location.PressureSample
import app.rubblemesh.protocol.Mode
import app.rubblemesh.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the UI shows about Guard mode. */
data class GuardStatus(
    val running: Boolean = false,
    val barometer: Boolean = false,
    /** Wall-clock ms when the shaking countdown sends SOS; null when no countdown runs. */
    val countdownEndsAtMs: Long? = null,
)

/**
 * S2 Guard mode (SPEC §5.4, §15.4): an opt-in foreground service with a persistent notification that
 *
 * - keeps 5 minutes of barometer history at 1 Hz, so the height change at a collapse (`dh`) can be measured;
 * - watches the accelerometer for strong shaking. Shaking starts a 60-s countdown; nobody answering means the owner
 *   may be trapped or unconscious, and the phone sends SOS by itself.
 *
 * Sensors are batched (no wake lock, no polling): wake-up sensor variants deliver a batch every few seconds.
 */
class GuardService : Service(), SensorEventListener {
    private val graph get() = RubbleMeshApp.graph
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val history = PressureHistory()
    private val shake = ShakeDetector()
    private var sensors: SensorManager? = null
    private var countdownActive = false

    override fun onCreate() {
        super.onCreate()
        if (!goForeground()) return
        val manager = getSystemService(SensorManager::class.java)
        sensors = manager
        val barometer = manager?.sensor(Sensor.TYPE_PRESSURE)
            ?.let { manager.registerListener(this, it, PRESSURE_PERIOD_US, PRESSURE_LATENCY_US) } == true
        val accelerometer = manager?.sensor(Sensor.TYPE_ACCELEROMETER)
            ?.let { manager.registerListener(this, it, ACCEL_PERIOD_US, ACCEL_LATENCY_US) } == true
        graph.guardStatus.value = GuardStatus(running = true, barometer = barometer)
        EventLog.add("Guard on · barometer ${if (barometer) "yes" else "no"} · accelerometer ${if (accelerometer) "yes" else "no"}")

        // Any SOS or relay started meanwhile (by hand or by the countdown) ends the countdown.
        graph.ownState.state.map { it.mode }.distinctUntilChanged()
            .onEach { if (it != Mode.IDLE) cancelCountdown() }
            .launchIn(scope)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!goForeground()) return START_NOT_STICKY
        when (intent?.action) {
            ACTION_OK -> cancelCountdown().also { EventLog.add("Guard: owner is OK") }
            ACTION_SOS_NOW -> fireSos()
            ACTION_COUNTDOWN_EXPIRED -> if (countdownActive) {
                EventLog.add("Guard: no answer in 60 s → SOS")
                fireSos()
            }
            ACTION_MEASURE_HEIGHT -> {
                if (!graph.settings.guard.value) return START_NOT_STICKY
                val eventMs = intent.getLongExtra(EXTRA_EVENT_MS, 0L)
                val eventAt = intent.getLongExtra(EXTRA_EVENT_AT, 0L)
                if (eventMs > 0L) finishHeightMeasurement(eventMs, eventAt)
            }
            ACTION_TURN_OFF -> {
                graph.settings.setGuard(false)
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        sensors?.unregisterListener(this)
        cancelCountdown()
        getSystemService(AlarmManager::class.java)?.cancel(serviceIntent(ACTION_MEASURE_HEIGHT))
        graph.guardStatus.value = GuardStatus()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onSensorChanged(event: SensorEvent) {
        val elapsedMs = event.timestamp / 1_000_000
        when (event.sensor.type) {
            Sensor.TYPE_PRESSURE -> history.add(PressureSample(elapsedMs, event.values[0]))
            Sensor.TYPE_ACCELEROMETER -> {
                if (shake.add(elapsedMs, event.values[0], event.values[1], event.values[2])) onShaking(elapsedMs)
            }
        }
    }

    private fun onShaking(eventMs: Long) {
        val eventAt = System.currentTimeMillis() / 1000 - (SystemClock.elapsedRealtime() - eventMs) / 1000
        EventLog.add("Guard: strong shaking")
        if (graph.guardStatus.value.barometer) measureHeight(eventMs, eventAt)
        if (graph.modeController.mode == Mode.IDLE && graph.settings.role.value == Role.CIVILIAN) startCountdown()
    }

    /** dh needs a minute of pressure after the event, plus one batching interval for the last samples to arrive. */
    private fun measureHeight(eventMs: Long, eventAt: Long) {
        val triggerAt = eventMs + HeightChange.AFTER_TO_MS + PRESSURE_LATENCY_US / 1000 + 2_000
        val intent = Intent(this, GuardService::class.java)
            .setAction(ACTION_MEASURE_HEIGHT)
            .putExtra(EXTRA_EVENT_MS, eventMs)
            .putExtra(EXTRA_EVENT_AT, eventAt)
        val pi = PendingIntent.getService(
            this, ACTION_MEASURE_HEIGHT.hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        scheduleWakeup(triggerAt, pi)
    }

    private fun finishHeightMeasurement(eventMs: Long, eventAt: Long) {
        val dh = HeightChange.decimetres(history.snapshot(), eventMs)
        if (dh == null) EventLog.add("Guard: not enough pressure history for dh") else graph.modeController.onHeightChange(dh, eventAt)
    }

    private fun startCountdown() {
        if (countdownActive) return
        countdownActive = true
        graph.guardStatus.update { it.copy(countdownEndsAtMs = System.currentTimeMillis() + COUNTDOWN_MS) }
        Alerts.show(
            this, Alerts.GUARD_COUNTDOWN_ID, "Strong shaking detected", "SOS in 60 s unless you tap I'm OK",
            PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE),
            listOf(Alerts.Action("I'm OK", serviceIntent(ACTION_OK)), Alerts.Action("SOS now", serviceIntent(ACTION_SOS_NOW))),
        )
        scheduleWakeup(SystemClock.elapsedRealtime() + COUNTDOWN_MS, serviceIntent(ACTION_COUNTDOWN_EXPIRED))
    }

    private fun cancelCountdown() {
        countdownActive = false
        getSystemService(AlarmManager::class.java)?.cancel(serviceIntent(ACTION_COUNTDOWN_EXPIRED))
        graph.guardStatus.update { it.copy(countdownEndsAtMs = null) }
        Alerts.cancel(this, Alerts.GUARD_COUNTDOWN_ID)
    }

    private fun scheduleWakeup(triggerAtElapsedMs: Long, pi: PendingIntent) {
        val am = getSystemService(AlarmManager::class.java) ?: return
        runCatching { am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAtElapsedMs, pi) }
    }

    private fun fireSos() {
        cancelCountdown()
        if (graph.modeController.mode == Mode.IDLE) graph.actions.triggerSosInBackground(this)
    }

    private fun goForeground(): Boolean = try {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), type)
        true
    } catch (e: RuntimeException) {
        EventLog.add("✗ Guard refused: ${e.message}")
        graph.settings.setGuard(false)
        stopSelf()
        false
    }

    private fun notification() = run {
        NotificationManagerCompat.from(this).createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW).setName("Guard").build(),
        )
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("Guard on")
            .setContentText("Watching for an earthquake")
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .addAction(0, "Turn off", serviceIntent(ACTION_TURN_OFF))
            .setOngoing(true)
            .build()
    }

    private fun serviceIntent(action: String): PendingIntent = PendingIntent.getService(
        this, action.hashCode(), Intent(this, GuardService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE,
    )

    /** Wake-up variant when the phone has one, so batches are delivered with the screen off. */
    private fun SensorManager.sensor(type: Int): Sensor? = getDefaultSensor(type, true) ?: getDefaultSensor(type)

    companion object {
        const val ACTION_OK = "app.rubblemesh.guard.OK"
        const val ACTION_SOS_NOW = "app.rubblemesh.guard.SOS_NOW"
        private const val ACTION_COUNTDOWN_EXPIRED = "app.rubblemesh.guard.COUNTDOWN_EXPIRED"
        private const val ACTION_MEASURE_HEIGHT = "app.rubblemesh.guard.MEASURE_HEIGHT"
        private const val EXTRA_EVENT_MS = "event_ms"
        private const val EXTRA_EVENT_AT = "event_at"
        private const val ACTION_TURN_OFF = "app.rubblemesh.guard.TURN_OFF"
        private const val CHANNEL_ID = "guard"
        private const val NOTIFICATION_ID = 2
        private const val COUNTDOWN_MS = 60_000L
        private const val PRESSURE_PERIOD_US = 1_000_000
        private const val PRESSURE_LATENCY_US = 10_000_000
        private const val ACCEL_PERIOD_US = 40_000 // 25 Hz
        private const val ACCEL_LATENCY_US = 3_000_000

        /** Starts Guard from the foreground (Settings) or from BOOT_COMPLETED. */
        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, GuardService::class.java)) }
                .onFailure { EventLog.add("✗ cannot start Guard: ${it.message}") }
        }

        fun stop(context: Context) = context.stopService(Intent(context, GuardService::class.java))

        /** Countdown answer from the in-app UI. */
        fun send(context: Context, action: String) {
            runCatching { context.startService(Intent(context, GuardService::class.java).setAction(action)) }
        }
    }
}
