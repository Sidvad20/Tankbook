package com.tankbook.car

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import android.content.Context
import com.tankbook.car.obd.Link
import java.io.Closeable
import java.io.IOException
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

abstract class CarLink : Link, Closeable

/** Collects what the adapter sends until its ">" prompt. */
private class Inbox {
    private val q = LinkedBlockingQueue<String>()
    @Volatile var dead: String? = null

    fun add(s: String) { q.add(s) }
    fun clear() = q.clear()
    fun die(why: String) { dead = why; q.add("") }

    fun untilPrompt(timeoutMs: Int): String {
        val end = System.nanoTime() + timeoutMs * 1_000_000L
        val sb = StringBuilder()
        while (true) {
            dead?.let { throw IOException(it) }
            val left = (end - System.nanoTime()) / 1_000_000
            if (left <= 0) return sb.toString()
            q.poll(left, TimeUnit.MILLISECONDS)?.let(sb::append)
            if (sb.contains('>')) return sb.toString()
            // A faulty adapter that never stops talking.
            if (sb.length > 8192) return ""
        }
    }
}

/** Bluetooth LE adapters ("iPhone compatible"): Vgate iCar Pro, vLinker, Veepeak BLE, OBDLink CX and most clones. */
@SuppressLint("MissingPermission")
class BleLink(private val context: Context, private val device: BluetoothDevice) : CarLink() {
    private val inbox = Inbox()
    private val events = LinkedBlockingQueue<String>()
    private var gatt: BluetoothGatt? = null
    private var tx: BluetoothGattCharacteristic? = null

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, state: Int) {
            if (state == BluetoothProfile.STATE_CONNECTED) events.add("connected")
            else if (state == BluetoothProfile.STATE_DISCONNECTED) { events.add("gone"); inbox.die("The adapter disconnected") }
        }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) { events.add("services") }
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) { events.add("notify") }
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) { events.add("sent") }
        @Deprecated("Android 12 and earlier")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (android.os.Build.VERSION.SDK_INT < 33) inbox.add(String(c.value ?: return, Charsets.ISO_8859_1))
        }
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            inbox.add(String(value, Charsets.ISO_8859_1))
        }
    }

    /** [patient]: Android itself waits, at low power, until the adapter comes into range. */
    fun open(patient: Boolean, waitMs: Long) {
        val g = device.connectGatt(context, patient, callback, BluetoothDevice.TRANSPORT_LE) ?: throw IOException("Bluetooth is off")
        gatt = g
        expect("connected", waitMs)
        Thread.sleep(300)
        g.discoverServices()
        expect("services", 15_000)
        val (rx, write) = pick(g) ?: throw IOException("This doesn't look like an OBD adapter")
        tx = write
        g.setCharacteristicNotification(rx, true)
        rx.getDescriptor(CCCD)?.let { d ->
            val v = if (rx.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            if (android.os.Build.VERSION.SDK_INT >= 33) g.writeDescriptor(d, v)
            else @Suppress("DEPRECATION") { d.value = v; g.writeDescriptor(d) }
            expect("notify", 5_000)
        }
    }

    private fun expect(what: String, ms: Long) {
        val end = System.nanoTime() + ms * 1_000_000
        while (true) {
            val e = events.poll((end - System.nanoTime()) / 1_000_000, TimeUnit.MILLISECONDS) ?: throw IOException("No answer from the adapter")
            if (e == what) return
            if (e == "gone") throw IOException("The adapter disconnected")
        }
    }

    /** The adapter's serial port: a known pair if it has one, or else any service that can both send and notify. */
    private fun pick(g: BluetoothGatt): Pair<BluetoothGattCharacteristic, BluetoothGattCharacteristic>? {
        for ((s, r, w) in KNOWN) {
            val svc = g.getService(UUID.fromString(s)) ?: continue
            val rx = svc.getCharacteristic(UUID.fromString(r)) ?: continue
            val wr = svc.getCharacteristic(UUID.fromString(w)) ?: continue
            return rx to wr
        }
        for (svc in g.services) {
            if (svc.uuid.toString().startsWith("000018") && !svc.uuid.toString().startsWith("000018f0")) continue
            val rx = svc.characteristics.firstOrNull { it.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0 } ?: continue
            val wr = svc.characteristics.firstOrNull { it.properties and WRITES != 0 } ?: continue
            return rx to wr
        }
        return null
    }

    override fun ask(command: String, timeoutMs: Int): String {
        val g = gatt ?: throw IOException("Not connected")
        val c = tx ?: throw IOException("Not connected")
        inbox.dead?.let { throw IOException(it) }
        inbox.clear()
        events.clear()
        val data = (command + "\r").toByteArray(Charsets.ISO_8859_1)
        val type = if (c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        val ok = if (android.os.Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(c, data, type) == 0
            else @Suppress("DEPRECATION") { c.writeType = type; c.value = data; g.writeCharacteristic(c) }
        if (!ok) { Thread.sleep(200); inbox.dead?.let { throw IOException(it) }; return "" }
        return inbox.untilPrompt(timeoutMs)
    }

    override fun close() {
        gatt?.let { runCatching { it.disconnect() }; runCatching { it.close() } }
        gatt = null
    }

    private companion object {
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        const val WRITES = BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE
        fun short(x: String) = "0000$x-0000-1000-8000-00805f9b34fb"
        /** Service, notify, write. */
        val KNOWN = listOf(
            Triple("e7810a71-73ae-499d-8c15-faa9aef0c3f2", "bef8d6c9-9c21-4c9e-b632-bd58c1009f9f", "bef8d6c9-9c21-4c9e-b632-bd58c1009f9f"),
            Triple(short("18f0"), short("2af0"), short("2af1")),
            Triple(short("fff0"), short("fff1"), short("fff2")),
            Triple(short("ffe0"), short("ffe1"), short("ffe1")),
        )
    }
}

/** Older adapters that pair in the phone's Bluetooth settings. */
@SuppressLint("MissingPermission")
class ClassicLink(private val adapter: BluetoothAdapter, private val device: BluetoothDevice) : CarLink() {
    private val inbox = Inbox()
    private var socket: BluetoothSocket? = null

    fun open() {
        adapter.cancelDiscovery()
        val s = device.createRfcommSocketToServiceRecord(UUID.fromString("00001101-0000-1000-8000-00805f9b34fb"))
        socket = s
        s.connect()
        Thread({
            try {
                val buf = ByteArray(512)
                while (true) {
                    val n = s.inputStream.read(buf)
                    if (n < 0) break
                    inbox.add(String(buf, 0, n, Charsets.ISO_8859_1))
                }
            } catch (_: IOException) {
            }
            inbox.die("The adapter disconnected")
        }, "obd-read").start()
    }

    override fun ask(command: String, timeoutMs: Int): String {
        inbox.dead?.let { throw IOException(it) }
        inbox.clear()
        val out = (socket ?: throw IOException("Not connected")).outputStream
        out.write((command + "\r").toByteArray(Charsets.ISO_8859_1))
        out.flush()
        return inbox.untilPrompt(timeoutMs)
    }

    override fun close() { runCatching { socket?.close() }; socket = null }
}
