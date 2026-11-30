package com.breakthebarriers.unbar.tunnel

import android.content.Context
import android.util.Log
import com.breakthebarriers.unbar.data.tunnel.CoreTunnelBridge
import com.breakthebarriers.unbar.model.AetherIpVersion
import com.breakthebarriers.unbar.model.AetherLogLevel
import com.breakthebarriers.unbar.model.AetherNoise
import com.breakthebarriers.unbar.model.AetherProtocol
import com.breakthebarriers.unbar.model.AetherScanMode
import com.breakthebarriers.unbar.model.AetherSettings
import com.breakthebarriers.unbar.model.AetherTransport
import com.breakthebarriers.unbar.model.LogLevel
import com.breakthebarriers.unbar.model.TunnelStats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Optional Aether (Cloudflare WARP) data-plane backend.
 *
 * Aether is a Rust userspace WARP client, not an Android VpnService:
 * it opens an encrypted MASQUE/WireGuard tunnel and exposes it as a
 * local SOCKS5 proxy. Unbar therefore keeps its existing VpnService
 * and hev-socks5-tunnel data plane and simply points hev at Aether's
 * loopback SOCKS5 listener instead of the Go DNS-tunnel SOCKS5
 * listener. This file is the only place that knows about Aether.
 *
 * The native side is a tiny JNI shim (`cpp/aether_jni.c`) over the
 * upstream C FFI (`aether/src/ffi.rs`): `aether_core_start` starts
 * the full provisioning/scan/tunnel job with the verified CLI flags,
 * and `aether_job_poll`/`aether_job_cancel`/`aether_job_free` manage
 * it. The shim opens `libaether.so` with dlopen() at runtime rather
 * than linking it, so the optional library can never affect the app's
 * own native build. CI builds that library for the three supported
 * ABIs. If it is absent (a local build, a build that deliberately
 * excludes Aether) or too new for the device, [isAvailable] returns
 * false and the UI reports that the backend is not available instead
 * of crashing.
 *
 * Aether keeps its identity under `<filesDir>/aether/`: the base
 * path is `aether.toml`, and Aether derives the MASQUE identity as
 * `aether-masque.toml`. The directory is never cleared by Unbar, so
 * reconnects reuse the same WARP identity.
 */
object AetherBackend {
    private const val TAG = "AetherBackend"
    private const val LOOPBACK = "127.0.0.1"

    // Aether's startup includes the first WARP registration (when no
    // identity exists yet) plus a gateway scan. 180 s is deliberately
    // generous; the user can cancel from the UI and the connect job is
    // cancellation-aware between probe attempts.
    private const val READY_TIMEOUT_MS = 180_000L
    private const val PROBE_TIMEOUT_MS = 700
    private const val CONNECT_TIMEOUT_MS = 5_000
    private const val STOP_TIMEOUT_MS = 3_000L

    // A plain TCP target that Aether can reach through the tunnel.
    // 1.1.1.1:443 is used instead of a hostname so the health check
    // does not depend on Aether's own resolver; a SOCKS CONNECT is
    // answered only after the tunnel stream is established.
    private const val PROBE_HOST = "1.1.1.1"
    private const val PROBE_PORT = 443

    var logSink: ((LogLevel, String) -> Unit)? = null

    @Volatile
    private var jobId: Long = 0L

    @Volatile
    private var socksPort: Int = 0

    @Volatile
    private var libraryLoaded: Boolean = false

    private val lifecycleLock = Any()

    /** True when `libaether-jni.so` (and its `libaether.so`) is packaged. */
    fun isAvailable(): Boolean {
        if (!ensureLoaded()) return false
        // The shim is always in the APK; the Aether library itself is
        // opened with dlopen() at runtime, so this is what says
        // whether the library is present AND loadable on this
        // device (a library built for a newer Android than the
        // device runs cannot be loaded).
        return runCatching { AetherNative.nativeLibraryPresent() }.getOrDefault(false)
    }

    /** Aether core version, or null when the library is unavailable. */
    fun version(): String? {
        if (!ensureLoaded()) return null
        return runCatching {
            val reply = parseReply(AetherNative.nativeVersion())
            reply.optString("version").takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    /**
     * Start Aether on `127.0.0.1:[port]` and wait until its SOCKS5
     * listener actually answers a greeting. The listener is bound
     * early by Aether but its greeting is held until the tunnel is
     * ready, so a completed greeting is a real readiness signal.
     *
     * The arguments are built from [settings] — the user's own Aether
     * profile — by [buildAetherArgs]. Nothing is passed through the
     * environment: Aether's FFI takes an argv only, and an OS env var
     * would survive into the next run.
     *
     * On any failure the job is cancelled before the Result is
     * returned; a cancellation is rethrown so the service's existing
     * "cancelled job owns no teardown" logic still applies.
     */
    suspend fun start(
        context: Context,
        port: Int,
        settings: AetherSettings,
        logLevel: String = "info"
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (!ensureLoaded()) {
            return@withContext Result.failure(
                IllegalStateException(
                    "Aether backend is not available on this device " +
                        "(the JNI shim could not be loaded)"
                )
            )
        }
        if (!isAvailable()) {
            return@withContext Result.failure(
                IllegalStateException(
                    "Aether backend is not available on this device " +
                        "(libaether.so is missing, or it needs a newer Android " +
                        "than this device runs)"
                )
            )
        }

        try {
            // Defensive: the service single-flights connects, but a
            // previous job must never be left behind.
            if (jobId != 0L) stop()

            val configDir = File(context.filesDir, "aether").apply { mkdirs() }
            if (!configDir.isDirectory) {
                throw IllegalStateException("Could not create Aether config directory ${configDir.absolutePath}")
            }
            val configPath = File(configDir, "aether.toml").absolutePath

            val argumentList = buildAetherArgs(
                settings = settings,
                port = port,
                configPath = configPath,
                logLevel = logLevel
            )
            logSink?.invoke(LogLevel.INFO, "Aether arguments: ${argumentList.joinToString(" ")}")
            val arguments = JSONArray().apply {
                argumentList.forEach { put(it) }
            }

            val reply = parseReply(
                AetherNative.nativeCoreStart(arguments.toString().toByteArray(Charsets.UTF_8))
            )
            if (!reply.optBoolean("ok", false)) {
                throw IllegalStateException(
                    reply.optString("error").ifBlank { "Aether refused to start" }
                )
            }
            val id = reply.optLong("job", 0L)
            if (id <= 0L) throw IllegalStateException("Aether did not return a job id")

            jobId = id
            socksPort = port
            logSink?.invoke(LogLevel.INFO, "Aether core started (job $id, SOCKS $LOOPBACK:$port)")

            val deadline = System.currentTimeMillis() + READY_TIMEOUT_MS
            while (currentCoroutineContext().isActive) {
                if (jobId != id) {
                    throw IllegalStateException("Aether start was superseded")
                }
                val poll = pollJob(id)
                if (poll.optString("state") == "done") {
                    val result = poll.optJSONObject("result")
                    val error = result?.optString("error").orEmpty()
                    throw IllegalStateException(
                        error.ifBlank { "Aether stopped before it became ready" }
                    )
                }
                if (socksGreeting(PROBE_TIMEOUT_MS)) {
                    logSink?.invoke(LogLevel.INFO, "Aether SOCKS5 is ready on $LOOPBACK:$port")
                    return@withContext Result.success(Unit)
                }
                if (System.currentTimeMillis() >= deadline) {
                    throw IllegalStateException(
                        "Aether did not become ready within ${READY_TIMEOUT_MS / 1000}s"
                    )
                }
                delay(250L)
            }
            throw kotlinx.coroutines.CancellationException("Aether start cancelled")
        } catch (e: Throwable) {
            stop()
            if (e is kotlinx.coroutines.CancellationException) throw e
            logSink?.invoke(LogLevel.ERROR, "Aether failed to start: ${e.message ?: e.javaClass.simpleName}")
            Result.failure(e)
        }
    }

    /**
     * Cancel and free the running Aether job. Safe to call when
     * nothing is running, and safe from the service's dedicated stop
     * thread. Blocks for at most [STOP_TIMEOUT_MS] while the job
     * winds down.
     */
    fun stop() {
        val id = synchronized(lifecycleLock) {
            val current = jobId
            jobId = 0L
            current
        }
        if (id == 0L) return
        if (!ensureLoaded()) return

        runCatching { AetherNative.nativeJobCancel(id) }
        val deadline = System.currentTimeMillis() + STOP_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            val poll = runCatching { pollJob(id) }.getOrNull()
            if (poll == null || poll.optString("state") == "done") break
            try {
                Thread.sleep(50L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            }
        }
        runCatching { AetherNative.nativeJobFree(id) }
        logSink?.invoke(LogLevel.INFO, "Aether core stopped (job $id)")
    }

    /** Whether the Aether job is still running. */
    fun isRunning(): Boolean {
        val id = jobId
        if (id == 0L || !ensureLoaded()) return false
        return runCatching {
            pollJob(id).optString("state") != "done"
        }.getOrDefault(false)
    }

    /**
     * Byte counters for the UI. In VPN mode the TUN data plane is the
     * same hev-socks5-tunnel used by the DNS backend, so its tx/rx
     * counters are the real wire totals. In SOCKS mode there is no
     * TUN bridge and Aether's FFI exposes no byte counters, so the
     * totals stay zero (documented limitation).
     */
    fun statsSnapshot(): CoreTunnelBridge.StatsSnapshot {
        val hev = HevSocks5Tunnel.getStats()
        val tx = hev?.txBytes ?: 0L
        val rx = hev?.rxBytes ?: 0L
        return CoreTunnelBridge.StatsSnapshot(
            stats = TunnelStats(
                bytesUpSession = tx,
                bytesDownSession = rx,
                wireUpSession = tx,
                wireDownSession = rx
            )
        )
    }

    /**
     * Round-trip time of a real SOCKS5 CONNECT through Aether, or -1
     * when the tunnel is not usable. Used for the Home latency and
     * the service watchdog.
     */
    fun testLatency(): Long {
        val port = socksPort
        if (port <= 0 || !isRunning()) return -1L
        return runCatching {
            val startedNs = System.nanoTime()
            Socket().use { socket ->
                socket.connect(InetSocketAddress(LOOPBACK, port), CONNECT_TIMEOUT_MS)
                socket.soTimeout = CONNECT_TIMEOUT_MS
                val out = socket.getOutputStream()
                val input = socket.getInputStream()

                // Greeting: SOCKS5, one method, "no authentication".
                out.write(byteArrayOf(0x05, 0x01, 0x00))
                out.flush()
                val greeting = ByteArray(2)
                readFully(input, greeting)
                if (greeting[0] != 0x05.toByte() || greeting[1] != 0x00.toByte()) {
                    error("Aether SOCKS5 greeting was rejected")
                }

                // CONNECT 1.1.1.1:443 (IPv4 address form).
                val address = PROBE_HOST.split('.').map { it.toInt().toByte() }.toByteArray()
                out.write(byteArrayOf(0x05, 0x01, 0x00, 0x01) + address +
                    byteArrayOf((PROBE_PORT shr 8).toByte(), PROBE_PORT.toByte()))
                out.flush()

                val head = ByteArray(4)
                readFully(input, head)
                if (head[0] != 0x05.toByte() || head[1] != 0x00.toByte()) {
                    error("Aether SOCKS5 CONNECT failed (${head[1]})")
                }
                // Consume the bound address so the socket is left in a
                // clean state (the connection is closed immediately).
                when (head[3].toInt()) {
                    0x01 -> readFully(input, ByteArray(4 + 2))
                    0x04 -> readFully(input, ByteArray(16 + 2))
                    0x03 -> {
                        val length = input.read()
                        if (length < 0) error("Aether SOCKS5 reply ended early")
                        readFully(input, ByteArray(length + 2))
                    }
                    else -> error("Aether SOCKS5 reply used an unknown address type")
                }
            }
            (System.nanoTime() - startedNs) / 1_000_000L
        }.getOrDefault(-1L)
    }

    /** Health check alias used by the service watchdog. */
    fun test(): Long = testLatency()

    private fun pollJob(id: Long): JSONObject {
        val reply = parseReply(AetherNative.nativeJobPoll(id))
        if (!reply.optBoolean("ok", false)) {
            throw IllegalStateException(
                reply.optString("error").ifBlank { "Aether job $id is unavailable" }
            )
        }
        return reply
    }

    private fun socksGreeting(timeoutMs: Int): Boolean {
        val port = socksPort
        if (port <= 0) return false
        return runCatching {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(LOOPBACK, port), timeoutMs)
                socket.soTimeout = timeoutMs
                val out = socket.getOutputStream()
                val input = socket.getInputStream()
                out.write(byteArrayOf(0x05, 0x01, 0x00))
                out.flush()
                val reply = ByteArray(2)
                readFully(input, reply)
                reply[0] == 0x05.toByte() && reply[1] == 0x00.toByte()
            }
        }.getOrDefault(false)
    }

    private fun readFully(input: InputStream, buffer: ByteArray) {
        var offset = 0
        while (offset < buffer.size) {
            val read = input.read(buffer, offset, buffer.size - offset)
            if (read < 0) error("Unexpected end of stream")
            offset += read
        }
    }

    private fun parseReply(raw: ByteArray?): JSONObject {
        val text = raw?.let { String(it, Charsets.UTF_8) }
        if (text.isNullOrBlank()) error("Aether returned no reply")
        return JSONObject(text)
    }

    private fun ensureLoaded(): Boolean {
        if (libraryLoaded) return true
        synchronized(this) {
            if (libraryLoaded) return true
            libraryLoaded = try {
                System.loadLibrary("aether-jni")
                Log.d(TAG, "Aether native libraries loaded")
                true
            } catch (e: UnsatisfiedLinkError) {
                Log.w(TAG, "Aether native library is not packaged: ${e.message}")
                false
            }
        }
        return libraryLoaded
    }
}

/**
 * The log level Aether runs with.
 *
 * The user picks a level in Settings; the app's own "Diagnostic logs"
 * switch is a floor on top of it — with diagnostics on, Aether never
 * runs quieter than DEBUG, so its progress is visible in the app's
 * Logs screen. With diagnostics off the user's own level is used as
 * it is.
 */
internal fun effectiveAetherLogLevel(
    settings: AetherSettings,
    diagnosticLogsEnabled: Boolean
): String {
    val user = when (settings.logLevel) {
        AetherLogLevel.ERROR -> "error"
        AetherLogLevel.WARN -> "warn"
        AetherLogLevel.INFO -> "info"
        AetherLogLevel.DEBUG -> "debug"
        AetherLogLevel.TRACE -> "trace"
    }
    if (!diagnosticLogsEnabled) return user
    val order = listOf("error", "warn", "info", "debug", "trace")
    val userIndex = order.indexOf(user)
    val floorIndex = order.indexOf("debug")
    return if (userIndex < floorIndex) order[floorIndex] else user
}

/**
 * Builds the argv for `aether_core_start` from the user's Aether
 * profile.
 *
 * Every flag here exists in the upstream CLI (aether/src/cli.rs at the
 * pinned revision) and every value is one the upstream code accepts.
 * The rules that the flags themselves imply:
 *
 *  * the MASQUE transport (--h2 / --h3) means something for the
 *    MASQUE family only — MASQUE and MASQUE-in-MASQUE — so it is
 *    passed for those two;
 *  * HTTP/2 fragmentation (--fragment*) is an HTTP/2-over-TCP
 *    feature, so it is passed for the MASQUE family over HTTP/2 only;
 *  * --keepalive is a WireGuard setting, --startup-secs a MASQUE one;
 *  * --gool-peer implies the GOOL protocol, so the generic --peer is
 *    not passed at the same time — the profile never carries two
 *    contradictory peers;
 *  * an empty or zero value means "Aether's own default", so the flag
 *    is not passed at all.
 *
 * Everything is passed as an argument, never as an environment
 * variable: Aether's FFI takes an argv only, and an OS env var would
 * survive into the next run (settings::fresh() clears the in-process
 * map, not the process environment).
 */
internal fun buildAetherArgs(
    settings: AetherSettings,
    port: Int,
    configPath: String,
    logLevel: String
): List<String> {
    val args = mutableListOf<String>()

    // The protocol.
    when (settings.protocol) {
        AetherProtocol.MASQUE -> args += "--masque"
        AetherProtocol.WIREGUARD -> args += "--wg"
        AetherProtocol.GOOL -> args += "--gool"
        AetherProtocol.MIM -> args += "--mim"
    }

    // The MASQUE transport: HTTP/3 (QUIC) or HTTP/2 (TCP). Named
    // explicitly so Aether never has to ask — it cannot ask on
    // Android anyway (stdin is not a terminal there).
    //
    // It applies to the MASQUE family: plain MASQUE and
    // MASQUE-in-MASQUE, where both hops run on the same carrier.
    if (settings.protocol == AetherProtocol.MASQUE ||
        settings.protocol == AetherProtocol.MIM
    ) {
        args += if (settings.transport == AetherTransport.H3) "--h3" else "--h2"
    }

    // How hard Aether hunts for a working Cloudflare edge.
    args += "--scan"
    args += when (settings.scanMode) {
        AetherScanMode.TURBO -> "turbo"
        AetherScanMode.BALANCED -> "balanced"
        AetherScanMode.THOROUGH -> "thorough"
        AetherScanMode.VERIFIED -> "verified"
        AetherScanMode.IRONCLAD -> "ironclad"
    }

    // The camouflage / junk-packet profile.
    args += "--noize"
    args += when (settings.noise) {
        AetherNoise.OFF -> "off"
        AetherNoise.LIGHT -> "light"
        AetherNoise.BALANCED -> "balanced"
        AetherNoise.AGGRESSIVE -> "aggressive"
    }

    // The IP version of the tunnel.
    args += when (settings.ipVersion) {
        AetherIpVersion.V4 -> "-4"
        AetherIpVersion.V6 -> "-6"
        AetherIpVersion.DUAL -> "--dual"
    }

    // Data-plane validation before the tunnel is served.
    if (!settings.dataCheck) args += "--no-data-check"

    // Reuse the last working gateway instead of scanning again.
    args += if (settings.quickReconnect) "--quick-reconnect" else "--no-quick-reconnect"

    // HTTP/2 fragmentation — the MASQUE family over HTTP/2 only.
    if (settings.fragment &&
        (settings.protocol == AetherProtocol.MASQUE ||
            settings.protocol == AetherProtocol.MIM) &&
        settings.transport == AetherTransport.H2
    ) {
        args += "--fragment"
        if (settings.fragmentSize.isNotBlank()) {
            args += "--fragment-size"
            args += settings.fragmentSize
        }
        if (settings.fragmentDelay.isNotBlank()) {
            args += "--fragment-delay"
            args += settings.fragmentDelay
        }
    }

    // A pinned Cloudflare edge. Only one source, never two: each
    // protocol has its own flag, and the generic --peer is used only
    // where the upstream CLI honours it (plain MASQUE).
    when (settings.protocol) {
        AetherProtocol.WIREGUARD -> {
            if (settings.wgPeer.isNotBlank()) {
                args += "--wg-peer"
                args += settings.wgPeer
            }
        }
        AetherProtocol.GOOL -> {
            if (settings.goolPeer.isNotBlank()) {
                args += "--gool-peer"
                args += settings.goolPeer
            }
        }
        AetherProtocol.MIM -> {
            // MASQUE-in-MASQUE has two hops: the outer one the
            // network sees and the inner one reached through it.
            if (settings.mimOuterPeer.isNotBlank()) {
                args += "--mim-outer"
                args += settings.mimOuterPeer
            }
            if (settings.mimInnerPeer.isNotBlank()) {
                args += "--mim-inner"
                args += settings.mimInnerPeer
            }
        }
        else -> {
            if (settings.peer.isNotBlank()) {
                args += "--peer"
                args += settings.peer
            }
        }
    }

    // Timers. 0 means "Aether's own default", so the flag is skipped.
    if (settings.keepaliveSecs > 0 && settings.protocol == AetherProtocol.WIREGUARD) {
        args += "--keepalive"
        args += settings.keepaliveSecs.toString()
    }
    if (settings.validateSecs > 0) {
        args += "--validate-secs"
        args += settings.validateSecs.toString()
    }
    if (settings.startupSecs > 0 &&
        (settings.protocol == AetherProtocol.MASQUE ||
            settings.protocol == AetherProtocol.MIM)
    ) {
        args += "--startup-secs"
        args += settings.startupSecs.toString()
    }
    if (settings.reconnectSecs > 0) {
        args += "--reconnect-secs"
        args += settings.reconnectSecs.toString()
    }

    // Where the SOCKS5 listener goes, and where Aether keeps its own
    // identity file (aether.toml). Unbar creates the directory and
    // names the file; Aether writes and owns the file itself.
    args += "--bind"
    args += "127.0.0.1:$port"
    args += "--config"
    args += configPath

    // The log level.
    args += "--log-level"
    args += logLevel

    return args
}

/**
 * JNI surface of `cpp/aether_jni.c`. Kept top-level (not nested) so
 * the JNI symbol names are the simple
 * `Java_com_breakthebarriers_unbar_tunnel_AetherNative_*` form.
 *
 * The shim opens `libaether.so` with dlopen() and resolves the six
 * FFI entry points with dlsym() at runtime, so the optional library
 * is never a link-time dependency of the app.
 *
 * The replies are raw UTF-8 **byte arrays**, not Java Strings:
 * `NewStringUTF()` expects the JNI "modified UTF-8", which encodes a
 * code point outside the Basic Multilingual Plane differently from
 * the standard UTF-8 that Rust produces. Decoding the bytes here
 * with `String(bytes, Charsets.UTF_8)` is exact for every input.
 */
object AetherNative {
    /** Whether `libaether.so` was found and exposes the expected FFI. */
    external fun nativeLibraryPresent(): Boolean
    external fun nativeVersion(): ByteArray?
    external fun nativeCoreStart(argumentsJson: ByteArray): ByteArray?
    external fun nativeJobPoll(id: Long): ByteArray?
    external fun nativeJobCancel(id: Long): ByteArray?
    external fun nativeJobFree(id: Long): ByteArray?
}
