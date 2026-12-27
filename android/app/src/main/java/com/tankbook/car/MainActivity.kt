package com.tankbook.car

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.print.PrintAttributes
import android.print.PrintManager
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.webkit.WebViewAssetLoader
import org.json.JSONArray
import org.json.JSONObject

/** Tankbook itself: the web app from the repository root, bundled into the APK. It talks to Android through window.Android. */
class MainActivity : ComponentActivity() {
    private lateinit var web: WebView
    private lateinit var store: Store

    private val loader by lazy {
        WebViewAssetLoader.Builder().addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this)).build()
    }

    private var afterPermission: (() -> Unit)? = null
    private val askPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val next = afterPermission
        afterPermission = null
        if (ObdService.allowed(this)) next?.invoke()
    }
    private val turnOnBluetooth = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { ObdService.start(this) }

    private var pendingSave: String? = null
    private val saveFile = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val text = pendingSave
        pendingSave = null
        val ok = uri != null && text != null &&
            runCatching { contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray()) } }.isSuccess
        web.evaluateJavascript("window.__saved&&window.__saved($ok,${uri == null})", null)
    }

    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private val chooseFile = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val clip = r.data?.clipData
        val many = if (r.resultCode == RESULT_OK && clip != null) Array(clip.itemCount) { clip.getItemAt(it).uri } else null
        fileCallback?.onReceiveValue(many ?: WebChromeClient.FileChooserParams.parseResult(r.resultCode, r.data))
        fileCallback = null
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        store = Store(this)
        web = WebView(this).apply {
            setBackgroundColor(android.graphics.Color.BLACK)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            addJavascriptInterface(Bridge(), "Android")
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                    loader.shouldInterceptRequest(request.url)

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (request.url.host == HOST) return false
                    // Links to other sites open in the browser.
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, request.url)) }
                    return true
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                    fileCallback?.onReceiveValue(null)
                    fileCallback = callback
                    return try {
                        chooseFile.launch(params.createIntent().putExtra(Intent.EXTRA_ALLOW_MULTIPLE, params.mode == FileChooserParams.MODE_OPEN_MULTIPLE))
                        true
                    } catch (e: ActivityNotFoundException) {
                        fileCallback = null
                        false
                    }
                }
            }
        }
        // A WebView ignores its own padding, so a frame keeps it clear of the status bar, camera, navigation bar and keyboard.
        val frame = FrameLayout(this).apply {
            setBackgroundColor(android.graphics.Color.BLACK)
            addView(web, FrameLayout.LayoutParams(-1, -1))
        }
        ViewCompat.setOnApplyWindowInsetsListener(frame) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            v.updatePadding(left = b.left, top = b.top, right = b.right, bottom = b.bottom)
            WindowInsetsCompat.CONSUMED
        }
        setContentView(frame)
        web.loadUrl("https://$HOST/assets/web/index.html")

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                web.evaluateJavascript("!!(window.__back&&window.__back())") { if (it != "true") moveTaskToBack(true) }
            }
        })
    }

    override fun onResume() {
        super.onResume()
        web.onResume()
        if (Live.phase == "off") ObdService.start(this)
    }

    override fun onPause() {
        super.onPause()
        stopScan()
        web.onPause()
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }

    private val bluetooth: BluetoothAdapter? get() = getSystemService(BluetoothManager::class.java)?.adapter

    /** Runs [then] once Tankbook may use Bluetooth, asking first if needed. */
    private fun withPermission(then: () -> Unit) {
        if (ObdService.allowed(this)) return then()
        afterPermission = then
        askPermission.launch(ObdService.permissions + if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.POST_NOTIFICATIONS) else emptyArray())
    }

    // ---------------------------------------------------------------- finding an adapter

    private val found = LinkedHashMap<String, JSONObject>()
    private var scanning = false

    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(type: Int, r: ScanResult) {
            val name = r.scanRecord?.deviceName ?: runCatching { r.device.name }.getOrNull() ?: return
            add(r.device.address, name, true)
        }
        override fun onScanFailed(code: Int) { scanning = false; Live.log("Search failed ($code)") }
    }

    private fun add(mac: String, name: String, ble: Boolean) = synchronized(found) {
        found[mac + ble] = JSONObject().put("mac", mac).put("name", name).put("ble", ble).put("likely", LIKELY.containsMatchIn(name))
    }

    @SuppressLint("MissingPermission")
    private fun startScan() {
        val a = bluetooth ?: return
        if (!a.isEnabled) {
            runCatching { turnOnBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
            return
        }
        stopScan()
        synchronized(found) { found.clear() }
        // The logger would hold on to a paired adapter, which then doesn't show up in a search.
        ObdService.stop(this)
        runCatching {
            for (d in a.bondedDevices) if (d.type != BluetoothDevice.DEVICE_TYPE_LE) add(d.address, d.name ?: continue, false)
            a.bluetoothLeScanner?.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scanCallback)
            scanning = true
        }.onFailure { Live.log("Search failed: ${it.message}") }
        web.postDelayed(::stopScan, 25_000)
    }

    @SuppressLint("MissingPermission")
    private fun stopScan() {
        if (!scanning) return
        scanning = false
        runCatching { bluetooth?.bluetoothLeScanner?.stopScan(scanCallback) }
    }

    private fun state(): String {
        val s = Live.session
        val live = JSONObject()
        if (s != null) {
            s.volts?.let { live.put("volts", it) }
            if (s.car) {
                s.speed?.let { live.put("speed", it) }
                s.rpm?.let { live.put("rpm", it) }
                s.coolant?.let { live.put("cool", it) }
                s.boost?.let { live.put("boost", it) }
            }
        }
        val o = JSONObject()
            .put("paired", store.mac != null).put("name", store.name).put("veh", store.vehicle).put("on", store.on)
            .put("perm", ObdService.allowed(this))
            .put("radio", runCatching { bluetooth?.isEnabled }.getOrNull() == true)
            .put("phase", Live.phase).put("live", live)
            .put("scanning", scanning)
            .put("found", synchronized(found) { JSONArray(found.values.sortedByDescending { it.optBoolean("likely") }) })
            .put("free", store.unrestricted())
        Live.trip?.let { o.put("trip", JSONObject().put("km", it.km).put("mins", it.minutes).put("fuel", it.litres ?: JSONObject.NULL)) }
        return o.toString()
    }

    inner class Bridge {
        /** Everything the Trips tab shows about the adapter. */
        @JavascriptInterface fun car(): String = state()

        /** Finished drives Tankbook hasn't saved yet. They stay here until [carTaken]. */
        @JavascriptInterface fun carDrives(): String = store.finished().toString()

        @JavascriptInterface fun carTaken(ids: String) { runCatching { store.drop(JSONArray(ids)) } }

        @JavascriptInterface fun carSearch() = runOnUiThread { withPermission(::startScan) }

        @JavascriptInterface fun carSearchStop() = runOnUiThread { stopScan(); ObdService.start(this@MainActivity) }

        @JavascriptInterface fun carPair(mac: String, name: String, ble: Boolean, vehicle: String) = runOnUiThread {
            if (!BluetoothAdapter.checkBluetoothAddress(mac)) return@runOnUiThread
            stopScan()
            ObdService.stop(this@MainActivity)
            store.mac = mac; store.name = name; store.ble = ble; store.vehicle = vehicle; store.on = true
            // Give the last connection a moment to let go.
            web.postDelayed({ ObdService.start(this@MainActivity) }, 800)
        }

        @JavascriptInterface fun carForget() = runOnUiThread { ObdService.stop(this@MainActivity); store.mac = null }

        @JavascriptInterface fun carVehicle(id: String) { store.vehicle = id }

        @JavascriptInterface fun carOn(on: Boolean) = runOnUiThread {
            store.on = on
            if (on) withPermission { ObdService.start(this@MainActivity) } else ObdService.stop(this@MainActivity)
        }

        /** Tries the adapter right away instead of waiting for it. */
        @JavascriptInterface fun carNow() = runOnUiThread {
            withPermission {
                if (bluetooth?.isEnabled == false) runCatching { turnOnBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
                else ObdService.start(this@MainActivity)
            }
        }

        @JavascriptInterface fun carLog(): String =
            "Tankbook ${packageManager.getPackageInfo(packageName, 0).versionName}, Android ${Build.VERSION.RELEASE}, ${Build.MODEL}\n" +
                "Adapter: ${store.name} ${if (store.ble) "LE" else "classic"} ${Live.session?.adapter ?: ""}\n\n" + Live.dump()

        /** Asks Android not to put Tankbook to sleep, so drives log with the phone in a pocket. */
        @SuppressLint("BatteryLife")
        @JavascriptInterface fun carUnrestrict() = runOnUiThread {
            runCatching { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) }
        }

        @JavascriptInterface fun save(filename: String, data: String) = runOnUiThread { pendingSave = data; saveFile.launch(filename) }

        @JavascriptInterface fun print() = runOnUiThread {
            getSystemService(PrintManager::class.java)
                .print("Tankbook report", web.createPrintDocumentAdapter("Tankbook report"), PrintAttributes.Builder().build())
        }
    }

    private companion object {
        const val HOST = "appassets.androidplatform.net"
        val LIKELY = Regex("obd|elm|v-?link|vgate|icar|veepeak|carista|konnwei|kw90|scan|viecar", RegexOption.IGNORE_CASE)
    }
}
