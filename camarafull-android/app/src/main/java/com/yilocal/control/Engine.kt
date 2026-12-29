package com.yilocal.control

import android.content.Context
import android.content.SharedPreferences
import android.net.Network
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

enum class ConnState { IDLE, PREPARING, CONNECTING, AUTHENTICATING, CONNECTED, STREAMING, ERROR }
enum class StepStatus { OK, FAIL, WARN, SKIP, RUNNING }

data class DiagStep(val id: String, val label: String, val status: StepStatus, val detail: String)

data class EngineConfig(
    val ip: String,
    val ssid: String,
    val apPass: String,
    val labelPass: String,
    val manualKey: String,
    val userKey: String,
    val deviceKey: String,
    val ftpEnabled: Boolean,
    val ftpHost: String,
    val ftpPort: Int,
    val ftpUser: String,
    val ftpPass: String,
    val ftpTryCommon: Boolean,
    val ftpExtraPath: String,
    val homeSsid: String,
    val homePass: String,
    val bindKey: String,
    val deviceId: String,
    val serial: String,
    val mac: String,
    val apiPort: Int,
    val newApiKey: String,
    val reconnect: Boolean,
    val connectAp: Boolean,
    val resolution: Int
)

data class ProvisionResult(
    val ok: Boolean,
    val message: String,
    val usedTnp: Boolean = false,
    val usedPort6000: Boolean = false
)

data class ScanResult(
    val cameras: List<DiscoveredCamera>,
    val note: String
)

object Engine : ApiHandler {
    private const val PREFS = "yilocal"
    private const val MAX_LOGS = 500

    lateinit var app: Context
    private lateinit var prefs: SharedPreferences

    // ---- Configuración ----
    @Volatile var cameraIp: String = "192.168.10.1"
    @Volatile var cameraSsid: String = "CAM_4SFH05250526"
    @Volatile var apPassword: String = "12345678"
    @Volatile var labelPassword: String = "12345678"
    @Volatile var manualP2pKey: String = ""
    @Volatile var userKey: String = ""
    @Volatile var deviceKey: String = ""
    @Volatile var ftpEnabled: Boolean = true
    @Volatile var ftpHost: String = ""
    @Volatile var ftpPort: Int = 21
    @Volatile var ftpUser: String = ""
    @Volatile var ftpPass: String = ""
    @Volatile var ftpTryCommon: Boolean = true
    @Volatile var ftpExtraPath: String = ""
    @Volatile var homeSsid: String = ""
    @Volatile var homePassword: String = ""
    @Volatile var bindKey: String = ""
    @Volatile var returnHomeAfterProvision: Boolean = true
    @Volatile var camDeviceId: String = "A007N904DLWCTC250526"
    @Volatile var camSerial: String = "202506B"
    @Volatile var camMac: String = "38:77:07:89:12:4D"
    @Volatile var apiPortPref: Int = 8080
    @Volatile var apiKey: String = ""
    @Volatile var autoReconnect: Boolean = true
    @Volatile var autoConnectAp: Boolean = true
    @Volatile var preferredResolution: Int = 1

    // ---- Estado en vivo ----
    @Volatile var state: ConnState = ConnState.IDLE
    @Volatile var stateMessage: String = "Desconectado"
    @Volatile var uidHex: String = ""
    @Volatile var uidText: String = ""
    @Volatile var cameraIpFound: String = ""
    @Volatile var cameraPortFound: Int = 0
    @Volatile var firmware: String = ""
    @Volatile var cameraInfo: CameraInfo? = null
    @Volatile var videoWidth: Int = 0
    @Volatile var videoHeight: Int = 0
    @Volatile var videoCodec: String = ""
    @Volatile var fps: Int = 0
    @Volatile var kbps: Int = 0
    @Volatile var lastVideoAt: Long = 0
    @Volatile var lastError: String = ""
    @Volatile var apiPortActual: Int = 0
    @Volatile var vpnDetected: Boolean = false
    @Volatile var ftpKeyFound: Boolean = false
    @Volatile var recoveryP2pId: String = ""
    @Volatile var recoverySsid: String = ""
    @Volatile var recoveryWifiPassword: String = ""
    @Volatile var recoveryBindKey: String = ""
    @Volatile var recoveryDid: String = ""
    @Volatile var previewDid: String = ""
    @Volatile var previewTnpUid: String = ""
    @Volatile var tnpVersionUsed: Int = 0
    @Volatile var activeCameraId: String = ""
    @Volatile var provisionStatus: String = ""
    @Volatile var lastScanSummary: String = ""
    @Volatile var connectedAt: Long = 0
    @Volatile var wantConnected: Boolean = false

    private val logs = ArrayDeque<String>()
    private val logLock = Any()
    private val stepsLock = Any()
    private val steps = ArrayList<DiagStep>()
    private val candidatesLock = Any()
    private val candidateLog = ArrayList<String>()
    private val generation = AtomicInteger(0)
    private val connecting = AtomicBoolean(false)
    private val provisioning = AtomicBoolean(false)
    private val schedulerStarted = AtomicBoolean(false)
    private val transportRef = AtomicReference<PpppTransport?>(null)
    private var activeNetwork: Network? = null
    private var apiServer: LocalApiServer? = null
    @Volatile private var decoder: VideoDecoder? = null
    private val frameOrder = FrameOrder()
    private val ringLock = Any()
    private val ring = ArrayDeque<VideoFrame>()
    private val cmdLock = Any()
    @Volatile private var useCount: Int = 1
    @Volatile private var currentResolution: Int = 1
    @Volatile private var lastRetryVideoAt: Long = 0
    private var windowStart = 0L
    private var framesWindow = 0
    private var bytesWindow = 0L
    private val connectLock = Any()
    @Volatile private var firstFrameAnnounced = false
    @Volatile private var lastErrorAt: Long = 0

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        cameraIp = prefs.getString("camera_ip", cameraIp) ?: cameraIp
        cameraSsid = prefs.getString("camera_ssid", cameraSsid) ?: cameraSsid
        apPassword = prefs.getString("ap_password", apPassword) ?: apPassword
        labelPassword = prefs.getString("label_password", labelPassword) ?: labelPassword
        manualP2pKey = prefs.getString("manual_p2p_key", manualP2pKey) ?: manualP2pKey
        userKey = prefs.getString("user_key", userKey) ?: userKey
        deviceKey = prefs.getString("device_key", deviceKey) ?: deviceKey
        ftpEnabled = prefs.getBoolean("ftp_enabled", ftpEnabled)
        ftpHost = prefs.getString("ftp_host", ftpHost) ?: ftpHost
        ftpPort = prefs.getInt("ftp_port", ftpPort)
        ftpUser = prefs.getString("ftp_user", ftpUser) ?: ftpUser
        ftpPass = prefs.getString("ftp_pass", ftpPass) ?: ftpPass
        ftpTryCommon = prefs.getBoolean("ftp_try_common", ftpTryCommon)
        ftpExtraPath = prefs.getString("ftp_extra_path", ftpExtraPath) ?: ftpExtraPath
        homeSsid = prefs.getString("home_ssid", homeSsid) ?: homeSsid
        homePassword = prefs.getString("home_password", homePassword) ?: homePassword
        bindKey = prefs.getString("bind_key", bindKey) ?: bindKey
        returnHomeAfterProvision = prefs.getBoolean("return_home", returnHomeAfterProvision)
        camDeviceId = prefs.getString("cam_device_id", camDeviceId) ?: camDeviceId
        camSerial = prefs.getString("cam_serial", camSerial) ?: camSerial
        camMac = prefs.getString("cam_mac", camMac) ?: camMac
        apiPortPref = prefs.getInt("api_port", apiPortPref)
        apiKey = prefs.getString("api_key", "") ?: ""
        if (apiKey.length < 16) {
            apiKey = Tnp.hex(ByteArray(16).also { java.security.SecureRandom().nextBytes(it) })
            prefs.edit().putString("api_key", apiKey).apply()
        }
        autoReconnect = prefs.getBoolean("auto_reconnect", autoReconnect)
        autoConnectAp = prefs.getBoolean("auto_connect_ap", autoConnectAp)
        preferredResolution = prefs.getInt("resolution", preferredResolution).coerceIn(0, 2)
        currentResolution = preferredResolution
        startScheduler()
    }

    fun saveConfig(c: EngineConfig) {
        cameraIp = c.ip.trim().ifEmpty { "192.168.10.1" }
        cameraSsid = c.ssid.trim()
        apPassword = c.apPass
        labelPassword = c.labelPass.ifEmpty { "12345678" }
        manualP2pKey = c.manualKey.trim()
        userKey = c.userKey.trim()
        deviceKey = c.deviceKey.trim()
        ftpEnabled = c.ftpEnabled
        ftpHost = c.ftpHost.trim()
        ftpPort = c.ftpPort.coerceIn(1, 65535)
        ftpUser = c.ftpUser.trim()
        ftpPass = c.ftpPass
        ftpTryCommon = c.ftpTryCommon
        ftpExtraPath = c.ftpExtraPath.trim()
        homeSsid = c.homeSsid.trim()
        homePassword = c.homePass
        bindKey = c.bindKey.trim()
        camDeviceId = c.deviceId.trim()
        camSerial = c.serial.trim()
        camMac = c.mac.trim()
        apiPortPref = c.apiPort.coerceIn(1024, 65535)
        if (c.newApiKey.isNotBlank() && c.newApiKey != apiKey) apiKey = c.newApiKey.trim()
        autoReconnect = c.reconnect
        autoConnectAp = c.connectAp
        preferredResolution = c.resolution.coerceIn(0, 2)
        if (homeSsid.isNotBlank()) returnHomeAfterProvision = true
        prefs.edit()
            .putString("camera_ip", cameraIp)
            .putString("camera_ssid", cameraSsid)
            .putString("ap_password", apPassword)
            .putString("label_password", labelPassword)
            .putString("manual_p2p_key", manualP2pKey)
            .putString("user_key", userKey)
            .putString("device_key", deviceKey)
            .putBoolean("ftp_enabled", ftpEnabled)
            .putString("ftp_host", ftpHost)
            .putInt("ftp_port", ftpPort)
            .putString("ftp_user", ftpUser)
            .putString("ftp_pass", ftpPass)
            .putBoolean("ftp_try_common", ftpTryCommon)
            .putString("ftp_extra_path", ftpExtraPath)
            .putString("home_ssid", homeSsid)
            .putString("home_password", homePassword)
            .putString("bind_key", bindKey)
            .putBoolean("return_home", returnHomeAfterProvision)
            .putString("cam_device_id", camDeviceId)
            .putString("cam_serial", camSerial)
            .putString("cam_mac", camMac)
            .putInt("api_port", apiPortPref)
            .putString("api_key", apiKey)
            .putBoolean("auto_reconnect", autoReconnect)
            .putBoolean("auto_connect_ap", autoConnectAp)
            .putInt("resolution", preferredResolution)
            .apply()
    }

    fun regenerateApiKey(): String {
        apiKey = Tnp.hex(ByteArray(16).also { java.security.SecureRandom().nextBytes(it) })
        prefs.edit().putString("api_key", apiKey).apply()
        log("Nueva API key generada (32 caracteres hex).")
        return apiKey
    }

    fun attachDecoder(decoder: VideoDecoder?) {
        this.decoder = decoder
    }

    fun log(message: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        val line = "$time  $message"
        synchronized(logLock) {
            logs.addLast(line)
            while (logs.size > MAX_LOGS) logs.removeFirst()
        }
        try {
            android.util.Log.i("CamaraFull", message)
        } catch (_: Throwable) {
        }
    }

    fun logSnapshot(limit: Int = 200): List<String> = synchronized(logLock) { logs.toList().takeLast(limit) }

    override fun logLines(limit: Int): List<String> = logSnapshot(limit)

    fun clearLogs() {
        synchronized(logLock) { logs.clear() }
    }

    // ------------------------- Diagnóstico por pasos -------------------------

    private fun resetSteps() {
        synchronized(stepsLock) { steps.clear() }
        synchronized(candidatesLock) { candidateLog.clear() }
    }

    private fun setStep(id: String, label: String, status: StepStatus, detail: String) {
        synchronized(stepsLock) {
            val idx = steps.indexOfFirst { it.id == id }
            val step = DiagStep(id, label, status, detail)
            if (idx >= 0) steps[idx] = step else steps.add(step)
        }
        val prefix = when (status) {
            StepStatus.OK -> "OK"
            StepStatus.FAIL -> "FALLO"
            StepStatus.WARN -> "AVISO"
            StepStatus.SKIP -> "OMITIDO"
            StepStatus.RUNNING -> "…"
        }
        log("[$prefix] $label: $detail")
    }

    fun diagSteps(): List<DiagStep> = synchronized(stepsLock) { steps.toList() }

    private fun addCandidateResult(source: String, result: String) {
        synchronized(candidatesLock) { candidateLog.add("$source → $result") }
    }

    private fun setState(newState: ConnState, message: String) {
        state = newState
        stateMessage = message
        if (newState == ConnState.STREAMING && connectedAt == 0L) connectedAt = System.currentTimeMillis()
        log("[$newState] $message")
    }

    private fun startScheduler() {
        if (!schedulerStarted.compareAndSet(false, true)) return
        Thread({
            while (true) {
                try {
                    Thread.sleep(1000)
                    schedulerTick()
                } catch (_: InterruptedException) {
                } catch (e: Throwable) {
                    log("Scheduler: ${e.message}")
                }
            }
        }, "YiScheduler").apply { isDaemon = true; start() }
    }

    private fun schedulerTick() {
        val now = System.currentTimeMillis()
        if (windowStart == 0L) windowStart = now
        val dt = now - windowStart
        if (dt >= 1000) {
            fps = ((framesWindow * 1000L) / dt).toInt()
            kbps = ((bytesWindow * 8L) / dt).toInt()
            framesWindow = 0
            bytesWindow = 0
            windowStart = now
        }
        val tr = transportRef.get()
        if (state == ConnState.STREAMING && tr != null && tr.isRunning()) {
            if (lastVideoAt > 0 && now - lastVideoAt > 7000 && now - lastRetryVideoAt > 6000) {
                lastRetryVideoAt = now
                log("Sin vídeo durante 7 s; solicitando de nuevo el stream…")
                setStep("video", "Vídeo en directo", StepStatus.WARN, "Sin fotogramas 7 s; reintentando 0x2345")
                Thread({
                    try {
                        useCount = (useCount % 127) + 1
                        currentResolution = preferredResolution
                        frameOrder.reset()
                        decoder?.resetStream()
                        tr.execute(Tnp.CMD_START_VIDEO, Tnp.startVideoPayload(useCount, currentResolution), null, 1500)
                    } catch (e: Throwable) {
                        log("No se pudo reintentar el vídeo: ${e.message}")
                    }
                }, "YiVideoRetry").apply { isDaemon = true; start() }
            }
        }
        if (wantConnected && state == ConnState.ERROR && autoReconnect && !connecting.get()) {
            if (now - lastErrorAt > 6000) startConnect()
        }
    }

    // ------------------------- Conectar -------------------------

    fun startConnect() {
        synchronized(connectLock) {
            if (connecting.get()) return
            connecting.set(true)
        }
        wantConnected = true
        val gen = generation.incrementAndGet()
        Thread({ connectFlow(gen) }, "YiConnect").apply { isDaemon = true; start() }
    }

    fun disconnect() {
        wantConnected = false
        generation.incrementAndGet()
        closeTransport("Desconectado por el usuario")
        WifiAssistant.bindProcessToNetwork(app, null)
        WifiAssistant.releaseNetwork(app)
        activeNetwork = null
        setState(ConnState.IDLE, "Desconectado")
        connectedAt = 0
        CameraStore.markActive(app, activeCameraId, false)
    }

    fun shutdown() {
        wantConnected = false
        generation.incrementAndGet()
        closeTransport("Apagando")
        WifiAssistant.bindProcessToNetwork(app, null)
        WifiAssistant.releaseNetwork(app)
        stopApi()
    }

    private fun closeTransport(reason: String) {
        val tr = transportRef.getAndSet(null)
        if (tr != null) {
            try {
                tr.close(reason, notify = false)
            } catch (_: Throwable) {
            }
        }
    }

    private fun ftpConfig(): FtpConfig = FtpConfig(
        enabled = ftpEnabled,
        host = ftpHost,
        port = ftpPort,
        user = ftpUser,
        pass = ftpPass,
        tryCommon = ftpTryCommon,
        extraPath = ftpExtraPath
    )

    private fun ensureNetwork(gen: Int, forProvision: Boolean): Network? {
        vpnDetected = WifiAssistant.hasVpn(app)
        if (vpnDetected) {
            log("VPN activa detectada. Se enlaza el proceso y los sockets a la WiFi de la cámara para esquivarla.")
        }
        setStep("vpn", "VPN / ruta de red", if (vpnDetected) StepStatus.WARN else StepStatus.OK,
            if (vpnDetected) "VPN activa; usando enlace directo a WiFi" else "Sin VPN")
        val locOn = WifiAssistant.isLocationEnabled(app)
        val perm = try {
            app.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }
        setStep("location", "Permiso / Ubicación Android", if (perm) StepStatus.OK else StepStatus.WARN,
            if (locOn) "Permiso=${if (perm) "sí" else "no"}; Ubicación del sistema activa"
            else "Permiso=${if (perm) "sí" else "no"}; Ubicación del sistema DESACTIVADA (Android 7 puede ocultar WiFi)")

        var network: Network? = null
        if (autoConnectAp && cameraSsid.isNotBlank()) {
            setState(if (forProvision) ConnState.PREPARING else ConnState.PREPARING, "Conectando a la WiFi de la cámara ($cameraSsid)…")
            setStep("wifi", "WiFi de la cámara", StepStatus.RUNNING, "Conectando a $cameraSsid…")
            network = WifiAssistant.connectToCameraAp(app, cameraSsid, apPassword, 30000, ::log)
            if (network == null) {
                setStep("wifi", "WiFi de la cámara", StepStatus.WARN, "No se obtuvo el AP $cameraSsid; se probará con la WiFi actual")
            } else {
                setStep("wifi", "WiFi de la cámara", StepStatus.OK, "Conectado a $cameraSsid · IP ${WifiAssistant.currentWifiIp(app) ?: "?"}")
            }
        }
        if (network == null) network = WifiAssistant.findWifiNetwork(app)
        if (network != null) {
            activeNetwork = network
            WifiAssistant.bindProcessToNetwork(app, network)
            if (autoConnectAp && cameraSsid.isNotBlank() && WifiAssistant.currentSsid(app) != cameraSsid) {
                setStep("wifi", "WiFi de la cámara", StepStatus.OK,
                    "Usando WiFi actual ${WifiAssistant.currentSsid(app) ?: "?"} · IP ${WifiAssistant.currentWifiIp(app) ?: "?"}")
            }
        } else {
            setStep("wifi", "WiFi de la cámara", StepStatus.WARN, "Sin red WiFi activa; se intentará por la interfaz local")
        }
        return network
    }

    private fun connectFlow(gen: Int) {
        try {
            lastError = ""
            resetSteps()
            setState(ConnState.PREPARING, "Preparando red local…")
            closeTransport("Reconectando")
            val network = ensureNetwork(gen, forProvision = false)
            if (gen != generation.get()) return@connectFlow
            val session = openSession(gen, network, updateState = true) ?: run {
                failConnect(lastError.ifBlank { "No se pudo abrir la sesión con la cámara." })
                return@connectFlow
            }
            if (gen != generation.get()) {
                session.transport.close("Cancelado", notify = false)
                return@connectFlow
            }
            val transport = session.transport

            // Device info
            try {
                val infoReply = transport.execute(Tnp.CMD_DEVICE_INFO_REQ, ByteArray(4), Tnp.CMD_DEVICE_INFO_RESP, 4000)
                if (infoReply != null) {
                    cameraInfo = Tnp.parseDeviceInfo(infoReply.data, firmware)
                    val ci = cameraInfo
                    setStep("devinfo", "Información del dispositivo", StepStatus.OK,
                        "HW=${ci?.hardwareVersion ?: "?"} IF=${ci?.interfaceVersion ?: "?"} SD=${ci?.sdFreeMb ?: 0}/${ci?.sdTotalMb ?: 0} MB")
                } else {
                    setStep("devinfo", "Información del dispositivo", StepStatus.WARN, "Respuesta vacía")
                }
            } catch (e: Throwable) {
                setStep("devinfo", "Información del dispositivo", StepStatus.WARN, e.message ?: "Error")
            }

            setState(ConnState.CONNECTED, "Conectado. Solicitando vídeo…")
            currentResolution = preferredResolution
            useCount = 1
            firstFrameAnnounced = false
            frameOrder.reset()
            decoder?.resetStream()
            synchronized(ringLock) { ring.clear() }
            lastVideoAt = 0
            setStep("video", "Vídeo en directo", StepStatus.RUNNING, "Solicitando stream 0x2345 (${resolutionName(currentResolution)})…")
            try {
                transport.execute(Tnp.CMD_START_VIDEO, Tnp.startVideoPayload(useCount, currentResolution), null, 1500)
                log("Stream de vídeo solicitado (resolución ${resolutionName(currentResolution)}).")
            } catch (e: Throwable) {
                setStep("video", "Vídeo en directo", StepStatus.WARN, "No se pudo solicitar: ${e.message}")
            }
            startApiIfNeeded()
            connectedAt = System.currentTimeMillis()
        } catch (e: Throwable) {
            failConnect("Error inesperado: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            connecting.set(false)
        }
    }

    private data class KeyCandidate(val value: String, val source: String)
    internal data class LocalSession(
        val transport: PpppTransport,
        val discovered: DiscoveredSession,
        val key: String,
        val recovery: RecoveryResult?,
        val preview: ApPreview?,
        val network: Network?
    )

    private fun buildKeyCandidates(uidHex: String, recovery: RecoveryResult?): MutableList<KeyCandidate> {
        val list = ArrayList<KeyCandidate>()
        fun add(value: String?, source: String) {
            val v = value?.trim() ?: return
            if (v.isEmpty()) return
            if (list.any { it.value == v }) return
            list.add(KeyCandidate(v, source))
        }
        add(manualP2pKey, "clave P2P manual")
        recovery?.keys?.forEachIndexed { i, k -> add(k, "FTP $i") }
        CameraStore.load(app).firstOrNull { it.uidHex == uidHex }?.p2pKey?.let { add(it, "guardada por UID") }
        add(deviceKey, "device key guardada")
        add(userKey, "user key")
        add(labelPassword, "contraseña etiqueta")
        add(apPassword, "contraseña AP")
        add("12345678", "12345678")
        recovery?.devKey?.let { add(it, "FTP dev_key") }
        return list
    }

    private fun describeCandidate(c: KeyCandidate): String {
        val masked = if (c.value.length <= 3) "***" else "${c.value.take(2)}…${c.value.takeLast(1)} (${c.value.length})"
        return "${c.source} [$masked]"
    }

    /**
     * Discovers the camera, obtains candidate keys (FTP + manual + stored + label), opens PPPP
     * and authenticates TNP. Reuses one PPPP session across candidates and re-opens a fresh
     * session once if the camera asks for a new session nonce (result 4).
     */
    private fun openSession(gen: Int, network: Network?, updateState: Boolean): LocalSession? {
        var sessionAttempt = 0
        var lastAuthError = "Clave rechazada"
        while (sessionAttempt < 2) {
            sessionAttempt++
            setStep("discover", "Descubrimiento PPPP UDP 32108", StepStatus.RUNNING, "Enviando LanSearch…")
            if (updateState) setState(ConnState.CONNECTING, "Buscando la cámara por PPPP (UDP 32108)…")
            val recoveryRef = AtomicReference<RecoveryResult?>(null)
            val previewRef = AtomicReference<ApPreview?>(null)
            val ftpThread = Thread({
                try {
                    recoveryRef.set(KeyRecovery.recover(cameraIp, network, ftpConfig(), ::log))
                } catch (e: Throwable) {
                    log("Recuperación FTP: ${e.message}")
                }
            }, "YiFtpKey").apply { isDaemon = true; start() }
            val previewThread = Thread({
                try {
                    previewRef.set(Port6000.preview(cameraIp, network))
                } catch (_: Throwable) {
                }
            }, "YiPreview").apply { isDaemon = true; start() }

            var discovered = PpppDiscovery.find(cameraIp, network, 6500, ::log)
            if (discovered == null) {
                log("Reintentando descubrimiento con la ruta por proceso (socket sin enlazar)…")
                discovered = PpppDiscovery.find(cameraIp, null, 6500, ::log)
            }
            try {
                ftpThread.join(5000)
            } catch (_: InterruptedException) {
            }
            try {
                previewThread.join(3000)
            } catch (_: InterruptedException) {
            }
            val recovery = recoveryRef.get()
            val preview = previewRef.get()
            if (recovery != null) {
                ftpKeyFound = recovery.keys.isNotEmpty()
                recoveryP2pId = recovery.p2pid ?: ""
                recoverySsid = recovery.ssid ?: ""
                recoveryWifiPassword = recovery.wifiPassword ?: ""
                recoveryBindKey = recovery.bindKey ?: ""
                recoveryDid = recovery.did ?: ""
                setStep("ftp", "Recuperación de clave por FTP", if (recovery.keys.isNotEmpty()) StepStatus.OK else StepStatus.WARN,
                    recovery.detail + if (recovery.keys.isNotEmpty()) " · ${recovery.keys.size} clave(s)" else " · sin lastP2pPwd")
            } else {
                ftpKeyFound = false
                setStep("ftp", "Recuperación de clave por FTP", StepStatus.WARN,
                    "Puerto ${ftpPort} no accesible o credenciales rechazadas")
            }
            if (preview != null) {
                previewDid = preview.did ?: ""
                previewTnpUid = preview.tnpUid ?: ""
                setStep("preview", "Servicio local TCP 6000", StepStatus.OK,
                    "did=${preview.did ?: "?"} tnp_uid=${preview.tnpUid ?: "?"} state=${preview.state ?: "?"}")
            } else {
                previewDid = ""
                previewTnpUid = ""
                setStep("preview", "Servicio local TCP 6000", StepStatus.SKIP, "No responde ap_preview (normal si no está en modo AP)")
            }
            if (gen != generation.get()) {
                try {
                    discovered?.socket?.close()
                } catch (_: Throwable) {
                }
                return null
            }
            if (discovered == null) {
                lastError = "No se encontró la cámara en la red. Comprueba que el móvil está en la WiFi ${cameraSsid.ifBlank { "de la cámara" }} (o en la misma red) y que la cámara está encendida."
                setStep("discover", "Descubrimiento PPPP UDP 32108", StepStatus.FAIL, "Sin respuesta LanSearch/PunchPkt")
                return null
            }
            uidHex = discovered.uidHex
            uidText = discovered.uidText
            cameraIpFound = discovered.ip
            cameraPortFound = discovered.port
            setStep("discover", "Descubrimiento PPPP UDP 32108", StepStatus.OK,
                "${discovered.ip}:${discovered.port} · UID ${discovered.uidText} · ${discovered.uidHex}")

            val transport = PpppTransport(
                discovered.socket, discovered.uid, discovered.ip, discovered.port, ::log,
                discovered.rawPayload, discovered.rawPacket
            )
            val currentSsid = WifiAssistant.currentSsid(app) ?: ""
            val apMode = currentSsid.equals(cameraSsid, ignoreCase = true) || currentSsid.startsWith("CAM_", ignoreCase = true)
            transport.decryptMedia = !apMode
            log("Modo de red: ${if (apMode) "AP de cámara (vídeo sin cifrar)" else "WiFi normal (vídeo cifrado si clave de 15)"} · SSID=$currentSsid")
            val candidates = buildKeyCandidates(discovered.uidHex, recovery)
            if (candidates.isEmpty()) candidates.add(KeyCandidate("", "sin clave"))
            setStep("p2p", "Sesión PPPP (Punch → P2P_RDY)", StepStatus.RUNNING, "Abriendo sesión con ${discovered.ip}:${discovered.port}…")
            if (!transport.open(candidates[0].value, 6000)) {
                transport.close("Sin P2P_RDY", notify = false)
                lastError = "La cámara no abrió la sesión PPPP (sin P2P_RDY). Reinicia la cámara o cierra la app oficial."
                setStep("p2p", "Sesión PPPP (Punch → P2P_RDY)", StepStatus.FAIL, "Sin respuesta P2P_RDY")
                return null
            }
            setStep("p2p", "Sesión PPPP (Punch → P2P_RDY)", StepStatus.OK,
                "Sesión abierta con ${discovered.ip}:${discovered.port} (${discovered.rawPayload.size} bytes punch)")
            if (updateState) setState(ConnState.AUTHENTICATING, "Autenticando con la cámara…")
            setStep("auth", "Autenticación TNP", StepStatus.RUNNING, "Probando ${candidates.size} clave(s)…")

            var working: KeyCandidate? = null
            var needFreshSession = false
            for (cand in candidates) {
                if (gen != generation.get()) {
                    transport.close("Cancelado", notify = false)
                    return null
                }
                transport.setKey(cand.value)
                try {
                    val reply = transport.execute(Tnp.CMD_FIRMWARE_REQ, ByteArray(0), Tnp.CMD_FIRMWARE_RESP, 4500)
                    val fw = reply?.data?.let { String(it, Charsets.US_ASCII).trim { c -> c == '\u0000' || c.isWhitespace() } } ?: ""
                    working = cand
                    firmware = fw
                    tnpVersionUsed = transport.tnpVersion
                    addCandidateResult(describeCandidate(cand), "OK · firmware $fw · TNP v${transport.tnpVersion}")
                    log("Autenticación correcta con ${describeCandidate(cand)}. Firmware: ${fw.ifEmpty { "(vacío)" }} · TNP v${transport.tnpVersion}")
                    break
                } catch (e: AuthenticationException) {
                    lastAuthError = e.message ?: "Clave rechazada (${e.result})"
                    addCandidateResult(describeCandidate(cand), "rechazada ${e.result}")
                    log("Clave ${describeCandidate(cand)} rechazada: $lastAuthError")
                    if (e.result == 4) {
                        needFreshSession = true
                        break
                    }
                } catch (e: CameraTimeoutException) {
                    lastAuthError = e.message ?: "Tiempo agotado"
                    addCandidateResult(describeCandidate(cand), "timeout")
                    log("Sin respuesta de autenticación con ${describeCandidate(cand)}; siguiente…")
                } catch (e: UnsupportedCommandException) {
                    lastAuthError = "La cámara no soporta el comando de firmware 0x1300"
                    addCandidateResult(describeCandidate(cand), "comando no soportado")
                    log(lastAuthError)
                    break
                } catch (e: Throwable) {
                    lastAuthError = e.message ?: e.javaClass.simpleName
                    addCandidateResult(describeCandidate(cand), "error")
                    log("Error durante autenticación: $lastAuthError")
                }
            }
            if (working == null) {
                transport.close("Autenticación fallida", notify = false)
                if (needFreshSession && sessionAttempt < 2) {
                    log("La cámara pidió una sesión PPPP nueva (nonce); reintentando descubrimiento y autenticación…")
                    continue
                }
                lastError = "No se pudo autenticar: $lastAuthError. Revisa la clave P2P manual, la clave recuperada por FTP o la contraseña de etiqueta."
                setStep("auth", "Autenticación TNP", StepStatus.FAIL,
                    "$lastAuthError · ${candidateLogSnapshot().joinToString("; ")}")
                return null
            }
            deviceKey = working.value
            prefs.edit().putString("device_key", working.value).apply()
            setStep("auth", "Autenticación TNP", StepStatus.OK,
                "Clave ${working.source} aceptada (${working.value.length} caracteres) · firmware ${firmware.ifEmpty { "?" }} · TNP v${transport.tnpVersion}")

            val now = System.currentTimeMillis()
            val existing = CameraStore.load(app).firstOrNull { it.uidHex == discovered.uidHex }
            val previewDidValue = preview?.did?.takeIf { it.isNotBlank() }
            val name = existing?.name?.takeIf { it.isNotBlank() }
                ?: previewDidValue?.takeIf { it.isNotBlank() }
                ?: ("Cámara " + discovered.uidText.trim().takeLast(6).ifBlank { discovered.uidHex.takeLast(6) })
            val cam = LinkedCamera(
                id = existing?.id ?: discovered.uidHex,
                name = name,
                did = previewDidValue ?: recovery?.did ?: existing?.did ?: "",
                uidText = discovered.uidText,
                uidHex = discovered.uidHex,
                cameraSsid = existing?.cameraSsid?.ifBlank { cameraSsid } ?: cameraSsid,
                ip = discovered.ip,
                port = discovered.port,
                p2pKey = working.value,
                homeSsid = existing?.homeSsid ?: "",
                lastSeen = now,
                status = if (updateState) "Conectada" else "Autenticada",
                active = updateState
            )
            CameraStore.upsert(app, cam)
            if (updateState) {
                activeCameraId = cam.id
                CameraStore.markActive(app, cam.id, true)
                transportRef.set(transport)
                transport.onVideo = { frame -> if (transportRef.get() === transport) onVideoFrame(frame) }
                transport.onClosed = { reason ->
                    if (transportRef.get() === transport) {
                        transportRef.set(null)
                        lastError = reason
                        lastErrorAt = System.currentTimeMillis()
                        setStep("p2p", "Sesión PPPP (Punch → P2P_RDY)", StepStatus.FAIL, reason)
                        setState(ConnState.ERROR, reason)
                    }
                }
            }
            return LocalSession(transport, discovered, working.value, recovery, preview, network)
        }
        return null
    }

    private fun candidateLogSnapshot(): List<String> = synchronized(candidatesLock) { candidateLog.toList() }

    fun candidateLines(): List<String> = candidateLogSnapshot()

    private fun failConnect(message: String) {
        lastError = message
        lastErrorAt = System.currentTimeMillis()
        setState(ConnState.ERROR, message)
    }

    private fun onVideoFrame(frame: VideoFrame) {
        val now = System.currentTimeMillis()
        lastVideoAt = now
        if (!firstFrameAnnounced || state != ConnState.STREAMING) {
            firstFrameAnnounced = true
            state = ConnState.STREAMING
            stateMessage = "Vídeo en directo"
            connectedAt = if (connectedAt == 0L) now else connectedAt
            setStep("video", "Vídeo en directo", StepStatus.OK,
                "${frame.width}x${frame.height} ${if (frame.isH265) "H.265" else "H.264"} · canal ${frame.channel} · keyframe=${frame.keyframe}")
            log("[STREAMING] Primer fotograma recibido ${frame.width}x${frame.height} ${if (frame.isH265) "H.265" else "H.264"}")
        }
        videoWidth = frame.width
        videoHeight = frame.height
        videoCodec = if (frame.isH265) "H.265" else "H.264"
        framesWindow++
        bytesWindow += frame.data.size
        val ordered = frameOrder.offer(frame)
        for (f in ordered) {
            synchronized(ringLock) {
                if (f.keyframe) {
                    ring.clear()
                    ring.addLast(f)
                } else {
                    ring.addLast(f)
                    while (ring.size > 80) {
                        if (ring.size > 1) {
                            val it = ring.iterator()
                            it.next()
                            it.next()
                            it.remove()
                        } else {
                            ring.removeFirst()
                        }
                    }
                }
            }
            decoder?.enqueue(f)
        }
    }

    private fun resolutionName(res: Int): String = when (res) {
        0 -> "auto"; 1 -> "HD"; 2 -> "SD"; else -> res.toString()
    }

    // ------------------------- Puente WiFi multi-cámara -------------------------

    fun provisionCurrentCamera(homeSsidIn: String, homePassIn: String, bindKeyIn: String, returnHome: Boolean): ProvisionResult {
        if (!provisioning.compareAndSet(false, true)) {
            return ProvisionResult(false, "Ya hay una vinculación en curso.")
        }
        try {
            homeSsid = homeSsidIn.trim()
            homePassword = homePassIn
            bindKey = bindKeyIn.trim()
            returnHomeAfterProvision = returnHome
            if (homeSsid.isEmpty()) return ProvisionResult(false, "Escribe primero el SSID del WiFi de casa.")
            prefs.edit()
                .putString("home_ssid", homeSsid)
                .putString("home_password", homePassword)
                .putString("bind_key", bindKey)
                .putBoolean("return_home", returnHome)
                .apply()
            wantConnected = false
            closeTransport("Preparando puente WiFi")
            WifiAssistant.bindProcessToNetwork(app, null)
            WifiAssistant.releaseNetwork(app)
            activeNetwork = null
            val gen = generation.incrementAndGet()
            resetSteps()
            setState(ConnState.PREPARING, "Puente WiFi: conectando al AP de la cámara…")
            provisionStatus = "Conectando al AP $cameraSsid…"
            val net = ensureNetwork(gen, forProvision = true)
            if (net == null) {
                provisionStatus = "No se pudo conectar al AP de la cámara"
                return ProvisionResult(false, "No se pudo conectar al AP $cameraSsid. Comprueba la contraseña del AP.")
            }
            WifiAssistant.bindProcessToNetwork(app, net)
            log("=== Puente WiFi: autenticando cámara en su AP ===")
            val session = openSession(gen, net, updateState = false)
            if (session == null) {
                provisionStatus = "No se pudo autenticar la cámara"
                return ProvisionResult(false, "No se pudo autenticar la cámara: ${lastError}")
            }
            val tr = session.transport
            val effectiveBind = bindKey.ifBlank { session.recovery?.bindKey ?: recoveryBindKey }
            var usedTnp = false
            var used6000 = false
            var lastProvisionError = ""

            // 1) Authenticated TNP command 0x1400 (text ssid\npassword\nbindkey; second variant with leading 0x01)
            val textPayload = "$homeSsid\n$homePassword\n$effectiveBind".toByteArray(Charsets.UTF_8)
            val variants = listOf(
                "texto ssid/pass/bind" to textPayload,
                "binario 0x01 + texto" to (byteArrayOf(1) + textPayload)
            )
            for ((name, payload) in variants) {
                try {
                    setStep("bridge", "Enviar WiFi de casa por TNP 0x1400", StepStatus.RUNNING, "Variante $name…")
                    log("Enviando WiFi de casa a la cámara por TNP 0x1400 ($name)…")
                    val reply = tr.execute(Tnp.CMD_SET_WIFI_INFO_REQ, payload, PpppTransport.ANY_RESPONSE, 5000)
                    log("Respuesta TNP WiFi: cmd=${reply?.command?.let { "0x%04x".format(it) } ?: "?"} result=${reply?.result ?: -1}")
                    usedTnp = true
                    setStep("bridge", "Enviar WiFi de casa por TNP 0x1400", StepStatus.OK,
                        "Aceptado por la cámara (respuesta ${reply?.command?.let { "0x%04x".format(it) } ?: "?"})")
                    break
                } catch (e: Throwable) {
                    lastProvisionError = e.message ?: e.javaClass.simpleName
                    log("TNP 0x1400 ($name) no confirmó: $lastProvisionError")
                }
            }

            // 2) Fallback: TCP 6000 ap_bind (used by YI IoT AP mode)
            if (!usedTnp) {
                setStep("bridge", "Enviar WiFi de casa por TCP 6000 (ap_bind)", StepStatus.RUNNING, "Probando servicio AP…")
                val resp = Port6000.bindWifi(cameraIp, homeSsid, homePassword, effectiveBind, net)
                if (resp != null) {
                    log("Respuesta ap_bind TCP 6000: ${resp.take(400)}")
                    used6000 = resp.contains("OK", ignoreCase = true) || resp.contains("success", ignoreCase = true) || resp.contains("\"state\":\"OK\"", ignoreCase = true)
                }
                if (used6000) {
                    setStep("bridge", "Enviar WiFi de casa por TCP 6000 (ap_bind)", StepStatus.OK, "Respuesta OK")
                } else {
                    setStep("bridge", "Enviar WiFi de casa por TCP 6000 (ap_bind)", StepStatus.WARN,
                        if (resp == null) "TCP 6000 no responde" else "Respuesta sin OK: ${resp.take(120)}")
                }
            } else {
                setStep("bridge", "Enviar WiFi de casa por TCP 6000 (ap_bind)", StepStatus.SKIP, "Ya aceptado por TNP 0x1400")
            }

            try {
                tr.close("Puente WiFi", notify = false)
            } catch (_: Throwable) {
            }
            if (!usedTnp && !used6000) {
                provisionStatus = "La cámara no aceptó la configuración WiFi"
                setStep("bridge", "Configuración WiFi de casa", StepStatus.FAIL,
                    lastProvisionError.ifBlank { "Prueba a introducir el bind key de la app oficial o usa el AP de la cámara" })
                setState(ConnState.IDLE, "Puente WiFi falló")
                return ProvisionResult(false, "La cámara no aceptó la configuración WiFi. $lastProvisionError")
            }

            val existing = CameraStore.load(app).firstOrNull { it.uidHex == session.discovered.uidHex }
            val now = System.currentTimeMillis()
            val cam = LinkedCamera(
                id = existing?.id ?: session.discovered.uidHex,
                name = existing?.name?.takeIf { it.isNotBlank() }
                    ?: session.preview?.did?.takeIf { it.isNotBlank() }
                    ?: ("Cámara " + session.discovered.uidText.trim().takeLast(6)),
                did = session.preview?.did ?: session.recovery?.did ?: existing?.did ?: "",
                uidText = session.discovered.uidText,
                uidHex = session.discovered.uidHex,
                cameraSsid = cameraSsid,
                ip = session.discovered.ip,
                port = session.discovered.port,
                p2pKey = session.key,
                homeSsid = homeSsid,
                lastSeen = now,
                status = "Vinculada a $homeSsid",
                active = false
            )
            CameraStore.upsert(app, cam)
            setStep("bridge", "Configuración WiFi de casa", StepStatus.OK,
                "${cam.name} → $homeSsid (TNP=${usedTnp}, TCP6000=${used6000})")
            provisionStatus = "Vinculada «${cam.name}» a $homeSsid. " +
                if (usedTnp) "Aceptado por TNP 0x1400." else "Aceptado por TCP 6000."

            if (returnHome) {
                provisionStatus += " Volviendo al WiFi de casa…"
                WifiAssistant.releaseNetwork(app)
                WifiAssistant.bindProcessToNetwork(app, null)
                Thread.sleep(2500)
                var homeNet: Network? = null
                if (WifiAssistant.currentSsid(app) == homeSsid) {
                    homeNet = WifiAssistant.findWifiNetwork(app)
                }
                if (homeNet == null) {
                    log("Conectando el móvil al WiFi de casa ($homeSsid)…")
                    homeNet = WifiAssistant.connectToCameraAp(app, homeSsid, homePassword, 30000, ::log)
                }
                if (homeNet != null) {
                    activeNetwork = homeNet
                    WifiAssistant.bindProcessToNetwork(app, homeNet)
                    log("Móvil en WiFi de casa. Esperando a que la cámara aparezca…")
                    Thread.sleep(4000)
                    val scan = scanLinkedCameras()
                    val found = scan.cameras.any { it.uidHex == session.discovered.uidHex }
                    provisionStatus += if (found) " Cámara detectada en tu WiFi." else " Cámara vinculada; aún no responde en tu WiFi (puede tardar unos segundos)."
                } else {
                    provisionStatus += " No se pudo volver automáticamente al WiFi de casa."
                }
            }
            setState(ConnState.IDLE, "Cámara vinculada a $homeSsid. Pulsa Conectar o elige la cámara en la lista.")
            return ProvisionResult(true, provisionStatus, usedTnp, used6000)
        } catch (e: Throwable) {
            provisionStatus = "Error en el puente: ${e.message}"
            setState(ConnState.IDLE, provisionStatus)
            return ProvisionResult(false, provisionStatus)
        } finally {
            provisioning.set(false)
        }
    }

    fun scanLinkedCameras(): ScanResult {
        val network = WifiAssistant.findWifiNetwork(app)
        if (network != null) {
            activeNetwork = network
            WifiAssistant.bindProcessToNetwork(app, network)
        }
        setStep("scan", "Escaneo de cámaras en la WiFi actual", StepStatus.RUNNING, "UDP 32108…")
        var found = PpppDiscovery.findAll(null, network, 7000, ::log)
        if (found.isEmpty() && network != null) {
            log("Reintentando escaneo con la ruta por proceso…")
            found = PpppDiscovery.findAll(null, null, 6000, ::log)
        }
        val current = WifiAssistant.currentSsid(app) ?: ""
        val now = System.currentTimeMillis()
        val existingList = CameraStore.load(app)
        for (d in found) {
            val existing = existingList.firstOrNull { it.uidHex == d.uidHex }
            val cam = LinkedCamera(
                id = existing?.id ?: d.uidHex,
                name = existing?.name?.takeIf { it.isNotBlank() }
                    ?: ("Cámara " + d.uidText.trim().takeLast(6).ifBlank { d.uidHex.takeLast(6) }),
                did = existing?.did ?: "",
                uidText = d.uidText,
                uidHex = d.uidHex,
                cameraSsid = existing?.cameraSsid ?: "",
                ip = d.ip,
                port = d.port,
                p2pKey = existing?.p2pKey ?: "",
                homeSsid = existing?.homeSsid?.ifBlank { current } ?: current,
                lastSeen = d.lastSeen,
                status = "En línea en ${current.ifBlank { "red local" }}",
                active = existing?.active ?: false
            )
            CameraStore.upsert(app, cam)
        }
        // Mark stored cameras not discovered as offline (unless they are the active streaming one).
        val foundIds = found.map { it.uidHex }.toSet()
        for (c in CameraStore.load(app)) {
            if (!foundIds.contains(c.uidHex) && c.id != activeCameraId) {
                CameraStore.updateStatus(app, c.id, "No detectada en ${current.ifBlank { "esta red" }}")
            }
        }
        lastScanSummary = if (found.isEmpty()) "No se encontraron cámaras en la WiFi actual."
        else "${found.size} cámara(s) encontrada(s) en ${current.ifBlank { "la red local" }}."
        setStep("scan", "Escaneo de cámaras en la WiFi actual",
            if (found.isEmpty()) StepStatus.WARN else StepStatus.OK, lastScanSummary)
        return ScanResult(found, lastScanSummary)
    }

    fun runNetworkDiagnostics(): String {
        val net = WifiAssistant.findWifiNetwork(app) ?: activeNetwork
        if (net != null) WifiAssistant.bindProcessToNetwork(app, net)
        val sb = StringBuilder()
        sb.append("WiFi: ").append(WifiAssistant.currentSsid(app) ?: "—")
            .append(" · IP ").append(WifiAssistant.currentWifiIp(app) ?: "—").append('\n')
        log("=== Diagnóstico de red local ===")
        setStep("diag", "Diagnóstico de red local", StepStatus.RUNNING, "Buscando cámaras PPPP…")
        var found = PpppDiscovery.findAll(cameraIp, net, 5000, ::log)
        if (found.isEmpty() && net != null) found = PpppDiscovery.findAll(cameraIp, null, 5000, ::log)
        val target = found.firstOrNull()?.ip ?: cameraIp
        sb.append("UDP 32108 LanSearch: ").append(if (found.isEmpty()) "sin respuesta" else "${found.size} cámara(s)")
        for (d in found) sb.append("\n  ").append(d.ip).append(':').append(d.port).append(" UID=").append(d.uidText)
        sb.append('\n')
        sb.append("IP objetivo para sondas: ").append(target).append('\n')
        val ports = listOf(21, 80, 443, 554, 6000, 8080, 8192, 32100)
        val open = ArrayList<Int>()
        for (p in ports) {
            val ok = Port6000.probe(target, p, net, 900)
            if (ok) open.add(p)
            sb.append("TCP ").append(p).append(": ").append(if (ok) "ABIERTO" else "cerrado/sin respuesta").append('\n')
        }
        log("Puertos TCP probados en $target: abiertos=$open")
        val preview = Port6000.preview(target, net)
        if (preview != null) {
            sb.append("TCP 6000 ap_preview: did=").append(preview.did ?: "?")
                .append(" tnp_uid=").append(preview.tnpUid ?: "?").append('\n')
            previewDid = preview.did ?: ""
            previewTnpUid = preview.tnpUid ?: ""
        } else {
            sb.append("TCP 6000 ap_preview: sin respuesta\n")
        }
        val recovery = KeyRecovery.recover(target, net, ftpConfig(), ::log)
        if (recovery != null) {
            sb.append("FTP 21: ").append(recovery.detail).append('\n')
            sb.append("Claves recuperadas: ").append(recovery.keys.size).append('\n')
            if (!recovery.p2pid.isNullOrBlank()) sb.append("p2pid: ").append(recovery.p2pid).append('\n')
            if (!recovery.did.isNullOrBlank()) sb.append("did: ").append(recovery.did).append('\n')
        } else {
            sb.append("FTP 21: no disponible\n")
        }
        val text = sb.toString()
        log("Diagnóstico:\n$text")
        setStep("diag", "Diagnóstico de red local", if (open.isNotEmpty() || found.isNotEmpty()) StepStatus.OK else StepStatus.WARN,
            "IP $target · TCP abiertos: ${open.ifEmpty { "ninguno" }} · PPPP: ${found.size} cámara(s)")
        return text
    }

    // ------------------------- API local -------------------------

    private fun startApiIfNeeded() {
        if (apiServer == null) {
            val server = LocalApiServer(apiPortPref, apiKey, this, ::log)
            apiServer = server
        }
        val s = apiServer ?: return
        if (s.start()) {
            apiPortActual = s.port
            log("API local activa en el puerto $apiPortActual")
        } else {
            apiPortActual = 0
        }
    }

    fun stopApi() {
        apiServer?.stop()
        apiServer = null
        apiPortActual = 0
    }

    fun ensureApiStarted() {
        if (apiServer == null || apiPortActual == 0) startApiIfNeeded()
    }

    override fun isConnected(): Boolean = transportRef.get()?.isRunning() == true && state != ConnState.ERROR

    private fun requireTransport(): PpppTransport {
        val tr = transportRef.get()
        if (tr == null || !tr.isRunning()) throw ProtocolException("La cámara no está conectada.")
        return tr
    }

    override fun statusJson(): String {
        val now = System.currentTimeMillis()
        val lastAge = if (lastVideoAt > 0) (now - lastVideoAt).coerceAtLeast(0) else -1
        val uptime = if (connectedAt > 0) ((now - connectedAt) / 1000).coerceAtLeast(0) else 0
        val sb = StringBuilder()
        sb.append("{\"ok\":true")
        sb.append(",\"state\":\"").append(state.name.lowercase()).append("\"")
        sb.append(",\"connected\":").append(isConnected())
        sb.append(",\"message\":").append(LocalApiServer.jsonString(stateMessage))
        sb.append(",\"lastError\":").append(LocalApiServer.jsonString(lastError))
        sb.append(",\"uptimeSec\":").append(uptime)
        sb.append(",\"activeCameraId\":").append(LocalApiServer.jsonString(activeCameraId))
        sb.append(",\"tnpVersion\":").append(tnpVersionUsed)
        sb.append(",\"camera\":{")
        sb.append("\"ip\":").append(LocalApiServer.jsonString(cameraIpFound.ifEmpty { cameraIp }))
        sb.append(",\"port\":").append(cameraPortFound)
        sb.append(",\"uid\":").append(LocalApiServer.jsonString(uidText))
        sb.append(",\"uidHex\":").append(LocalApiServer.jsonString(uidHex))
        sb.append(",\"firmware\":").append(LocalApiServer.jsonString(firmware))
        sb.append(",\"did\":").append(LocalApiServer.jsonString(previewDid.ifEmpty { recoveryDid }))
        val ci = cameraInfo
        sb.append(",\"hardwareVersion\":").append(ci?.hardwareVersion ?: -1)
        sb.append(",\"interfaceVersion\":").append(ci?.interfaceVersion ?: -1)
        sb.append(",\"sdFreeMb\":").append(ci?.sdFreeMb ?: 0)
        sb.append(",\"sdTotalMb\":").append(ci?.sdTotalMb ?: 0)
        sb.append(",\"flipped\":").append(ci?.flipped ?: false)
        sb.append(",\"dayNightMode\":").append(ci?.dayNightMode ?: -1)
        sb.append(",\"motionTracking\":").append(ci?.motionTracking ?: false)
        sb.append(",\"ledOff\":").append(ci?.ledOff ?: false)
        sb.append("}")
        sb.append(",\"video\":{\"width\":").append(videoWidth)
        sb.append(",\"height\":").append(videoHeight)
        sb.append(",\"codec\":").append(LocalApiServer.jsonString(videoCodec))
        sb.append(",\"fps\":").append(fps)
        sb.append(",\"kbps\":").append(kbps)
        sb.append(",\"lastFrameAgeMs\":").append(lastAge)
        sb.append(",\"resolution\":").append(LocalApiServer.jsonString(resolutionName(currentResolution)))
        sb.append("}")
        sb.append(",\"api\":{\"port\":").append(apiPortActual)
        sb.append(",\"apiKeyRequired\":true}")
        sb.append(",\"ips\":[")
        val ips = WifiAssistant.localIpv4Addresses()
        ips.forEachIndexed { i, ip ->
            if (i > 0) sb.append(',')
            sb.append(LocalApiServer.jsonString(ip))
        }
        sb.append("]")
        sb.append(",\"network\":{\"vpnDetected\":").append(vpnDetected)
        sb.append(",\"wifiSsid\":").append(LocalApiServer.jsonString(WifiAssistant.currentSsid(app) ?: ""))
        sb.append(",\"wifiIp\":").append(LocalApiServer.jsonString(WifiAssistant.currentWifiIp(app) ?: ""))
        sb.append("}}")
        return sb.toString()
    }

    override fun cameraJson(): String {
        val ci = cameraInfo
        val sb = StringBuilder("{\"ok\":true")
        sb.append(",\"name\":\"YI IoT Bulb\"")
        sb.append(",\"model\":\"YI IoT E27\"")
        sb.append(",\"deviceId\":").append(LocalApiServer.jsonString(previewDid.ifEmpty { recoveryDid }.ifEmpty { camDeviceId }))
        sb.append(",\"serial\":").append(LocalApiServer.jsonString(camSerial))
        sb.append(",\"mac\":").append(LocalApiServer.jsonString(camMac))
        sb.append(",\"configuredIp\":").append(LocalApiServer.jsonString(cameraIp))
        sb.append(",\"configuredSsid\":").append(LocalApiServer.jsonString(cameraSsid))
        sb.append(",\"connected\":").append(isConnected())
        sb.append(",\"uid\":").append(LocalApiServer.jsonString(uidText))
        sb.append(",\"uidHex\":").append(LocalApiServer.jsonString(uidHex))
        sb.append(",\"firmware\":").append(LocalApiServer.jsonString(firmware))
        sb.append(",\"ftpKeyRecovered\":").append(ftpKeyFound)
        sb.append(",\"recoveryP2pId\":").append(LocalApiServer.jsonString(recoveryP2pId))
        sb.append(",\"tnpVersion\":").append(tnpVersionUsed)
        if (ci != null) {
            sb.append(",\"info\":{")
            sb.append("\"hardwareVersion\":").append(ci.hardwareVersion)
            sb.append(",\"interfaceVersion\":").append(ci.interfaceVersion)
            sb.append(",\"isUtc\":").append(ci.isUtc)
            sb.append(",\"sdStatus\":").append(ci.tfStatus)
            sb.append(",\"sdFreeMb\":").append(ci.sdFreeMb)
            sb.append(",\"sdTotalMb\":").append(ci.sdTotalMb)
            sb.append(",\"cameraOff\":").append(ci.cameraOff)
            sb.append(",\"ledOff\":").append(ci.ledOff)
            sb.append(",\"flipped\":").append(ci.flipped)
            sb.append(",\"dayNightMode\":").append(ci.dayNightMode)
            sb.append(",\"recordMode\":").append(ci.recordMode)
            sb.append(",\"motionTracking\":").append(ci.motionTracking)
            sb.append(",\"presetCount\":").append(ci.presetCount)
            sb.append(",\"signalQuality\":").append(ci.signalQuality)
            sb.append("}")
        }
        sb.append("}")
        return sb.toString()
    }

    override fun camerasJson(): String {
        val list = CameraStore.load(app)
        val sb = StringBuilder("{\"ok\":true,\"activeCameraId\":").append(LocalApiServer.jsonString(activeCameraId))
        sb.append(",\"cameras\":[")
        list.forEachIndexed { i, c ->
            if (i > 0) sb.append(',')
            sb.append('{')
            sb.append("\"id\":").append(LocalApiServer.jsonString(c.id))
            sb.append(",\"name\":").append(LocalApiServer.jsonString(c.name))
            sb.append(",\"did\":").append(LocalApiServer.jsonString(c.did))
            sb.append(",\"uid\":").append(LocalApiServer.jsonString(c.uidText))
            sb.append(",\"uidHex\":").append(LocalApiServer.jsonString(c.uidHex))
            sb.append(",\"cameraSsid\":").append(LocalApiServer.jsonString(c.cameraSsid))
            sb.append(",\"ip\":").append(LocalApiServer.jsonString(c.ip))
            sb.append(",\"port\":").append(c.port)
            sb.append(",\"homeSsid\":").append(LocalApiServer.jsonString(c.homeSsid))
            sb.append(",\"status\":").append(LocalApiServer.jsonString(c.status))
            sb.append(",\"lastSeen\":").append(c.lastSeen)
            sb.append(",\"active\":").append(c.id == activeCameraId)
            sb.append("}")
        }
        sb.append("],\"scan\":").append(LocalApiServer.jsonString(lastScanSummary)).append('}')
        return sb.toString()
    }

    override fun diagnosticsJson(): String {
        val sb = StringBuilder("{\"ok\":true")
        sb.append(",\"steps\":[")
        diagSteps().forEachIndexed { i, s ->
            if (i > 0) sb.append(',')
            sb.append("{\"id\":").append(LocalApiServer.jsonString(s.id))
            sb.append(",\"label\":").append(LocalApiServer.jsonString(s.label))
            sb.append(",\"status\":\"").append(s.status.name.lowercase()).append("\"")
            sb.append(",\"detail\":").append(LocalApiServer.jsonString(s.detail)).append('}')
        }
        sb.append("],\"candidates\":[")
        candidateLogSnapshot().forEachIndexed { i, c ->
            if (i > 0) sb.append(',')
            sb.append(LocalApiServer.jsonString(c))
        }
        sb.append("],\"tnpVersion\":").append(tnpVersionUsed)
        sb.append(",\"preview\":{\"did\":").append(LocalApiServer.jsonString(previewDid))
        sb.append(",\"tnpUid\":").append(LocalApiServer.jsonString(previewTnpUid)).append('}')
        sb.append(",\"recovery\":{\"p2pid\":").append(LocalApiServer.jsonString(recoveryP2pId))
        sb.append(",\"ssid\":").append(LocalApiServer.jsonString(recoverySsid))
        sb.append(",\"did\":").append(LocalApiServer.jsonString(recoveryDid))
        sb.append(",\"bindKeyFound\":").append(recoveryBindKey.isNotBlank()).append('}')
        sb.append(",\"provisionStatus\":").append(LocalApiServer.jsonString(provisionStatus))
        sb.append('}')
        return sb.toString()
    }

    override fun scanJson(): String {
        val result = scanLinkedCameras()
        val sb = StringBuilder("{\"ok\":true,\"found\":").append(result.cameras.size)
        sb.append(",\"note\":").append(LocalApiServer.jsonString(result.note))
        sb.append(",\"cameras\":[")
        result.cameras.forEachIndexed { i, d ->
            if (i > 0) sb.append(',')
            sb.append("{\"uid\":").append(LocalApiServer.jsonString(d.uidText))
            sb.append(",\"uidHex\":").append(LocalApiServer.jsonString(d.uidHex))
            sb.append(",\"ip\":").append(LocalApiServer.jsonString(d.ip))
            sb.append(",\"port\":").append(d.port).append('}')
        }
        sb.append("]}")
        return sb.toString()
    }

    override fun snapshotJpeg(): ByteArray? {
        val copy: List<VideoFrame>
        synchronized(ringLock) { copy = ring.toList() }
        if (copy.isEmpty()) return null
        return SnapshotDecoder.capture(copy, ::log)
    }

    override fun ptz(direction: String, durationMs: Int): String {
        val dir = direction.trim().lowercase(Locale.US)
        val code = when (dir) {
            "up", "arriba", "1" -> 1
            "down", "abajo", "2" -> 2
            "left", "izquierda", "3" -> 3
            "right", "derecha", "4" -> 4
            "stop", "parar", "0" -> 0
            else -> return "{\"ok\":false,\"error\":\"Dirección inválida (up/down/left/right/stop)\"}"
        }
        return try {
            synchronized(cmdLock) {
                val tr = requireTransport()
                if (code == 0) {
                    tr.executeNoWait(Tnp.CMD_PTZ_STOP, ByteArray(4))
                    return "{\"ok\":true,\"action\":\"stop\"}"
                }
                val payload = Tnp.beInt(code) + Tnp.beInt(0)
                tr.executeNoWait(Tnp.CMD_PTZ_MOVE, payload)
                try {
                    Thread.sleep(durationMs.coerceIn(50, 500).toLong())
                } finally {
                    try {
                        tr.executeNoWait(Tnp.CMD_PTZ_STOP, ByteArray(4))
                    } catch (_: Throwable) {
                    }
                }
            }
            val dirs = listOf("", "up", "down", "left", "right")
            "{\"ok\":true,\"action\":\"move\",\"direction\":\"${dirs[code]}\",\"durationMs\":${durationMs.coerceIn(50, 500)}}"
        } catch (e: Throwable) {
            errorJson(e)
        }
    }

    override fun setLightMode(mode: String): String {
        val m = mode.trim().lowercase(Locale.US)
        val value = when (m) {
            "ir", "infrared", "infrarrojo", "noche", "night", "0" -> 0
            "color", "colour", "luz", "1" -> 1
            "auto", "automatico", "automático", "2" -> 2
            else -> return "{\"ok\":false,\"error\":\"Modo inválido (ir/color/auto)\"}"
        }
        return try {
            synchronized(cmdLock) {
                val tr = requireTransport()
                tr.execute(Tnp.CMD_LIGHT_MODE_REQ, Tnp.beInt(value), Tnp.CMD_LIGHT_MODE_RESP, 4000)
            }
            "{\"ok\":true,\"mode\":\"$m\",\"value\":$value}"
        } catch (e: Throwable) {
            errorJson(e)
        }
    }

    override fun setLed(on: Boolean): String {
        return try {
            synchronized(cmdLock) {
                val tr = requireTransport()
                tr.executeNoWait(Tnp.CMD_LED_REQ, Tnp.beInt(if (on) 0 else 1))
            }
            "{\"ok\":true,\"led\":$on,\"sent\":true}"
        } catch (e: Throwable) {
            errorJson(e)
        }
    }

    override fun setRotation(enabled: Boolean): String {
        return try {
            synchronized(cmdLock) {
                val tr = requireTransport()
                tr.execute(Tnp.CMD_SET_ROTATION_REQ, Tnp.beInt(if (enabled) 1 else 0), Tnp.CMD_SET_ROTATION_RESP, 4000)
            }
            "{\"ok\":true,\"rotation\":$enabled}"
        } catch (e: Throwable) {
            errorJson(e)
        }
    }

    override fun setTracking(enabled: Boolean): String {
        return try {
            synchronized(cmdLock) {
                val tr = requireTransport()
                tr.execute(Tnp.CMD_SET_TRACKING_REQ, Tnp.beInt(if (enabled) 1 else 0), Tnp.CMD_SET_TRACKING_RESP, 4000)
            }
            "{\"ok\":true,\"tracking\":$enabled}"
        } catch (e: Throwable) {
            errorJson(e)
        }
    }

    override fun setResolution(mode: String): String {
        val m = mode.trim().lowercase(Locale.US)
        val value = when (m) {
            "auto", "0" -> 0
            "hd", "alta", "1" -> 1
            "sd", "baja", "2" -> 2
            else -> return "{\"ok\":false,\"error\":\"Resolución inválida (auto/hd/sd)\"}"
        }
        return try {
            synchronized(cmdLock) {
                val tr = requireTransport()
                useCount = (useCount % 127) + 1
                tr.execute(Tnp.CMD_SET_RESOLUTION_REQ, Tnp.beInt(value) + Tnp.beInt(useCount), Tnp.CMD_SET_RESOLUTION_RESP, 4000)
                currentResolution = value
                preferredResolution = value
                prefs.edit().putInt("resolution", value).apply()
                frameOrder.reset()
                decoder?.resetStream()
                tr.execute(Tnp.CMD_START_VIDEO, Tnp.startVideoPayload(useCount, value), null, 1200)
            }
            "{\"ok\":true,\"resolution\":\"$m\",\"value\":$value}"
        } catch (e: Throwable) {
            errorJson(e)
        }
    }

    override fun reboot(): String {
        return try {
            synchronized(cmdLock) {
                val tr = requireTransport()
                tr.executeNoWait(Tnp.CMD_RESTART, ByteArray(8))
            }
            "{\"ok\":true,\"message\":\"Reinicio enviado\"}"
        } catch (e: Throwable) {
            errorJson(e)
        }
    }

    override fun reconnect(): String {
        if (!connecting.get()) Thread({ startConnect() }, "YiReconnectReq").apply { isDaemon = true; start() }
        return "{\"ok\":true,\"message\":\"Reconectando\"}"
    }

    private fun errorJson(e: Throwable): String =
        "{\"ok\":false,\"error\":${LocalApiServer.jsonString(e.message ?: e.javaClass.simpleName)}}"
}
