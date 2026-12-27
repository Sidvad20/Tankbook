package com.tankbook.car

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.tankbook.car.obd.CarSession
import com.tankbook.car.obd.Link
import com.tankbook.car.obd.TripLogger
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Waits for the car's adapter and logs drives, with the screen off or Tankbook closed. */
class ObdService : Service() {
    private lateinit var store: Store
    private var worker: Thread? = null
    @Volatile private var stop = false
    @Volatile private var link: CarLink? = null
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        store = Store(this)
        try {
            ServiceCompat.startForeground(this, 1, note(Live.text),
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0)
        } catch (e: RuntimeException) {
            // Permission taken away, or Android won't allow it right now. Opening Tankbook starts it again.
            Live.log("Could not start: ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        if (worker == null) worker = Thread(::work, "obd").also { it.start() }
        // Asked to connect now: stop waiting. A working connection is left alone.
        else if (Live.phase == "waiting") worker?.interrupt()
        return START_STICKY
    }

    override fun onDestroy() {
        stop = true
        worker?.interrupt()
        runCatching { link?.close() }
        awake(0)
        Live.reset()
        super.onDestroy()
    }

    /** Keeps the phone's processor on for [ms]; 0 lets it sleep. */
    @SuppressLint("Wakelock")
    @Synchronized private fun awake(ms: Long) {
        val w = wake ?: getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Tankbook:drive").apply { setReferenceCounted(false) }.also { wake = it }
        if (ms > 0) w.acquire(ms) else if (w.isHeld) w.release()
    }

    private fun work() {
        val trips = TripLogger { t ->
            store.finish(t)
            Live.log("Drive saved: %.1f km".format(Locale.US, t.distance()))
        }
        store.current?.let(trips::resume)
        var quick = true // the first try is a direct connection, for someone sitting in the car with the app open
        while (!stop) {
            var l: CarLink? = null
            try {
                show("waiting", "Waiting for the car")
                trips.quiet(System.currentTimeMillis())
                keep(trips)
                l = connect(quick)
                link = l
                awake(10 * 60_000L)
                run(l, trips)
            } catch (_: InterruptedException) {
                quick = true
            } catch (e: IOException) {
                Live.log(e.message ?: "Bluetooth problem")
                quick = false
            } catch (e: SecurityException) {
                Live.log("Bluetooth permission is missing")
                stopSelf()
                return
            } catch (e: RuntimeException) {
                Live.log("Problem: $e")
                quick = false
            } finally {
                runCatching { l?.close() }
                link = null
                Live.session = null
            }
            if (!stop) {
                show("waiting", "Waiting for the car")
                // While a drive is open, try again fast.
                try { Thread.sleep(if (trips.current() != null || quick) 3_000 else 20_000) } catch (_: InterruptedException) { quick = true }
            }
        }
    }

    private fun connect(quick: Boolean): CarLink {
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter ?: throw IOException("This phone has no Bluetooth")
        if (!adapter.isEnabled) throw IOException("Bluetooth is off")
        val device = adapter.getRemoteDevice(store.mac ?: throw IOException("No adapter chosen"))
        if (!store.ble) return ClassicLink(adapter, device).also { try { it.open() } catch (e: Exception) { it.close(); throw e } }
        val b = BleLink(this, device)
        link = b
        try {
            if (quick) b.open(patient = false, waitMs = 15_000) else b.open(patient = true, waitMs = 4 * 60_000)
        } catch (e: Exception) {
            b.close()
            throw e
        }
        return b
    }

    private fun run(l: CarLink, trips: TripLogger) {
        val logged = Link { c, t -> l.ask(c, t).also { r -> Live.traffic(c, r) } }
        val s = CarSession(logged, trips, System.currentTimeMillis())
        Live.session = s
        var savedAt = 0L
        while (!stop) {
            val wait = s.step(System::currentTimeMillis)
            val now = System.currentTimeMillis()
            val t = trips.current()
            Live.trip = t?.let { Live.TripNow(it.distance(), it.minutes(), it.litres()) }
            if (s.car) show("driving", if (t != null) "Driving · %.1f km".format(Locale.US, t.distance()) else "Connected to the car")
            else show("connected", "Adapter connected, car is off")
            if (s.car || s.idleFor(now) < 10 * 60_000L) awake(2 * 60_000L)
            if (now - savedAt > 10_000) { savedAt = now; keep(trips) }
            if (wait > 0) Thread.sleep(wait)
        }
    }

    private var kept: String? = null
    private fun keep(trips: TripLogger) {
        val t = trips.current()
        val line = t?.line()
        if (line == kept) return
        kept = line
        store.current = t
    }

    private fun show(phase: String, text: String) {
        Live.phase = phase
        if (text == Live.text) return
        Live.text = text
        getSystemService(NotificationManager::class.java).notify(1, note(text))
    }

    private fun note(text: String): Notification {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("car", "Car adapter", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        return NotificationCompat.Builder(this, "car")
            .setSmallIcon(R.drawable.ic_car)
            .setContentTitle(text)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .build()
    }

    companion object {
        val permissions: Array<String>
            get() = if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
                else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

        fun allowed(c: Context) = permissions.all { ContextCompat.checkSelfPermission(c, it) == PackageManager.PERMISSION_GRANTED }

        /** Starts logging if an adapter is paired and logging is on; does nothing otherwise. */
        fun start(c: Context) {
            val s = Store(c)
            if (s.mac == null || !s.on || !allowed(c)) return
            try { ContextCompat.startForegroundService(c, Intent(c, ObdService::class.java)) }
            catch (e: RuntimeException) { Live.log("Could not start: ${e.message}") }
        }

        fun stop(c: Context) { c.stopService(Intent(c, ObdService::class.java)) }
    }
}

/** What's happening now, for the Trips tab. */
object Live {
    class TripNow(val km: Double, val minutes: Int, val litres: Double?)

    @Volatile var phase = "off"
    @Volatile var text = "Waiting for the car"
    @Volatile var session: CarSession? = null
    @Volatile var trip: TripNow? = null

    private val lines = ArrayDeque<String>()
    private val last = HashMap<String, String>()

    @Synchronized fun log(s: String) {
        lines.addLast(SimpleDateFormat("dd MMM HH:mm:ss", Locale.US).format(Date()) + "  " + s)
        while (lines.size > 80) lines.removeFirst()
    }

    /** Only the newest answer to each question is kept. */
    @Synchronized fun traffic(command: String, reply: String) { last[command] = reply.replace(Regex("[\\r\\n>]+"), " ").trim().take(120) }

    @Synchronized fun dump() = (lines + "" + last.toSortedMap().map { "${it.key} -> ${it.value}" }).joinToString("\n")

    fun reset() { phase = "off"; session = null; trip = null; text = "Waiting for the car" }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) ObdService.start(context)
    }
}
