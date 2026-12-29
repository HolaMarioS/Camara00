package com.yilocal.control

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24])
class EngineIntegrationTest {
    private lateinit var camera: FakeLanCamera

    private class FakeLanCamera {
        val socket = DatagramSocket(null)
        private val running = AtomicBoolean(true)
        private val outSeq = IntArray(8)
        @Volatile var client: InetSocketAddress? = null
        @Volatile var wifiPayload: ByteArray? = null
        private val uid = "TNPABC12".toByteArray() + byteArrayOf(0, 0, 0x01, 0xE2.toByte()) + "XYZ".toByteArray() + ByteArray(5)
        private val worker: Thread

        init {
            socket.reuseAddress = true
            socket.bind(InetSocketAddress("127.0.0.1", 32108))
            socket.soTimeout = 120
            worker = Thread({ loop() }, "FakeLanCamera").apply { isDaemon = true; start() }
        }

        private fun loop() {
            val buf = ByteArray(65535)
            while (running.get()) {
                val dp = DatagramPacket(buf, buf.size)
                try {
                    socket.receive(dp)
                } catch (_: SocketTimeoutException) {
                    continue
                } catch (_: Throwable) {
                    break
                }
                val p = buf.copyOf(dp.length)
                if (p.size < 4 || (p[0].toInt() and 0xFF) != 0xF1) continue
                client = dp.socketAddress as InetSocketAddress
                when (p[1].toInt() and 0xFF) {
                    0x30 -> send(Tnp.envelope(0x41, uid))
                    0x41 -> send(Tnp.envelope(0x42, uid))
                    0xE0 -> send(Tnp.aliveAck())
                    0xD0 -> handleDrw(p)
                }
            }
        }

        private fun handleDrw(p: ByteArray) {
            val channel = p[5].toInt() and 0xFF
            val seq = Tnp.getU16(p, 6)
            send(Tnp.drwAck(channel, seq))
            val data = p.copyOfRange(8, p.size)
            if (channel != 0 || data.size < 48) return
            val body = data.copyOfRange(8, data.size)
            val command = Tnp.getU16(body, 0)
            val number = Tnp.getU16(body, 2)
            when (command) {
                0x1300 -> reply(number, 0x1301, 0, "6.0.24.10_TEST".toByteArray())
                0x0330 -> {
                    val info = ByteArray(120)
                    info[0] = 4
                    info[8] = 253.toByte()
                    Tnp.putU32(info, 40, 1024)
                    Tnp.putU32(info, 44, 2048)
                    reply(number, 0x0331, 0, info)
                }
                0x2345 -> {
                    sendVideo(2, true, 1)
                    sendVideo(3, false, 2)
                }
                0x1400 -> {
                    val payloadSize = Tnp.getU16(body, 6)
                    wifiPayload = body.copyOfRange(40, minOf(body.size, 40 + payloadSize))
                    reply(number, 0x0331, 0, ByteArray(0))
                }
                else -> reply(number, (command + 1) and 0xFFFF, 0, ByteArray(0))
            }
        }

        private fun reply(number: Int, command: Int, result: Int, data: ByteArray) {
            val body = ByteArray(40 + data.size)
            Tnp.putU16(body, 0, command)
            Tnp.putU16(body, 2, number)
            Tnp.putU16(body, 4, 0)
            Tnp.putU16(body, 6, data.size)
            Tnp.putU32(body, 8, result)
            System.arraycopy(data, 0, body, 40, data.size)
            sendDrw(0, Tnp.buildTnpMessage(Tnp.KIND_COMMAND, body))
        }

        private fun sendVideo(channel: Int, keyframe: Boolean, sequence: Int) {
            val hdr = ByteArray(24)
            Tnp.putU16(hdr, 0, Tnp.CODEC_H264)
            hdr[2] = if (keyframe) 1 else 0
            hdr[5] = 1
            Tnp.putU16(hdr, 6, sequence)
            Tnp.putU16(hdr, 8, 1280)
            Tnp.putU16(hdr, 10, 720)
            Tnp.putU32(hdr, 12, 1000)
            val payload = byteArrayOf(0, 0, 0, 1, 0x65, 1, 2, 3, 4)
            sendDrw(channel, Tnp.buildTnpMessage(Tnp.KIND_VIDEO, hdr + payload))
        }

        private fun sendDrw(channel: Int, data: ByteArray) {
            val seq: Int
            synchronized(this) {
                seq = outSeq[channel]
                outSeq[channel] = (seq + 1) and 0xFFFF
            }
            send(Tnp.drw(channel, seq, data))
        }

        private fun send(packet: ByteArray) {
            val c = client ?: return
            try {
                socket.send(DatagramPacket(packet, packet.size, c.address, c.port))
            } catch (_: Throwable) {
            }
        }

        fun stop() {
            running.set(false)
            socket.close()
        }
    }

    @Before
    fun setUp() {
        camera = FakeLanCamera()
    }

    @After
    fun tearDown() {
        Engine.disconnect()
        Engine.shutdown()
        camera.stop()
    }

    @Test
    fun engineAutoConnectFlowWithLoopbackCamera() {
        val app = RuntimeEnvironment.getApplication()
        Engine.init(app)
        Engine.cameraIp = "127.0.0.1"
        Engine.cameraSsid = ""
        Engine.autoConnectAp = false
        Engine.userKey = "abcdefghijklmno"
        Engine.deviceKey = ""
        Engine.autoReconnect = false
        Engine.preferredResolution = 1
        Engine.startConnect()
        val deadline = System.currentTimeMillis() + 9000
        while (System.currentTimeMillis() < deadline && Engine.state != ConnState.STREAMING && Engine.state != ConnState.ERROR) {
            Thread.sleep(100)
        }
        assertEquals("Mensaje: ${Engine.stateMessage}", ConnState.STREAMING, Engine.state)
        assertEquals("6.0.24.10_TEST", Engine.firmware)
        assertEquals(1280, Engine.videoWidth)
        assertEquals(720, Engine.videoHeight)
        assertTrue(Engine.uidText.startsWith("TNPABC12"))
        val status = Engine.statusJson()
        assertTrue(status.contains("\"state\":\"streaming\""))
        assertTrue(status.contains("\"firmware\":\"6.0.24.10_TEST\""))
        assertTrue(Engine.cameraJson().contains("TNPABC12"))
        assertTrue(Engine.logSnapshot(100).any { it.contains("Autenticación correcta") })
    }

    @Test
    fun provisionCameraSendsHomeWifiOverTnp() {
        val app = RuntimeEnvironment.getApplication()
        Engine.init(app)
        Engine.cameraIp = "127.0.0.1"
        Engine.cameraSsid = ""
        Engine.autoConnectAp = false
        Engine.userKey = "abcdefghijklmno"
        Engine.deviceKey = ""
        Engine.manualP2pKey = ""
        Engine.autoReconnect = false
        Engine.ftpEnabled = false
        val result = Engine.provisionCurrentCamera("MiCasa", "ClaveCasa123", "", false)
        assertTrue("Resultado: ${result.message}", result.ok)
        assertTrue(result.usedTnp)
        val payload = camera.wifiPayload
        assertTrue("No se recibió 0x1400", payload != null)
        val text = String(payload!!, Charsets.UTF_8)
        assertTrue("Payload inesperado: $text", text.startsWith("MiCasa\nClaveCasa123\n"))
        val cameras = CameraStore.load(Engine.app)
        assertTrue("Cámaras: $cameras", cameras.any { it.homeSsid == "MiCasa" && it.uidText.startsWith("TNPABC12") })
        assertTrue(Engine.diagSteps().any { it.id == "bridge" && it.status == StepStatus.OK })
        assertTrue(Engine.diagnosticsJson().contains("\"provisionStatus\""))
        assertTrue(Engine.camerasJson().contains("MiCasa"))
    }
}
