package com.yilocal.control

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var decoder: VideoDecoder
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var etIp: EditText
    private lateinit var etSsid: EditText
    private lateinit var etApPass: EditText
    private lateinit var etKey: EditText
    private lateinit var etPort: EditText
    private lateinit var etManualKey: EditText
    private lateinit var etUserKey: EditText
    private lateinit var etLabelPass: EditText
    private lateinit var etFtpHost: EditText
    private lateinit var etFtpPort: EditText
    private lateinit var etFtpUser: EditText
    private lateinit var etFtpPass: EditText
    private lateinit var etFtpExtraPath: EditText
    private lateinit var cbFtpEnabled: CheckBox
    private lateinit var cbFtpCommon: CheckBox
    private lateinit var cbReturnHome: CheckBox
    private lateinit var etHomeSsid: EditText
    private lateinit var etHomePass: EditText
    private lateinit var etBindKey: EditText
    private lateinit var btnBridge: Button
    private lateinit var btnScanCams: Button
    private lateinit var btnDiag: Button
    private lateinit var tvBridgeStatus: TextView
    private lateinit var bridgeList: LinearLayout
    private lateinit var tvSteps: TextView
    private var bridgeListSignature: String = ""
    private lateinit var cbConnectAp: CheckBox
    private lateinit var cbReconnect: CheckBox
    private lateinit var btnConnect: Button
    private lateinit var btnDisconnect: Button
    private lateinit var btnWifi: Button
    private lateinit var btnBle: Button

    private lateinit var surfaceView: SurfaceView
    private lateinit var tvVideoOverlay: TextView
    private lateinit var tvStats: TextView
    private lateinit var btnSnapshot: Button
    private lateinit var btnHd: Button
    private lateinit var btnSd: Button
    private lateinit var btnAuto: Button

    private lateinit var btnUp: Button
    private lateinit var btnDown: Button
    private lateinit var btnLeft: Button
    private lateinit var btnRight: Button
    private lateinit var btnStop: Button
    private lateinit var btnNight: Button
    private lateinit var btnLed: Button
    private lateinit var btnFlip: Button
    private lateinit var btnTrack: Button
    private lateinit var btnReboot: Button

    private lateinit var tvApiUrl: TextView
    private lateinit var tvApiKey: TextView
    private lateinit var btnShowKey: Button
    private lateinit var btnCopyUrl: Button
    private lateinit var btnCopyKey: Button
    private lateinit var btnRegen: Button

    private lateinit var tvDiag: TextView
    private lateinit var tvLogs: TextView
    private lateinit var logsScroll: ScrollView

    private lateinit var headerPill: TextView
    private lateinit var headerState: TextView
    private lateinit var headerDevice: TextView

    private var showKey = false
    private var nightModeIndex = 2 // 0 IR, 1 Color, 2 Auto
    private var ledOn = true
    private var flipped = false
    private var tracking = false
    private var pendingConnect = false
    private var pendingWifiScan = false
    private var lastLogsHash = 0
    private var lastDiagAt = 0L

    private val pollRunnable = object : Runnable {
        override fun run() {
            refreshUi()
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Engine.init(applicationContext)
        buildUi()
        decoder = VideoDecoder { Engine.log(it) }
        Engine.attachDecoder(decoder)
        decoder.start()
        if (!hasLocationPermission()) {
            requestLocationPermission(false)
            pendingConnect = false // solo pedir el permiso; la conexión se inicia al pulsar el botón
        }
        handler.post(pollRunnable)
    }

    override fun onDestroy() {
        handler.removeCallbacks(pollRunnable)
        decoder.stop()
        Engine.attachDecoder(null)
        super.onDestroy()
    }

    private fun hasLocationPermission(): Boolean {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestLocationPermission(forWifiScan: Boolean) {
        pendingWifiScan = forWifiScan
        if (!forWifiScan) pendingConnect = true
        requestPermissions(
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ),
            1001
        )
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != 1001) return
        val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            toast("Sin permiso de ubicación Android 7-9 no permite escanear WiFi; se intentará con la red ya guardada.")
        }
        if (pendingWifiScan) {
            pendingWifiScan = false
            if (granted) startWifiScan() else startWifiScan()
        }
        if (pendingConnect) {
            pendingConnect = false
            continueConnectAfterPermission()
        }
    }

    private fun continueConnectAfterPermission() {
        if (Build.VERSION.SDK_INT < 29 && !WifiAssistant.isLocationEnabled(this)) {
            AlertDialog.Builder(this)
                .setTitle("Activar Ubicación")
                .setMessage("Android 7 exige la Ubicación activada para que las apps puedan conectarse y escanear redes WiFi. La app no usa tu ubicación ni la envía a ningún sitio.\n\nÁbrela en Ajustes y vuelve a pulsar Conectar, o continúa si ya estás conectado a la WiFi de la cámara.")
                .setPositiveButton("Abrir Ajustes") { _, _ ->
                    try {
                        startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                    } catch (_: Throwable) {
                    }
                }
                .setNegativeButton("Continuar") { _, _ -> doConnect() }
                .show()
        } else {
            doConnect()
        }
    }

    private fun doConnect() {
        saveFields()
        val svc = Intent(this, LocalService::class.java)
        try {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc) else startService(svc)
        } catch (e: Throwable) {
            Engine.log("No se pudo iniciar el servicio en primer plano: ${e.message}")
        }
        Engine.startConnect()
        toast("Iniciando conexión automática…")
    }

    private fun saveFields() {
        val port = etPort.text.toString().toIntOrNull() ?: 8080
        val ftpPort = etFtpPort.text.toString().toIntOrNull() ?: 21
        Engine.saveConfig(
            EngineConfig(
                ip = etIp.text.toString(),
                ssid = etSsid.text.toString(),
                apPass = etApPass.text.toString(),
                labelPass = etLabelPass.text.toString(),
                manualKey = etManualKey.text.toString(),
                userKey = etUserKey.text.toString(),
                deviceKey = etKey.text.toString(),
                ftpEnabled = cbFtpEnabled.isChecked,
                ftpHost = etFtpHost.text.toString(),
                ftpPort = ftpPort,
                ftpUser = etFtpUser.text.toString(),
                ftpPass = etFtpPass.text.toString(),
                ftpTryCommon = cbFtpCommon.isChecked,
                ftpExtraPath = etFtpExtraPath.text.toString(),
                homeSsid = etHomeSsid.text.toString(),
                homePass = etHomePass.text.toString(),
                bindKey = etBindKey.text.toString(),
                deviceId = Engine.camDeviceId,
                serial = Engine.camSerial,
                mac = Engine.camMac,
                apiPort = port,
                newApiKey = Engine.apiKey,
                reconnect = cbReconnect.isChecked,
                connectAp = cbConnectAp.isChecked,
                resolution = Engine.preferredResolution
            )
        )
    }

    // ------------------------------------------------------------------ UI

    private fun buildUi() {
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Palette.BG)

        // Header
        val header = LinearLayout(this)
        header.orientation = LinearLayout.VERTICAL
        header.setPadding(Ui.dp(this, 18), Ui.dp(this, 16), Ui.dp(this, 18), Ui.dp(this, 14))
        val grad = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(Palette.HEADER_DARK, Palette.HEADER))
        header.background = grad
        root.addView(header)

        val title = TextView(this)
        title.text = "CamaraFull"
        title.textSize = 24f
        title.setTextColor(Color.WHITE)
        title.setTypeface(Typeface.DEFAULT_BOLD)
        title.letterSpacing = 0.03f
        header.addView(title)

        val subtitle = TextView(this)
        subtitle.text = "v1.1.0 · Control local YI IoT (PPPP/TNP) · puente WiFi multi-cámara"
        subtitle.textSize = 12f
        subtitle.setTextColor(Color.parseColor("#B9DED8"))
        header.addView(subtitle)

        val headerRow = LinearLayout(this)
        headerRow.orientation = LinearLayout.HORIZONTAL
        headerRow.gravity = Gravity.CENTER_VERTICAL
        val hlp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        hlp.topMargin = Ui.dp(this, 10)
        headerRow.layoutParams = hlp
        headerPill = Ui.pill(this, "DESCONECTADO", Palette.NEUTRAL, Palette.NEUTRAL_BG)
        headerRow.addView(headerPill)
        val spacer = View(this)
        headerRow.addView(spacer, LinearLayout.LayoutParams(0, 1, 1f))
        headerDevice = TextView(this)
        headerDevice.text = "ID ${Engine.camDeviceId}"
        headerDevice.textSize = 10.5f
        headerDevice.setTextColor(Color.parseColor("#B9DED8"))
        headerDevice.setSingleLine(true)
        headerRow.addView(headerDevice)
        header.addView(headerRow)
        headerState = TextView(this)
        headerState.text = "Desconectado"
        headerState.textSize = 11.5f
        headerState.setTextColor(Color.parseColor("#E6FFFB"))
        headerState.setPadding(0, Ui.dp(this, 6), 0, 0)
        header.addView(headerState)

        // Scroll body
        val scroll = ScrollView(this)
        scroll.isFillViewport = true
        scroll.setBackgroundColor(Palette.BG)
        val slp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        root.addView(scroll, slp)
        val content = LinearLayout(this)
        content.orientation = LinearLayout.VERTICAL
        content.setPadding(Ui.dp(this, 14), Ui.dp(this, 14), Ui.dp(this, 14), Ui.dp(this, 10))
        scroll.addView(content)

        buildConnectionCard(content)
        buildVideoCard(content)
        buildControlsCard(content)
        buildBridgeCard(content)
        buildApiCard(content)
        buildDiagnosticsCard(content)

        val footer = TextView(this)
        footer.text = "Todo el tráfico va por tu red local. No se usan servidores de YI. minSdk 24 (Android 7+)."
        footer.textSize = 10.5f
        footer.setTextColor(Palette.MUTED)
        footer.gravity = Gravity.CENTER
        footer.setPadding(Ui.dp(this, 8), Ui.dp(this, 4), Ui.dp(this, 8), Ui.dp(this, 18))
        content.addView(footer)

        setContentView(root)
    }

    private fun buildConnectionCard(content: LinearLayout) {
        val card = Ui.card(this)
        content.addView(card)
        card.addView(Ui.title(this, "Conexión automática"))
        card.addView(
            Ui.label(
                this,
                "Un solo botón: conecta la WiFi de la cámara, enlaza proceso y sockets a esa red aunque haya VPN o datos móviles, descubre la cámara por UDP 32108, prueba claves (manual, FTP, guardada, etiqueta), autentica TNP y solicita el vídeo."
            )
        )
        etIp = Ui.edit(this, "IP de la cámara (192.168.10.1)", Engine.cameraIp)
        Ui.fieldRow(this, card, "IP LOCAL DE LA CÁMARA", etIp)
        etSsid = Ui.edit(this, "SSID WiFi de la cámara", Engine.cameraSsid)
        Ui.fieldRow(this, card, "RED WiFi DE LA CÁMARA (AP O WiFi DE CASA)", etSsid)
        etApPass = Ui.edit(this, "Contraseña del AP / WiFi", Engine.apPassword)
        Ui.fieldRow(this, card, "CONTRASEÑA DE LA WiFi AP / ETIQUETA", etApPass)

        card.addView(Ui.divider(this))
        card.addView(Ui.title(this, "Autenticación de la cámara"))
        card.addView(
            Ui.label(
                this,
                "Se prueban en orden: clave P2P manual → claves recuperadas por FTP → clave guardada para este UID → device key → user key → contraseña de etiqueta → 12345678. Si una clave es rechazada se prueba la siguiente en la misma sesión PPPP."
            )
        )
        etManualKey = Ui.edit(this, "Clave P2P manual de 15 caracteres (opcional, se prueba primero)", Engine.manualP2pKey)
        Ui.fieldRow(this, card, "CLAVE P2P MANUAL", etManualKey)
        etLabelPass = Ui.edit(this, "Contraseña de etiqueta / etiqueta WiFi", Engine.labelPassword)
        Ui.fieldRow(this, card, "CONTRASEÑA DE ETIQUETA (POR DEFECTO 12345678)", etLabelPass)
        etUserKey = Ui.edit(this, "User key (opcional)", Engine.userKey)
        Ui.fieldRow(this, card, "USER KEY", etUserKey)
        etKey = Ui.edit(this, "Device key / dev_key de 15 caracteres (opcional)", Engine.deviceKey)
        Ui.fieldRow(this, card, "DEVICE KEY / CLAVE GUARDADA", etKey)

        card.addView(Ui.divider(this))
        card.addView(Ui.title(this, "Recuperación por FTP (solo lectura)"))
        val ftpRow1 = Ui.row(this)
        cbFtpEnabled = CheckBox(this)
        cbFtpEnabled.text = "Activar FTP"
        cbFtpEnabled.textSize = 12f
        cbFtpEnabled.setTextColor(Palette.INK)
        cbFtpEnabled.isChecked = Engine.ftpEnabled
        cbFtpCommon = CheckBox(this)
        cbFtpCommon.text = "Probar credenciales comunes"
        cbFtpCommon.textSize = 12f
        cbFtpCommon.setTextColor(Palette.INK)
        cbFtpCommon.isChecked = Engine.ftpTryCommon
        ftpRow1.addView(cbFtpEnabled, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        ftpRow1.addView(cbFtpCommon, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.4f))
        card.addView(ftpRow1)

        val ftpRow2 = Ui.row(this)
        etFtpHost = Ui.edit(this, "Host (vacío = IP cámara)", Engine.ftpHost)
        etFtpPort = Ui.edit(this, "Puerto 21", Engine.ftpPort.toString(), numeric = true)
        ftpRow2.addView(etFtpHost, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 2f))
        ftpRow2.addView(etFtpPort, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(ftpRow2)
        val ftpRow3 = Ui.row(this)
        etFtpUser = Ui.edit(this, "Usuario FTP (opcional)", Engine.ftpUser)
        etFtpPass = Ui.edit(this, "Contraseña FTP (opcional)", Engine.ftpPass)
        ftpRow3.addView(etFtpUser, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        ftpRow3.addView(etFtpPass, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(ftpRow3)
        etFtpExtraPath = Ui.edit(this, "Ruta extra a leer (opcional, ej. /etc/jffs2/yi_cfg.ini)", Engine.ftpExtraPath)
        Ui.fieldRow(this, card, "RUTA FTP EXTRA", etFtpExtraPath)

        card.addView(Ui.divider(this))
        etPort = Ui.edit(this, "Puerto API (8080)", Engine.apiPortPref.toString(), numeric = true)
        Ui.fieldRow(this, card, "PUERTO DE LA API LOCAL", etPort)

        val cbRow = Ui.row(this)
        cbConnectAp = CheckBox(this)
        cbConnectAp.text = "Conectar a la WiFi indicada"
        cbConnectAp.textSize = 12f
        cbConnectAp.setTextColor(Palette.INK)
        cbConnectAp.isChecked = Engine.autoConnectAp
        cbReconnect = CheckBox(this)
        cbReconnect.text = "Reconexión automática"
        cbReconnect.textSize = 12f
        cbReconnect.setTextColor(Palette.INK)
        cbReconnect.isChecked = Engine.autoReconnect
        cbRow.addView(cbConnectAp, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        cbRow.addView(cbReconnect, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(cbRow)

        val row1 = Ui.row(this)
        btnConnect = Ui.rowButton(this, "Conectar automáticamente", primary = true, weight = 2f)
        btnDisconnect = Ui.rowButton(this, "Desconectar", weight = 1f)
        row1.addView(btnConnect)
        row1.addView(btnDisconnect)
        card.addView(row1)

        val row2 = Ui.row(this)
        btnWifi = Ui.rowButton(this, "Escanear WiFi", weight = 1f)
        btnBle = Ui.rowButton(this, "Escanear BLE", weight = 1f)
        row2.addView(btnWifi)
        row2.addView(btnBle)
        card.addView(row2)

        btnConnect.setOnClickListener {
            hideKeyboard()
            if (!hasLocationPermission()) {
                requestLocationPermission(false)
            } else {
                continueConnectAfterPermission()
            }
        }
        btnDisconnect.setOnClickListener {
            Engine.disconnect()
            try {
                stopService(Intent(this, LocalService::class.java))
            } catch (_: Throwable) {
            }
            toast("Desconectado")
        }
        btnWifi.setOnClickListener {
            if (!hasLocationPermission()) requestLocationPermission(true) else startWifiScan()
        }
        btnBle.setOnClickListener { startBleScan() }
    }

    private fun buildVideoCard(content: LinearLayout) {
        val card = Ui.card(this)
        content.addView(card)
        card.addView(Ui.title(this, "Vista en directo"))
        val frame = FrameLayout(this)
        frame.background = Ui.rounded(Color.BLACK, 12, this)
        frame.clipToOutline = true
        val flp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 215))
        frame.layoutParams = flp
        surfaceView = SurfaceView(this)
        frame.addView(surfaceView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        tvVideoOverlay = TextView(this)
        tvVideoOverlay.text = "Sin vídeo\nPulsa «Conectar automáticamente»"
        tvVideoOverlay.textSize = 13f
        tvVideoOverlay.setTextColor(Color.parseColor("#D7F3EF"))
        tvVideoOverlay.gravity = Gravity.CENTER
        tvVideoOverlay.setPadding(Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12))
        frame.addView(tvVideoOverlay, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        card.addView(frame)

        surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                decoder.setSurface(holder.surface)
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                decoder.setSurface(holder.surface)
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                decoder.setSurface(null)
            }
        })

        tvStats = Ui.label(this, "Esperando conexión…", 12f, Palette.MUTED)
        tvStats.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 2))
        card.addView(tvStats)

        val row = Ui.row(this)
        btnSnapshot = Ui.rowButton(this, "Instantánea")
        btnHd = Ui.rowButton(this, "HD")
        btnSd = Ui.rowButton(this, "SD")
        btnAuto = Ui.rowButton(this, "Auto")
        row.addView(btnSnapshot)
        row.addView(btnHd)
        row.addView(btnSd)
        row.addView(btnAuto)
        card.addView(row)

        btnSnapshot.setOnClickListener { takeSnapshot() }
        btnHd.setOnClickListener { runAsync { toastResult(Engine.setResolution("hd")) } }
        btnSd.setOnClickListener { runAsync { toastResult(Engine.setResolution("sd")) } }
        btnAuto.setOnClickListener { runAsync { toastResult(Engine.setResolution("auto")) } }
    }

    private fun buildControlsCard(content: LinearLayout) {
        val card = Ui.card(this)
        content.addView(card)
        card.addView(Ui.title(this, "Controles de la cámara"))

        val dpad = LinearLayout(this)
        dpad.orientation = LinearLayout.VERTICAL
        dpad.gravity = Gravity.CENTER_HORIZONTAL
        card.addView(dpad)

        fun padButton(text: String, dir: String, size: Int = 62): Button {
            val b = Ui.button(this, text, primary = true)
            b.textSize = 20f
            b.setPadding(0, 0, 0, 0)
            val lp = LinearLayout.LayoutParams(Ui.dp(this, size), Ui.dp(this, 50))
            lp.setMargins(Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4))
            b.layoutParams = lp
            b.setOnTouchListener { _, ev ->
                when (ev.action) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        b.alpha = 0.6f
                        runAsync { Engine.ptz(dir, 450) }
                        true
                    }
                    android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                        b.alpha = 1f
                        runAsync { Engine.ptz("stop", 0) }
                        true
                    }
                    else -> false
                }
            }
            return b
        }

        val rowUp = LinearLayout(this)
        rowUp.gravity = Gravity.CENTER_HORIZONTAL
        btnUp = padButton("▲", "up")
        rowUp.addView(btnUp)
        dpad.addView(rowUp)

        val rowMid = LinearLayout(this)
        rowMid.gravity = Gravity.CENTER_HORIZONTAL
        btnLeft = padButton("◀", "left")
        btnStop = padButton("■", "stop")
        btnRight = padButton("▶", "right")
        rowMid.addView(btnLeft)
        rowMid.addView(btnStop)
        rowMid.addView(btnRight)
        dpad.addView(rowMid)

        val rowDown = LinearLayout(this)
        rowDown.gravity = Gravity.CENTER_HORIZONTAL
        btnDown = padButton("▼", "down")
        rowDown.addView(btnDown)
        dpad.addView(rowDown)

        card.addView(Ui.divider(this))

        val rowA = Ui.row(this)
        btnNight = Ui.rowButton(this, "Modo noche: Auto", weight = 1f)
        btnLed = Ui.rowButton(this, "LED: On", weight = 1f)
        rowA.addView(btnNight)
        rowA.addView(btnLed)
        card.addView(rowA)

        val rowB = Ui.row(this)
        btnFlip = Ui.rowButton(this, "Girar 180°: No", weight = 1f)
        btnTrack = Ui.rowButton(this, "Seguimiento: No", weight = 1f)
        rowB.addView(btnFlip)
        rowB.addView(btnTrack)
        card.addView(rowB)

        val rowC = Ui.row(this)
        btnReboot = Ui.rowButton(this, "Reiniciar cámara", weight = 1f)
        rowC.addView(btnReboot)
        card.addView(rowC)

        btnNight.setOnClickListener {
            nightModeIndex = (nightModeIndex + 1) % 3
            val name = listOf("ir", "color", "auto")[nightModeIndex]
            btnNight.text = "Modo noche: " + listOf("IR", "Color", "Auto")[nightModeIndex]
            runAsync { toastResult(Engine.setLightMode(name)) }
        }
        btnLed.setOnClickListener {
            ledOn = !ledOn
            btnLed.text = "LED: " + if (ledOn) "On" else "Off"
            runAsync { toastResult(Engine.setLed(ledOn)) }
        }
        btnFlip.setOnClickListener {
            flipped = !flipped
            btnFlip.text = "Girar 180°: " + if (flipped) "Sí" else "No"
            runAsync { toastResult(Engine.setRotation(flipped)) }
        }
        btnTrack.setOnClickListener {
            tracking = !tracking
            btnTrack.text = "Seguimiento: " + if (tracking) "Sí" else "No"
            runAsync { toastResult(Engine.setTracking(tracking)) }
        }
        btnReboot.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Reiniciar cámara")
                .setMessage("¿Enviar el comando de reinicio a la cámara? Se interrumpirá el vídeo unos segundos.")
                .setPositiveButton("Reiniciar") { _, _ -> runAsync { toastResult(Engine.reboot()) } }
                .setNegativeButton("Cancelar", null)
                .show()
        }
    }

    private fun buildBridgeCard(content: LinearLayout) {
        val card = Ui.card(this)
        content.addView(card)
        card.addView(Ui.title(this, "Puente WiFi multi-cámara"))
        card.addView(
            Ui.label(
                this,
                "Conecta el móvil al AP de una cámara (CAM_…), autentica, envía las credenciales de tu WiFi de casa por TNP 0x1400 (o TCP 6000 ap_bind como alternativa), vuelve a tu WiFi y guarda la cámara en la lista. Repite con cada cámara: la app sirve de puente para enlazarlas todas a tu router."
            )
        )
        etHomeSsid = Ui.edit(this, "SSID de tu WiFi de casa (sin espacios recomendado)", Engine.homeSsid)
        Ui.fieldRow(this, card, "WiFi DE CASA (SSID)", etHomeSsid)
        etHomePass = Ui.edit(this, "Contraseña de tu WiFi de casa", Engine.homePassword)
        Ui.fieldRow(this, card, "CONTRASEÑA DEL WiFi DE CASA", etHomePass)
        etBindKey = Ui.edit(this, "Bind key (opcional; se intenta leer por FTP)", Engine.bindKey)
        Ui.fieldRow(this, card, "BIND KEY (OPCIONAL, PARA TCP 6000)", etBindKey)
        cbReturnHome = CheckBox(this)
        cbReturnHome.text = "Tras vincular, volver al WiFi de casa y buscar la cámara"
        cbReturnHome.textSize = 12f
        cbReturnHome.setTextColor(Palette.INK)
        cbReturnHome.isChecked = Engine.returnHomeAfterProvision
        card.addView(cbReturnHome)

        val row = Ui.row(this)
        btnBridge = Ui.rowButton(this, "Vincular esta cámara a mi WiFi", primary = true, weight = 2f)
        btnScanCams = Ui.rowButton(this, "Buscar cámaras en mi WiFi", weight = 1.2f)
        row.addView(btnBridge)
        row.addView(btnScanCams)
        card.addView(row)

        tvBridgeStatus = Ui.label(this, "Sin cámaras vinculadas todavía.", 12f, Palette.MUTED)
        tvBridgeStatus.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 4))
        card.addView(tvBridgeStatus)

        val listTitle = Ui.label(this, "CÁMARAS VINCULADAS", 11f, Palette.MUTED)
        listTitle.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 2))
        card.addView(listTitle)
        bridgeList = LinearLayout(this)
        bridgeList.orientation = LinearLayout.VERTICAL
        card.addView(bridgeList)

        btnBridge.setOnClickListener {
            saveFields()
            hideKeyboard()
            val homeSsidText = etHomeSsid.text.toString()
            val homePassText = etHomePass.text.toString()
            val bindKeyText = etBindKey.text.toString()
            val returnHome = cbReturnHome.isChecked
            tvBridgeStatus.text = "Vinculando cámara: conectando al AP y enviando WiFi…"
            runAsync {
                val result = Engine.provisionCurrentCamera(homeSsidText, homePassText, bindKeyText, returnHome)
                runOnUiThread {
                    tvBridgeStatus.text = result.message
                    refreshBridgeList(force = true)
                    toast(if (result.ok) "Cámara vinculada" else "No se pudo vincular")
                }
            }
        }
        btnScanCams.setOnClickListener {
            saveFields()
            hideKeyboard()
            tvBridgeStatus.text = "Buscando cámaras en la WiFi actual…"
            runAsync {
                val result = Engine.scanLinkedCameras()
                runOnUiThread {
                    tvBridgeStatus.text = result.note
                    refreshBridgeList(force = true)
                    toast(result.note)
                }
            }
        }
    }

    private fun buildApiCard(content: LinearLayout) {
        val card = Ui.card(this)
        content.addView(card)
        card.addView(Ui.title(this, "API local para tu app en la nube"))
        card.addView(Ui.label(this, "URL base (desde el móvil o cualquier equipo en la misma red):"))
        tvApiUrl = TextView(this)
        tvApiUrl.text = "API detenida"
        tvApiUrl.textSize = 14f
        tvApiUrl.setTextColor(Palette.ACCENT_DARK)
        tvApiUrl.setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
        tvApiUrl.setTextIsSelectable(true)
        tvApiUrl.setPadding(0, Ui.dp(this, 3), 0, Ui.dp(this, 8))
        card.addView(tvApiUrl)

        card.addView(Ui.label(this, "API KEY  ·  cabecera X-API-Key o Authorization: Bearer <clave>"))
        tvApiKey = TextView(this)
        tvApiKey.textSize = 12f
        tvApiKey.setTextColor(Palette.INK)
        tvApiKey.setTypeface(Typeface.MONOSPACE)
        tvApiKey.setTextIsSelectable(true)
        tvApiKey.setPadding(0, Ui.dp(this, 3), 0, Ui.dp(this, 6))
        card.addView(tvApiKey)

        val row = Ui.row(this)
        btnShowKey = Ui.rowButton(this, "Mostrar", weight = 0.8f)
        btnCopyUrl = Ui.rowButton(this, "Copiar URL", weight = 1f)
        btnCopyKey = Ui.rowButton(this, "Copiar key", weight = 1f)
        btnRegen = Ui.rowButton(this, "Regenerar", weight = 1f)
        row.addView(btnShowKey)
        row.addView(btnCopyUrl)
        row.addView(btnCopyKey)
        row.addView(btnRegen)
        card.addView(row)

        val endpoints = TextView(this)
        endpoints.text = "GET  /api/v1/health           estado público\n" +
            "GET  /api/v1/status           estado + vídeo\n" +
            "GET  /api/v1/camera           datos de la cámara\n" +
            "GET  /api/v1/snapshot.jpg     foto JPEG\n" +
            "GET  /api/v1/stream.mjpg      vídeo MJPEG (fps=1..4)\n" +
            "POST /api/v1/ptz              {\"direction\":\"up|down|left|right|stop\",\"duration_ms\":250}\n" +
            "POST /api/v1/light            {\"mode\":\"ir|color|auto\"}\n" +
            "POST /api/v1/led              {\"on\":true}\n" +
            "POST /api/v1/rotation         {\"enabled\":true}\n" +
            "POST /api/v1/tracking         {\"enabled\":true}\n" +
            "POST /api/v1/resolution       {\"mode\":\"hd|sd|auto\"}\n" +
            "POST /api/v1/reboot\n" +
            "POST /api/v1/reconnect"
        endpoints.textSize = 10.5f
        endpoints.setTextColor(Palette.MUTED)
        endpoints.setTypeface(Typeface.MONOSPACE)
        endpoints.setLineSpacing(0f, 1.15f)
        endpoints.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 2))
        card.addView(endpoints)

        btnShowKey.setOnClickListener {
            showKey = !showKey
            btnShowKey.text = if (showKey) "Ocultar" else "Mostrar"
            refreshApiKeyText()
        }
        btnCopyUrl.setOnClickListener {
            val url = currentApiUrl()
            copyToClipboard("URL API", url)
            toast("URL copiada")
        }
        btnCopyKey.setOnClickListener {
            copyToClipboard("API key", Engine.apiKey)
            toast("API key copiada")
        }
        btnRegen.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Regenerar API key")
                .setMessage("La app en la nube tendrá que usar la nueva clave. ¿Continuar?")
                .setPositiveButton("Regenerar") { _, _ ->
                    Engine.regenerateApiKey()
                    refreshApiKeyText()
                    toast("Nueva API key generada")
                }
                .setNegativeButton("Cancelar", null)
                .show()
        }
    }

    private fun buildDiagnosticsCard(content: LinearLayout) {
        val card = Ui.card(this)
        content.addView(card)
        card.addView(Ui.title(this, "Diagnóstico"))
        tvDiag = Ui.value(this, "—", 12f)
        tvDiag.setLineSpacing(0f, 1.2f)
        tvDiag.setTextIsSelectable(true)
        card.addView(tvDiag)

        val diagRow = Ui.row(this)
        btnDiag = Ui.rowButton(this, "Probar diagnóstico de red (TCP/UDP/FTP/TCP6000)", weight = 1f)
        diagRow.addView(btnDiag)
        card.addView(diagRow)
        tvSteps = Ui.label(this, "Pasos de la última conexión: —", 11f, Palette.INK)
        tvSteps.setLineSpacing(0f, 1.15f)
        tvSteps.setTypeface(Typeface.MONOSPACE)
        tvSteps.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6))
        card.addView(tvSteps)
        btnDiag.setOnClickListener {
            saveFields()
            tvSteps.text = "Ejecutando diagnóstico de red…"
            runAsync {
                val text = Engine.runNetworkDiagnostics()
                runOnUiThread { toast("Diagnóstico terminado (ver registro)") }
            }
        }
        card.addView(Ui.divider(this))

        val head = LinearLayout(this)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        val l = Ui.label(this, "REGISTRO LOCAL", 11f, Palette.MUTED)
        head.addView(l, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val clear = Ui.button(this, "Limpiar", small = true)
        head.addView(clear)
        card.addView(head)

        logsScroll = ScrollView(this)
        val lslp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 170))
        lslp.topMargin = Ui.dp(this, 6)
        logsScroll.layoutParams = lslp
        logsScroll.background = Ui.rounded(Color.parseColor("#0B1F2A"), 10, this)
        logsScroll.setPadding(Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 8))
        tvLogs = TextView(this)
        tvLogs.textSize = 10f
        tvLogs.setTextColor(Color.parseColor("#C9F1EA"))
        tvLogs.setTypeface(Typeface.MONOSPACE)
        tvLogs.setLineSpacing(0f, 1.12f)
        tvLogs.setTextIsSelectable(true)
        logsScroll.addView(tvLogs)
        card.addView(logsScroll)
        clear.setOnClickListener {
            Engine.clearLogs()
            lastLogsHash = 0
            tvLogs.text = ""
        }
    }

    // ------------------------------------------------------------------ actions

    private fun startWifiScan() {
        toast("Escaneando redes WiFi…")
        WifiAssistant.scan(this, 9000) { list ->
            if (list.isEmpty()) {
                toast("No se encontraron redes. Activa Ubicación y el WiFi, o escribe el SSID a mano.")
                Engine.log("Escaneo WiFi sin resultados (Android 7 exige permiso y Ubicación activados).")
                return@scan
            }
            val labels = list.map { "${it.ssid}   (${it.rssi} dBm${if (it.secured) ", protegida" else ""})" }
            AlertDialog.Builder(this)
                .setTitle("Elegir WiFi de la cámara")
                .setItems(labels.toTypedArray()) { _, which ->
                    val chosen = list[which]
                    etSsid.setText(chosen.ssid)
                    Engine.log("SSID elegido: ${chosen.ssid}")
                }
                .setNegativeButton("Cancelar", null)
                .show()
        }
    }

    private fun startBleScan() {
        toast("Escaneando Bluetooth LE…")
        BleScanner.scan(this, 8000, { Engine.log(it) }) { list ->
            if (list.isNotEmpty()) {
                AlertDialog.Builder(this)
                    .setTitle("Anuncios BLE YI")
                    .setMessage(list.joinToString("\n"))
                    .setPositiveButton("OK", null)
                    .show()
            } else {
                toast("No se encontró el anuncio BLE CAM_. Enciende la cámara y acerca el móvil.")
            }
        }
    }

    private fun takeSnapshot() {
        runAsync {
            val jpeg = Engine.snapshotJpeg()
            if (jpeg == null) {
                toast("Sin vídeo: espera a que aparezca la imagen o pulsa Conectar.")
                return@runAsync
            }
            try {
                val dir = getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: filesDir
                dir.mkdirs()
                val name = "yi_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".jpg"
                val file = File(dir, name)
                FileOutputStream(file).use { it.write(jpeg) }
                runOnUiThread { toast("Instantánea guardada: ${file.absolutePath}") }
                Engine.log("Instantánea guardada (${jpeg.size} bytes): ${file.absolutePath}")
            } catch (e: Throwable) {
                runOnUiThread { toast("No se pudo guardar: ${e.message}") }
            }
        }
    }

    private fun refreshUi() {
        val st = Engine.state
        val (pillText, fg, bg) = when (st) {
            ConnState.STREAMING -> Triple("EN DIRECTO", Palette.OK, Palette.OK_BG)
            ConnState.CONNECTED -> Triple("CONECTADO", Palette.OK, Palette.OK_BG)
            ConnState.PREPARING, ConnState.CONNECTING, ConnState.AUTHENTICATING -> Triple("CONECTANDO…", Palette.WARN, Palette.WARN_BG)
            ConnState.ERROR -> Triple("ERROR", Palette.BAD, Palette.BAD_BG)
            ConnState.IDLE -> Triple("DESCONECTADO", Palette.NEUTRAL, Palette.NEUTRAL_BG)
        }
        headerPill.text = pillText
        headerPill.setTextColor(fg)
        headerPill.background = Ui.rounded(bg, 999, this)
        headerState.text = Engine.stateMessage
        headerDevice.text = "ID ${Engine.camDeviceId}"

        val connecting = st == ConnState.PREPARING || st == ConnState.CONNECTING || st == ConnState.AUTHENTICATING
        btnConnect.isEnabled = !connecting
        btnConnect.alpha = if (connecting) 0.55f else 1f
        btnDisconnect.isEnabled = st != ConnState.IDLE
        btnDisconnect.alpha = if (btnDisconnect.isEnabled) 1f else 0.5f

        val connected = Engine.isConnected()
        val controls = listOf(btnUp, btnDown, btnLeft, btnRight, btnStop, btnNight, btnLed, btnFlip, btnTrack, btnReboot, btnSnapshot, btnHd, btnSd, btnAuto)
        for (b in controls) {
            b.isEnabled = connected
            b.alpha = if (connected) 1f else 0.45f
        }

        if (st == ConnState.STREAMING && Engine.videoWidth > 0) {
            tvVideoOverlay.visibility = View.GONE
            tvStats.text = "${Engine.videoWidth}×${Engine.videoHeight} · ${Engine.videoCodec} · ${Engine.fps} fps · ${Engine.kbps} kbps"
        } else {
            tvVideoOverlay.visibility = View.VISIBLE
            tvVideoOverlay.text = when (st) {
                ConnState.PREPARING, ConnState.CONNECTING -> "Buscando y conectando con la cámara…"
                ConnState.AUTHENTICATING -> "Autenticando con la cámara…"
                ConnState.CONNECTED -> "Conectado. Esperando el primer fotograma…"
                ConnState.ERROR -> "Sin conexión\n\n${Engine.lastError}"
                else -> "Sin vídeo\nPulsa «Conectar automáticamente»"
            }
            tvStats.text = if (st == ConnState.ERROR) "Error de conexión" else "Esperando vídeo…"
        }

        tvApiUrl.text = currentApiUrl()
        refreshApiKeyText()

        val now = System.currentTimeMillis()
        if (now - lastDiagAt > 1000) {
            lastDiagAt = now
            refreshDiagnostics()
            refreshBridgeList(false)
        }
        refreshLogs()
    }

    private fun refreshBridgeList(force: Boolean) {
        val list = CameraStore.load(this)
        val sig = list.joinToString("|") { "${it.id}:${it.name}:${it.status}:${it.ip}:${it.active}:${it.homeSsid}" }
        if (!force && sig == bridgeListSignature) return
        bridgeListSignature = sig
        bridgeList.removeAllViews()
        if (list.isEmpty()) {
            tvBridgeStatus.text = Engine.provisionStatus.ifBlank { "Sin cámaras vinculadas todavía. Conecta el AP de una cámara y pulsa «Vincular esta cámara a mi WiFi»." }
            return
        }
        tvBridgeStatus.text = Engine.provisionStatus.ifBlank { "${list.size} cámara(s) enlazada(s). Pulsa «Usar» para conectar una." }
        for (cam in list) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6))
            val tv = TextView(this)
            tv.textSize = 12f
            tv.setTextColor(Palette.INK)
            tv.text = (if (cam.active) "● " else "○ ") + cam.name + "\n" +
                (cam.uidText.ifBlank { cam.uidHex.take(16) }) + " · " + cam.ip.ifBlank { "?" } + ":" + cam.port +
                "\n" + cam.status + (if (cam.homeSsid.isNotBlank()) " · WiFi casa: ${cam.homeSsid}" else "")
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            lp.rightMargin = Ui.dp(this, 6)
            row.addView(tv, lp)
            val btnUse = Ui.button(this, "Usar", primary = true, small = true)
            btnUse.setOnClickListener {
                etIp.setText(cam.ip.ifBlank { "192.168.10.1" })
                val home = cam.homeSsid.ifBlank { etHomeSsid.text.toString() }
                etSsid.setText(home)
                etApPass.setText(etHomePass.text.toString())
                etManualKey.setText(cam.p2pKey)
                etKey.setText(cam.p2pKey)
                cbConnectAp.isChecked = home.isNotBlank()
                saveFields()
                toast("Conectando a ${cam.name}…")
                if (!hasLocationPermission()) requestLocationPermission(false) else continueConnectAfterPermission()
            }
            row.addView(btnUse)
            val btnDel = Ui.button(this, "Quitar", small = true)
            btnDel.setOnClickListener {
                AlertDialog.Builder(this)
                    .setTitle("Quitar cámara")
                    .setMessage("¿Quitar «${cam.name}» de la lista de cámaras vinculadas? No cambia nada en la cámara.")
                    .setPositiveButton("Quitar") { _, _ ->
                        CameraStore.remove(this, cam.id)
                        bridgeListSignature = ""
                        refreshBridgeList(true)
                    }
                    .setNegativeButton("Cancelar", null)
                    .show()
            }
            row.addView(btnDel)
            bridgeList.addView(row)
        }
    }

    private fun refreshApiKeyText() {
        tvApiKey.text = if (showKey) Engine.apiKey else "•".repeat(32)
    }

    private fun currentApiUrl(): String {
        val port = Engine.apiPortActual
        if (port <= 0) return "API detenida"
        val ip = WifiAssistant.currentWifiIp(this) ?: WifiAssistant.localIpv4Addresses().firstOrNull() ?: "<IP-del-móvil>"
        return "http://$ip:$port"
    }

    private fun refreshDiagnostics() {
        val ci = Engine.cameraInfo
        val sb = StringBuilder()
        sb.append("Android API ").append(Build.VERSION.SDK_INT).append(" · ").append(Build.MODEL).append('\n')
        sb.append("Estado: ").append(Engine.state.name).append(" — ").append(Engine.stateMessage).append('\n')
        sb.append("Cámara: ").append(Engine.cameraIpFound.ifEmpty { Engine.cameraIp }).append(':').append(Engine.cameraPortFound).append('\n')
        sb.append("ID ").append(Engine.camDeviceId).append(" · SN ").append(Engine.camSerial).append(" · MAC ").append(Engine.camMac).append('\n')
        sb.append("UID PPPP: ").append(Engine.uidText.ifEmpty { "—" }).append('\n')
        sb.append("UID hex: ").append(Engine.uidHex.ifEmpty { "—" }).append('\n')
        sb.append("Firmware: ").append(Engine.firmware.ifEmpty { "—" }).append('\n')
        if (ci != null) {
            sb.append("HW ").append(ci.hardwareVersion).append(" · IF ").append(ci.interfaceVersion)
                .append(" · SD ").append(ci.sdFreeMb).append('/').append(ci.sdTotalMb).append(" MB\n")
            sb.append("Giro 180°: ").append(if (ci.flipped) "Sí" else "No")
                .append(" · Seguimiento: ").append(if (ci.motionTracking) "Sí" else "No").append('\n')
        }
        sb.append("Clave: ").append(if (Engine.deviceKey.isNotBlank()) "${Engine.deviceKey.length} caracteres (guardada)" else "no obtenida")
            .append(" · FTP: ").append(if (Engine.ftpKeyFound) "clave recuperada" else "sin clave")
            .append(" · TNP v").append(Engine.tnpVersionUsed).append('\n')
        if (Engine.recoveryP2pId.isNotBlank()) sb.append("p2pid: ").append(Engine.recoveryP2pId).append('\n')
        if (Engine.previewDid.isNotBlank() || Engine.previewTnpUid.isNotBlank()) {
            sb.append("TCP6000: did=").append(Engine.previewDid.ifEmpty { "—" })
                .append(" · tnp_uid=").append(Engine.previewTnpUid.ifEmpty { "—" }).append('\n')
        }
        if (Engine.recoveryBindKey.isNotBlank()) sb.append("bind key recuperado por FTP: sí\n")
        sb.append("WiFi teléfono: ").append(WifiAssistant.currentSsid(this) ?: "—")
            .append(" · IP ").append(WifiAssistant.currentWifiIp(this) ?: "—").append('\n')
        sb.append("VPN: ").append(if (Engine.vpnDetected) "sí (socket enlazado a WiFi)" else "no")
            .append(" · AP automático: ").append(if (Engine.autoConnectAp) "sí" else "no").append('\n')
        sb.append("API: ").append(if (Engine.apiPortActual > 0) "0.0.0.0:${Engine.apiPortActual}" else "detenida")
            .append(" · resolución: ").append(Engine.preferredResolution)
        tvDiag.text = sb.toString()

        val stepText = StringBuilder()
        val steps = Engine.diagSteps()
        if (steps.isEmpty()) {
            stepText.append("Pasos de la última conexión: —")
        } else {
            for (st in steps) {
                stepText.append('[').append(st.status.name).append("] ").append(st.label).append(": ").append(st.detail).append('\n')
            }
            val cands = Engine.candidateLines()
            if (cands.isNotEmpty()) {
                stepText.append("Claves: ").append(cands.joinToString(" ; "))
            }
        }
        tvSteps.text = stepText.toString()
    }

    private fun refreshLogs() {
        val lines = Engine.logSnapshot(40)
        val text = lines.joinToString("\n")
        val hash = text.hashCode()
        if (hash != lastLogsHash) {
            lastLogsHash = hash
            tvLogs.text = text
            logsScroll.post {
                logsScroll.fullScroll(View.FOCUS_DOWN)
                // Prefer scrolling to the bottom of the text, not moving focus.
                tvLogs.requestLayout()
            }
        }
    }

    // ------------------------------------------------------------------ helpers

    private fun runAsync(block: () -> Unit) {
        Thread({ try { block() } catch (e: Throwable) { Engine.log("UI acción: ${e.message}") } }, "YiUiAction").start()
    }

    private fun toastResult(json: String) {
        val ok = json.contains("\"ok\":true")
        val msg = if (ok) "Hecho" else (JsonUtil.string(json, "error") ?: "La cámara no respondió")
        runOnUiThread { toast(msg) }
    }

    private fun toast(message: String) {
        runOnUiThread {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun copyToClipboard(label: String, text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    private fun hideKeyboard() {
        try {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(etKey.windowToken, 0)
            etKey.clearFocus()
        } catch (_: Throwable) {
        }
    }
}
