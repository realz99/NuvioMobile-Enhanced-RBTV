package com.nuvio.app.core.network

import com.nuvio.app.features.addons.httpRequestRaw
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.Volatile
import kotlin.time.Clock

/**
 * Hosts-file ad blocking (StevenBlack/hosts): ad, tracker and pop-up domains are refused before
 * a connection is made. The list is fetched at start-up and refreshed daily; a request to a
 * blocked host (or any of its parent domains) fails as if the host did not exist.
 */
internal object AdBlock {
    const val LIST_URL = "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts"
    private const val REFRESH_MS = 24 * 60 * 60_000L
    private const val MAX_LIST_BYTES = 8 * 1024 * 1024

    /** Ad networks the RBtv++ app bundles (AdMaven, Mintegral/MBridge): always refused, list or not. */
    private val EXTRA = setOf("ad-maven.com", "admaven.com", "mbridge.com", "mintegral.com", "mintegral.net")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Mutex()
    @Volatile private var domains: Set<String> = emptySet()
    @Volatile private var loadedAt = 0L
    @Volatile private var started = false

    val size: Int get() = domains.size
    val ready: Boolean get() = domains.isNotEmpty()

    fun start() {
        if (started) return
        started = true
        scope.launch {
            while (true) {
                runCatching { refreshIfNeeded() }
                delay(60 * 60_000L)
            }
        }
    }

    suspend fun refreshIfNeeded(force: Boolean = false) {
        val now = Clock.System.now().toEpochMilliseconds()
        if (!force && domains.isNotEmpty() && now - loadedAt < REFRESH_MS) return
        lock.withLock {
            if (!force && domains.isNotEmpty() && Clock.System.now().toEpochMilliseconds() - loadedAt < REFRESH_MS) return
            val response = httpRequestRaw(
                method = "GET",
                url = LIST_URL,
                headers = mapOf("Accept" to "text/plain"),
                body = "",
                maxResponseBodyBytes = MAX_LIST_BYTES,
            )
            if (response.status !in 200..299) return
            val parsed = parse(response.body)
            if (parsed.isNotEmpty()) {
                domains = parsed
                loadedAt = Clock.System.now().toEpochMilliseconds()
            }
        }
    }

    fun isBlocked(host: String): Boolean {
        val h = host.lowercase().trimEnd('.')
        if (h.isEmpty()) return false
        if (matches(EXTRA, h)) return true
        if (domains.isEmpty()) return false
        return matches(domains, h)
    }

    private fun matches(set: Set<String>, h: String): Boolean {
        if (h in set) return true
        var i = h.indexOf('.')
        while (i >= 0) {
            if (h.substring(i + 1) in set) return true
            i = h.indexOf('.', i + 1)
        }
        return false
    }

    fun isBlockedUrl(url: String): Boolean = hostOf(url)?.let(::isBlocked) == true

    private fun hostOf(url: String): String? {
        val rest = url.substringAfter("://", "")
        if (rest.isEmpty()) return null
        val authority = rest.substringBefore('/').substringBefore('?').substringBefore('#').substringAfterLast('@')
        val host = if (authority.startsWith("[")) authority.substringBefore(']') + "]" else authority.substringBefore(':')
        return host.lowercase().takeIf { it.isNotEmpty() }
    }

    internal fun parse(text: String): Set<String> {
        val out = HashSet<String>(8192)
        for (raw in text.lineSequence()) {
            val line = raw.substringBefore('#').trim()
            if (line.isEmpty()) continue
            val parts = line.split(' ', '\t').filter { it.isNotEmpty() }
            if (parts.size < 2) continue
            val ip = parts[0]
            if (ip != "0.0.0.0" && ip != "127.0.0.1" && ip != "::" && ip != "::1") continue
            for (i in 1 until parts.size) {
                val host = parts[i].lowercase().trimEnd('.')
                if (host.isEmpty() || '.' !in host) continue
                if (host == "localhost.localdomain" || host == "local" || host == "broadcasthost" ||
                    host == "ip6-localhost" || host == "ip6-loopback" || host == "localhost") continue
                out += host
            }
        }
        return out
    }
}
