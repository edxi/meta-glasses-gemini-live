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
import java.net.SocketTimeoutException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Localhost-only Annex-B elementary stream server for macOS ffplay / OBS via `adb forward`.
 *
 * Each client has a bounded outbound queue drained by its own writer thread so a slow
 * Mac player cannot stall the DAT camera collector or other clients.
 */
class UsbVideoStreamServer(
    private val port: Int = UsbStreamSnapshot.DEFAULT_USB_STREAM_PORT,
) {
    private val running = AtomicBoolean(false)
    private val clients = CopyOnWriteArrayList<Client>()
    private val framesSent = AtomicLong(0)
    private val hevcCsdCollector = HevcParameterSetCollector()
    private val avcCsdCollector = AvcParameterSetCollector()

    @Volatile
    private var codec: UsbStreamCodec = UsbStreamCodec.HEVC

    @Volatile
    private var executor: ExecutorService = newExecutor()

    @Volatile
    private var serverSocket: ServerSocket? = null

    private val _snapshot = MutableStateFlow(UsbStreamSnapshot(port = port))
    val snapshot: StateFlow<UsbStreamSnapshot> = _snapshot.asStateFlow()

    val boundPort: Int
        get() = serverSocket?.localPort ?: port

    val boundAddress: InetAddress?
        get() = serverSocket?.inetAddress

    fun start(): Result<Unit> {
        if (!running.compareAndSet(false, true)) return Result.success(Unit)
        if (executor.isShutdown) {
            executor = newExecutor()
        }
        return try {
            val socket = ServerSocket()
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
            serverSocket = socket
            publish()
            executor.execute { acceptLoop(socket) }
            logInfo("USB video stream listening on 127.0.0.1:${socket.localPort}")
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
        hevcCsdCollector.reset()
        avcCsdCollector.reset()
        framesSent.set(0)
        executor.shutdownNow()
        runCatching { executor.awaitTermination(500, TimeUnit.MILLISECONDS) }
        publish()
    }

    fun seedHevcCsd(csd: ByteArray) {
        if (csd.isEmpty()) return
        hevcCsdCollector.offer(csd)
        codec = UsbStreamCodec.HEVC
    }

    fun seedAvcCsd(csd: ByteArray) {
        if (csd.isEmpty()) return
        avcCsdCollector.offer(csd)
        codec = UsbStreamCodec.AVC
    }

    fun currentHevcCsd(): ByteArray? = hevcCsdCollector.complete()

    fun currentAvcCsd(): ByteArray? = avcCsdCollector.complete()

    fun offerHevc(accessUnit: ByteArray, isCodecConfig: Boolean) {
        if (!running.get() || accessUnit.isEmpty()) return
        codec = UsbStreamCodec.HEVC
        val annexB = HevcNalParser.normalizeToAnnexB(accessUnit)
        hevcCsdCollector.offer(annexB)
        broadcast(
            annexB,
            isCodecConfig = isCodecConfig,
            isKeyframe = HevcNalParser.containsIrap(annexB),
        )
    }

    fun offerH264(accessUnit: ByteArray, isCodecConfig: Boolean) {
        if (!running.get() || accessUnit.isEmpty()) return
        codec = UsbStreamCodec.AVC
        avcCsdCollector.offer(accessUnit)
        broadcast(
            accessUnit,
            isCodecConfig = isCodecConfig,
            isKeyframe = isCodecConfig || AvcNalParser.containsIdr(accessUnit),
        )
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (running.get()) {
            try {
                val clientSocket = socket.accept()
                clientSocket.tcpNoDelay = true
                clientSocket.keepAlive = true
                clientSocket.soTimeout = CLIENT_WRITE_TIMEOUT_MS
                val client = Client(clientSocket, codec)
                val csd = currentCsd()
                if (csd != null) {
                    client.enqueue(csd)
                }
                client.armKeyframeGate()
                client.startWriter()
                clients += client
                publish()
                logInfo("USB stream client connected (${clients.size})")
            } catch (io: IOException) {
                if (running.get()) {
                    logWarn("USB stream accept failed: ${io.message}")
                }
            } catch (t: Throwable) {
                logWarn("USB stream accept error: ${t.message}")
            }
        }
    }

    private fun currentCsd(): ByteArray? {
        return when (codec) {
            UsbStreamCodec.HEVC -> hevcCsdCollector.complete()
            UsbStreamCodec.AVC -> avcCsdCollector.complete()
        }
    }

    private fun broadcast(frame: ByteArray, isCodecConfig: Boolean, isKeyframe: Boolean) {
        if (clients.isEmpty()) return
        val stale = mutableListOf<Client>()
        clients.forEach { client ->
            if (!client.offer(frame, isCodecConfig, isKeyframe)) {
                stale += client
            }
        }
        if (stale.isNotEmpty()) {
            stale.forEach { client ->
                client.closeQuietly()
                clients.remove(client)
            }
        } else {
            framesSent.incrementAndGet()
        }
        publish()
    }

    private fun publish() {
        _snapshot.value = UsbStreamSnapshot(
            isRunning = running.get(),
            port = boundPort,
            clientCount = clients.size,
            codecLabel = if (codec == UsbStreamCodec.AVC) "H.264" else "HEVC",
            framesSent = framesSent.get(),
            lastError = _snapshot.value.lastError.takeIf { !running.get() },
        )
    }

    private inner class Client(
        private val socket: Socket,
        codec: UsbStreamCodec,
    ) {
        private val gate = UsbStreamClientGate(codec)
        private val queue = ArrayBlockingQueue<ByteArray>(CLIENT_QUEUE_CAPACITY)
        private val alive = AtomicBoolean(true)
        private var writer: Thread? = null

        fun armKeyframeGate() {
            gate.onClientConnected()
        }

        fun startWriter() {
            writer = Thread({ writerLoop() }, "UsbClientWriter").apply {
                isDaemon = true
                start()
            }
        }

        fun offer(frame: ByteArray, isCodecConfig: Boolean, isKeyframe: Boolean): Boolean {
            if (!alive.get()) return false
            if (!gate.shouldSend(frame, isCodecConfig, isKeyframe)) return true
            return enqueue(frame)
        }

        fun enqueue(frame: ByteArray): Boolean {
            if (!alive.get()) return false
            if (queue.offer(frame)) return true
            queue.poll()
            if (queue.offer(frame)) return true
            closeQuietly()
            return false
        }

        private fun writerLoop() {
            try {
                val output = socket.getOutputStream()
                while (alive.get() && running.get()) {
                    val frame = queue.poll(200, TimeUnit.MILLISECONDS) ?: continue
                    output.write(frame)
                    output.flush()
                }
            } catch (_: SocketTimeoutException) {
                logWarn("USB client write timed out; dropping client")
            } catch (_: Throwable) {
                // Client disconnected.
            } finally {
                closeQuietly()
                clients.remove(this)
                publish()
            }
        }

        fun closeQuietly() {
            alive.set(false)
            queue.clear()
            runCatching { socket.close() }
            writer?.interrupt()
        }
    }

    companion object {
        private const val TAG = "UsbVideoStreamServer"
        private const val CLIENT_QUEUE_CAPACITY = 12
        private const val CLIENT_WRITE_TIMEOUT_MS = 1500

        fun looksLikeAvcIdr(data: ByteArray): Boolean = AvcNalParser.containsIdr(data)

        private fun newExecutor(): ExecutorService {
            return Executors.newCachedThreadPool { runnable ->
                Thread(runnable, "UsbVideoStream").apply { isDaemon = true }
            }
        }

        private fun logInfo(message: String) {
            runCatching { Log.i(TAG, message) }
        }

        private fun logWarn(message: String) {
            runCatching { Log.w(TAG, message) }
        }
    }
}
