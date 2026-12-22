package com.metagemini.live.streaming

import android.util.Log
import com.metagemini.live.glasses.HevcNalParser
import com.metagemini.live.glasses.HevcParameterSetCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Localhost-only Annex-B elementary stream server for macOS ffplay / OBS via `adb forward`.
 *
 * Real glasses Meeting Preview feeds compressed HEVC with zero re-encoding. YUV fallback
 * (mock camera) feeds hardware H.264. Clients may connect, drop, and reconnect without
 * affecting the glasses camera session.
 */
class UsbVideoStreamServer(
    private val port: Int = UsbStreamSnapshot.DEFAULT_USB_STREAM_PORT,
) {
    private val running = AtomicBoolean(false)
    private val executor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "UsbVideoStream").apply { isDaemon = true }
    }
    private val clients = CopyOnWriteArrayList<Client>()
    private val framesSent = AtomicLong(0)
    private val csdCollector = HevcParameterSetCollector()

    @Volatile
    private var codecLabel: String = "HEVC"

    @Volatile
    private var serverSocket: ServerSocket? = null

    private val _snapshot = MutableStateFlow(UsbStreamSnapshot(port = port))
    val snapshot: StateFlow<UsbStreamSnapshot> = _snapshot.asStateFlow()

    fun start(): Result<Unit> {
        if (!running.compareAndSet(false, true)) return Result.success(Unit)
        return try {
            val socket = ServerSocket()
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
            serverSocket = socket
            publish()
            executor.execute { acceptLoop(socket) }
            Log.i(TAG, "USB video stream listening on 127.0.0.1:$port")
            Result.success(Unit)
        } catch (t: Throwable) {
            running.set(false)
            _snapshot.value = _snapshot.value.copy(
                isRunning = false,
                lastError = "USB stream bind failed: ${t.message}",
            )
            Result.failure(t)
        }
    }

    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        clients.forEach { it.closeQuietly() }
        clients.clear()
        csdCollector.reset()
        framesSent.set(0)
        publish()
    }

    fun offerHevc(accessUnit: ByteArray, isCodecConfig: Boolean) {
        if (!running.get() || accessUnit.isEmpty()) return
        codecLabel = "HEVC"
        val annexB = HevcNalParser.normalizeToAnnexB(accessUnit)
        csdCollector.offer(annexB)
        val keyframe = HevcNalParser.containsIrap(annexB)
        broadcast(annexB, isCodecConfig = isCodecConfig, isKeyframe = keyframe)
    }

    fun offerH264(accessUnit: ByteArray, isCodecConfig: Boolean) {
        if (!running.get() || accessUnit.isEmpty()) return
        codecLabel = "H.264"
        broadcast(accessUnit, isCodecConfig = isCodecConfig, isKeyframe = isCodecConfig || looksLikeAvcIdr(accessUnit))
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (running.get()) {
            try {
                val clientSocket = socket.accept()
                clientSocket.tcpNoDelay = true
                clientSocket.keepAlive = true
                val client = Client(clientSocket)
                clients += client
                csdCollector.complete()?.let { csd ->
                    client.write(csd)
                }
                publish()
                Log.i(TAG, "USB stream client connected (${clients.size})")
            } catch (io: IOException) {
                if (running.get()) {
                    Log.w(TAG, "USB stream accept failed: ${io.message}")
                }
            } catch (t: Throwable) {
                Log.w(TAG, "USB stream accept error: ${t.message}")
            }
        }
    }

    private fun broadcast(frame: ByteArray, isCodecConfig: Boolean, isKeyframe: Boolean) {
        if (clients.isEmpty()) return
        val stale = mutableListOf<Client>()
        clients.forEach { client ->
            val sent = client.offer(frame, isCodecConfig, isKeyframe)
            if (!sent) stale += client
        }
        if (stale.isNotEmpty()) {
            stale.forEach { client ->
                client.closeQuietly()
                clients.remove(client)
            }
            publish()
        } else {
            framesSent.incrementAndGet()
            publish()
        }
    }

    private fun publish() {
        _snapshot.value = UsbStreamSnapshot(
            isRunning = running.get(),
            port = port,
            clientCount = clients.size,
            codecLabel = codecLabel,
            framesSent = framesSent.get(),
            lastError = _snapshot.value.lastError.takeIf { !running.get() },
        )
    }

    private inner class Client(private val socket: Socket) {
        private val gate = UsbStreamClientGate()
        private val lock = Any()

        fun offer(frame: ByteArray, isCodecConfig: Boolean, isKeyframe: Boolean): Boolean {
            if (!gate.shouldSend(frame, isCodecConfig, isKeyframe)) return true
            return write(frame)
        }

        fun write(frame: ByteArray): Boolean {
            synchronized(lock) {
                return try {
                    val output = socket.getOutputStream()
                    output.write(frame)
                    output.flush()
                    true
                } catch (_: Throwable) {
                    false
                }
            }
        }

        fun closeQuietly() {
            runCatching { socket.close() }
        }
    }

    companion object {
        private const val TAG = "UsbVideoStreamServer"

        fun looksLikeAvcIdr(data: ByteArray): Boolean {
            var i = 0
            while (i + 4 < data.size) {
                val start3 = data[i] == 0.toByte() && data[i + 1] == 0.toByte() && data[i + 2] == 1.toByte()
                val start4 = i + 4 < data.size &&
                    data[i] == 0.toByte() && data[i + 1] == 0.toByte() &&
                    data[i + 2] == 0.toByte() && data[i + 3] == 1.toByte()
                val headerIndex = when {
                    start4 -> i + 4
                    start3 -> i + 3
                    else -> {
                        i++
                        continue
                    }
                }
                if (headerIndex < data.size) {
                    val nalType = data[headerIndex].toInt() and 0x1F
                    if (nalType == 5) return true
                }
                i = headerIndex
            }
            return false
        }
    }
}
