package com.yilocal.control

import android.content.Context
import android.content.SharedPreferences
import android.net.Network
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

enum class ConnState { IDLE, PREPARING, CONNECTING, AUTHENTICATING, CONNECTED, STREAMING, ERROR }

object Engine : ApiHandler {
    private const val PREFS = "yilocal"
    private const val MAX_LOGS = 400

    lateinit var app: Context
    private lateinit var prefs: SharedPreferences

    // ---- Configuración (valores por defecto = cámara del usuario) ----
    @Volatile var cameraIp: String = "192.168.10.1"
    @Volatile var cameraSsid: String = "CAM_4SFH05250526"
    @Volatile var apPassword: String = "12345678"
    @Volatile var userKey: String = ""
    @Volatile var deviceKey: String = ""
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
    @Volatile var connectedAt: Long = 0
    @Volatile var wantConnected: Boolean = false

    private val logs = ArrayDeque<String>()
    private val logLock = Any()
    private val generation = AtomicInteger(0)
    private val connecting = AtomicBoolean(false)
    private val schedulerStarted = AtomicBoolean(false)
    private var transportRef: AtomicReference<PpppTransport?> = AtomicReference(null)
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

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        cameraIp = prefs.getString("camera_ip", cameraIp) ?: cameraIp
        cameraSsid = prefs.getString("camera_ssid", cameraSsid) ?: cameraSsid
        apPassword = prefs.getString("ap_password", apPassword) ?: apPassword
        userKey = prefs.getString("user_key", userKey) ?: userKey
        deviceKey = prefs.getString("device_key", deviceKey) ?: deviceKey
        camDeviceId = prefs.getString("cam_device_id", camDeviceId) ?: camDeviceId
        camSerial = prefs.getString("cam_serial", camSerial) ?: camSerial
        camMac = prefs.getString("cam_mac", camMac) ?: camMac
        apiPortPref = prefs.getInt("api_port", apiPortPref)
        apiKey = prefs.getString("api_key", "") ?: ""
        if (apiKey.length < 16) {
            apiKey = Tnp.hex(ByteArray(16).also { java.security.SecureRandom().nextBytes(it) })
        }
        autoReconnect = prefs.getBoolean("auto_reconnect", autoReconnect)
        autoConnectAp = prefs.getBoolean("auto_connect_ap", autoConnectAp)
        preferredResolution = prefs.getInt("resolution", preferredResolution).coerceIn(0, 2)
        currentResolution = preferredResolution
        startScheduler()
    }

    fun saveConfig(
        ip: String, ssid: String, apPass: String, keyInput: String, keyDevice: String,
        deviceId: String, serial: String, mac: String, port: Int, newApiKey: String,
        reconnect: Boolean, connectAp: Boolean, resolution: Int
    ) {
        cameraIp = ip.trim().ifEmpty { "192.168.10.1" }
        cameraSsid = ssid.trim()
        apPassword = apPass
        userKey = keyInput.trim()
        deviceKey = keyDevice.trim()
        camDeviceId = deviceId.trim()
        camSerial = serial.trim()
        camMac = mac.trim()
        apiPortPref = port.coerceIn(1024, 65535)
        if (newApiKey.isNotBlank() && newApiKey != apiKey) apiKey = newApiKey.trim()
        autoReconnect = reconnect
        autoConnectAp = connectAp
        preferredResolution = resolution.coerceIn(0, 2)
        prefs.edit()
            .putString("camera_ip", cameraIp)
            .putString("camera_ssid", cameraSsid)
            .putString("ap_password", apPassword)
            .putString("user_key", userKey)
            .putString("device_key", deviceKey)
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
        // fps and kbps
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
                Thread {
                    try {
                        useCount = (useCount % 127) + 1
                        currentResolution = preferredResolution
                        frameOrder.reset()
                        decoder?.resetStream()
                        tr.execute(Tnp.CMD_START_VIDEO, Tnp.startVideoPayload(useCount, currentResolution), null, 1500)
                    } catch (e: Throwable) {
                        log("No se pudo reintentar el vídeo: ${e.message}")
                    }
                }.start()
            }
        }
        if (wantConnected && state == ConnState.ERROR && autoReconnect && !connecting.get()) {
            if (now - lastErrorAt > 6000) startConnect()
        }
    }

    @Volatile private var lastErrorAt: Long = 0

    fun startConnect() {
        synchronized(connectLock) {
            if (connecting.get()) return
            connecting.set(true)
        }
        wantConnected = true
        val gen = generation.incrementAndGet()
        Thread({ connectFlow(gen) }, "YiConnect").start()
    }

    fun disconnect() {
        wantConnected = false
        generation.incrementAndGet()
        closeTransport("Desconectado por el usuario")
        setState(ConnState.IDLE, "Desconectado")
        connectedAt = 0
        WifiAssistant.releaseNetwork(app)
    }

    fun shutdown() {
        wantConnected = false
        generation.incrementAndGet()
        closeTransport("Apagando")
        stopApi()
        WifiAssistant.releaseNetwork(app)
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

    private fun connectFlow(gen: Int) {
        try {
            lastError = ""
            setState(ConnState.PREPARING, "Preparando red local…")
            closeTransport("Reconectando")
            vpnDetected = WifiAssistant.hasVpn(app)
            if (vpnDetected) log("VPN activa detectada. Los sockets de la cámara se enlazan directamente a la WiFi/WiFi AP para no pasar por la VPN.")
            if (!WifiAssistant.isLocationEnabled(app)) {
                log("Ubicación del sistema desactivada: Android 7-9 puede ocultar redes WiFi y bloquear el escaneo. Si la conexión falla, activa Ubicación.")
            }

            var network: Network? = null
            if (autoConnectAp && cameraSsid.isNotBlank()) {
                setState(ConnState.PREPARING, "Conectando a la WiFi de la cámara ($cameraSsid)…")
                network = WifiAssistant.connectToCameraAp(app, cameraSsid, apPassword, 30000, ::log)
                if (network == null) {
                    log("No se obtuvo la red WiFi del AP; se intentará con la red WiFi actual.")
                }
            }
            if (network == null) network = WifiAssistant.findWifiNetwork(app)
            if (network == null) {
                log("Aviso: no hay ninguna red WiFi activa; se intentará igualmente por la interfaz local.")
            } else {
                val ip = WifiAssistant.currentWifiIp(app)
                if (ip != null) log("Red WiFi actual: $ip")
            }
            if (gen != generation.get()) return@connectFlow

            setState(ConnState.CONNECTING, "Buscando la cámara por PPPP (UDP 32108)…")
            val recoveryRef = AtomicReference<RecoveryResult?>(null)
            val ftpThread = Thread({
                try {
                    recoveryRef.set(KeyRecovery.recover(cameraIp, network, ::log))
                } catch (e: Throwable) {
                    log("Recuperación FTP: ${e.message}")
                }
            }, "YiFtpKey").also { it.start() }

            val discovered = PpppDiscovery.find(cameraIp, network, 6500, ::log)
            try {
                ftpThread.join(9000)
            } catch (_: InterruptedException) {
            }
            val recovery = recoveryRef.get()
            if (recovery != null) {
                ftpKeyFound = recovery.keys.isNotEmpty()
                recoveryP2pId = recovery.p2pid ?: ""
                recoverySsid = recovery.ssid ?: ""
                recoveryWifiPassword = recovery.wifiPassword ?: ""
                if (recovery.p2pid != null) log("p2pid de la cámara: ${recovery.p2pid}")
            }
            if (gen != generation.get()) {
                try { discovered?.socket?.close() } catch (_: Throwable) {}
                return@connectFlow
            }
            if (discovered == null) {
                failConnect("No se encontró la cámara en la red. Comprueba que estás conectado a su WiFi (${cameraSsid.ifBlank { "AP de la cámara" }}) y que la cámara está encendida.")
                return@connectFlow
            }
            uidHex = discovered.uidHex
            uidText = discovered.uidText
            cameraIpFound = discovered.ip
            cameraPortFound = discovered.port
            log("Cámara encontrada: ${discovered.ip}:${discovered.port} · UID ${Tnp.printable(discovered.uid)}")

            setState(ConnState.CONNECTING, "Estableciendo sesión P2P local…")
            val transport = PpppTransport(discovered.socket, discovered.uid, discovered.ip, discovered.port, ::log)
            transport.onVideo = { frame -> onVideoFrame(frame) }
            transport.onClosed = { reason ->
                if (transportRef.get() === transport) {
                    transportRef.set(null)
                    lastError = reason
                    lastErrorAt = System.currentTimeMillis()
                    setState(ConnState.ERROR, reason)
                }
            }
            transportRef.set(transport)
            val initialKey = firstKeyCandidate(recovery)
            if (!transport.open(initialKey, 5000)) {
                transport.close("Sin P2P_RDY", notify = false)
                transportRef.compareAndSet(transport, null)
                failConnect("La cámara no abrió la sesión PPPP (sin P2P_RDY).")
                return@connectFlow
            }
            if (gen != generation.get()) {
                transport.close("Cancelado", notify = false)
                return@connectFlow
            }

            setState(ConnState.AUTHENTICATING, "Autenticando con la cámara…")
            val candidates = buildKeyCandidates(recovery, initialKey)
            if (candidates.isEmpty()) candidates.add("")
            var workingKey: String? = null
            var lastAuthError: String = "Clave rechazada"
            for (candidate in candidates) {
                if (gen != generation.get()) return@connectFlow
                transport.setKey(candidate)
                try {
                    val reply = transport.execute(Tnp.CMD_FIRMWARE_REQ, ByteArray(0), Tnp.CMD_FIRMWARE_RESP, 4500)
                    val fw = reply?.data?.let { String(it, Charsets.US_ASCII).trim { c -> c == '\u0000' || c.isWhitespace() } } ?: ""
                    workingKey = candidate
                    firmware = fw
                    log("Autenticación correcta. Firmware: ${fw.ifEmpty { "(sin cadena)" }} (clave de ${candidate.length} caracteres)")
                    break
                } catch (e: AuthenticationException) {
                    lastAuthError = e.message ?: "Clave rechazada (${e.result})"
                    log("Clave candidata rechazada (resultado ${e.result}); probando la siguiente…")
                } catch (e: CameraTimeoutException) {
                    lastAuthError = e.message ?: "Tiempo agotado"
                    log("Sin respuesta de autenticación con una clave candidata; probando la siguiente…")
                } catch (e: Throwable) {
                    lastAuthError = e.message ?: e.javaClass.simpleName
                    log("Error durante autenticación: $lastAuthError")
                }
            }
            if (workingKey == null) {
                transport.close("Autenticación fallida", notify = false)
                transportRef.compareAndSet(transport, null)
                failConnect("No se pudo autenticar: $lastAuthError. La cámara usa una clave local de 15 caracteres; la app intenta recuperarla por FTP y usar la contraseña de etiqueta. Si falla, conecta primero la app oficial una vez o escribe la clave de 15 caracteres en Ajustes.")
                return@connectFlow
            }
            deviceKey = workingKey
            prefs.edit().putString("device_key", workingKey).apply()

            // Device info
            try {
                val infoReply = transport.execute(Tnp.CMD_DEVICE_INFO_REQ, ByteArray(4), Tnp.CMD_DEVICE_INFO_RESP, 4000)
                if (infoReply != null) {
                    cameraInfo = Tnp.parseDeviceInfo(infoReply.data, firmware)
                    cameraInfo?.let { ci ->
                        log("Dispositivo: HW=${ci.hardwareVersion} IF=${ci.interfaceVersion} SD=${ci.sdFreeMb}/${ci.sdTotalMb} MB UTC=${ci.isUtc} giro=${ci.flipped} modoNoche=${ci.dayNightMode}")
                    }
                }
            } catch (e: Throwable) {
                log("No se pudo leer la información del dispositivo: ${e.message}")
            }

            setState(ConnState.CONNECTED, "Conectado. Solicitando vídeo…")
            currentResolution = preferredResolution
            useCount = 1
            frameOrder.reset()
            decoder?.resetStream()
            synchronized(ringLock) { ring.clear() }
            lastVideoAt = 0
            try {
                transport.execute(Tnp.CMD_START_VIDEO, Tnp.startVideoPayload(useCount, currentResolution), null, 1500)
                log("Stream de vídeo solicitado (resolución ${resolutionName(currentResolution)}).")
            } catch (e: Throwable) {
                log("No se pudo solicitar el vídeo: ${e.message}")
            }
            startApiIfNeeded()
            connectedAt = System.currentTimeMillis()
        } catch (e: Throwable) {
            lastError = e.message ?: e.javaClass.simpleName
            failConnect("Error inesperado: $lastError")
        } finally {
            connecting.set(false)
        }
    }

    private fun firstKeyCandidate(recovery: RecoveryResult?): String {
        recovery?.keys?.firstOrNull()?.let { return it }
        if (deviceKey.isNotBlank()) return deviceKey
        if (userKey.isNotBlank()) return userKey
        if (apPassword.isNotBlank()) return apPassword
        return "12345678"
    }

    private fun buildKeyCandidates(recovery: RecoveryResult?, initial: String): LinkedHashSet<String> {
        val list = LinkedHashSet<String>()
        recovery?.keys?.forEach { list.add(it) }
        if (deviceKey.isNotBlank()) list.add(deviceKey)
        if (userKey.isNotBlank()) list.add(userKey)
        if (apPassword.isNotBlank()) list.add(apPassword)
        if (initial.isNotBlank()) list.add(initial)
        list.add("12345678")
        list.remove("")
        return list
    }

    private fun failConnect(message: String) {
        lastError = message
        lastErrorAt = System.currentTimeMillis()
        setState(ConnState.ERROR, message)
    }

    private fun onVideoFrame(frame: VideoFrame) {
        val now = System.currentTimeMillis()
        lastVideoAt = now
        if (state != ConnState.STREAMING) {
            state = ConnState.STREAMING
            stateMessage = "Vídeo en directo"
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
                            it.next() // preserve the keyframe when possible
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
        sb.append(",\"camera\":{")
        sb.append("\"ip\":").append(LocalApiServer.jsonString(cameraIpFound.ifEmpty { cameraIp }))
        sb.append(",\"port\":").append(cameraPortFound)
        sb.append(",\"uid\":").append(LocalApiServer.jsonString(uidText))
        sb.append(",\"uidHex\":").append(LocalApiServer.jsonString(uidHex))
        sb.append(",\"firmware\":").append(LocalApiServer.jsonString(firmware))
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
        sb.append(",\"deviceId\":").append(LocalApiServer.jsonString(camDeviceId))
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
                // 0x4869: 0 = LED ON, 1 = LED OFF (fire-and-forget, como la app oficial)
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
        if (!connecting.get()) Thread({ startConnect() }, "YiReconnectReq").start()
        return "{\"ok\":true,\"message\":\"Reconectando\"}"
    }

    private fun errorJson(e: Throwable): String =
        "{\"ok\":false,\"error\":${LocalApiServer.jsonString(e.message ?: e.javaClass.simpleName)}}"
}
