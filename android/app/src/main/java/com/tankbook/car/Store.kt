package com.tankbook.car

import android.content.Context
import android.os.PowerManager
import androidx.core.content.edit
import com.tankbook.car.obd.Trip
import org.json.JSONArray
import org.json.JSONObject

/** The paired adapter, the drive in progress and finished drives waiting for Tankbook to take them. */
class Store(private val context: Context) {
    private val p = context.applicationContext.getSharedPreferences("car", Context.MODE_PRIVATE)

    var mac: String? get() = p.getString("mac", null); set(v) = p.edit { putString("mac", v) }
    var name: String get() = p.getString("name", null) ?: "Adapter"; set(v) = p.edit { putString("name", v) }
    var ble: Boolean get() = p.getBoolean("ble", true); set(v) = p.edit { putBoolean("ble", v) }
    /** Tankbook's id for the car this adapter sits in. */
    var vehicle: String get() = p.getString("veh", null) ?: ""; set(v) = p.edit { putString("veh", v) }
    var on: Boolean get() = p.getBoolean("on", true); set(v) = p.edit { putBoolean("on", v) }

    var current: Trip?
        get() = p.getString("trip", null)?.let(Trip::parse)
        set(v) = p.edit { putString("trip", v?.line()) }

    fun finished(): JSONArray = synchronized(LOCK) {
        runCatching { JSONArray(p.getString("done", null) ?: "[]") }.getOrDefault(JSONArray())
    }

    fun finish(t: Trip) = synchronized(LOCK) {
        val all = finished()
        all.put(JSONObject()
            .put("id", "obd" + t.start.toString(36))
            .put("veh", vehicle)
            .put("start", t.start)
            .put("km", Math.round(t.distance() * 10) / 10.0)
            .put("mins", t.minutes())
            .put("top", Math.round(t.top))
            .put("fuel", t.litres()?.let { Math.round(it * 100) / 100.0 } ?: JSONObject.NULL))
        // Written to disk before the drive in progress is forgotten.
        p.edit(commit = true) { putString("done", all.toString()); remove("trip") }
    }

    /** Tankbook has saved these. */
    fun drop(ids: JSONArray) = synchronized(LOCK) {
        val gone = (0 until ids.length()).map { ids.optString(it) }.toSet()
        val all = finished()
        val left = JSONArray()
        for (i in 0 until all.length()) all.optJSONObject(i)?.let { if (it.optString("id") !in gone) left.put(it) }
        p.edit(commit = true) { putString("done", left.toString()) }
    }

    fun unrestricted() = context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)

    private companion object { val LOCK = Any() }
}
