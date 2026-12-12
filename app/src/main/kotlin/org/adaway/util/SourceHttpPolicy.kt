package org.adaway.util

import com.google.common.net.InetAddresses
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.net.Proxy
import java.net.ProxySelector
import java.net.UnknownHostException
import java.util.Collections
import java.util.function.Supplier
import java.util.regex.Pattern

/** Network boundary for remote filter sources. Content-provider documents never use this client. */
object SourceHttpPolicy {
    private const val MAX_REDIRECTS = 20
    private val NUMERIC_HOST = Pattern.compile("[0-9.]+")

    // Special-use destinations are not general Internet source hosts. Keep public anycast
    // exceptions explicit, and classify the embedded IPv4 destination on standard DNS64.
    private val NON_PUBLIC_V4 = prefixes(
        "0.0.0.0/8", "10.0.0.0/8", "100.64.0.0/10", "127.0.0.0/8", "169.254.0.0/16",
        "172.16.0.0/12", "192.0.0.0/24", "192.0.2.0/24", "192.88.99.0/24", "192.168.0.0/16",
        "198.18.0.0/15", "198.51.100.0/24", "203.0.113.0/24", "224.0.0.0/3"
    )
    private val GLOBAL_V6 = Prefix("2000::/3")
    private val NAT64 = Prefix("64:ff9b::/96")
    private val NON_PUBLIC_V6 = prefixes("2001::/23", "2001:db8::/32", "2002::/16", "3fff::/20")
    private val PUBLIC_SPECIAL = prefixes(
        "192.0.0.9/32", "192.0.0.10/32", "2001:1::1/128", "2001:1::2/128", "2001:1::3/128",
        "2001:3::/32", "2001:4:112::/48"
    )

    @JvmStatic
    fun newClientBuilder(): OkHttpClient.Builder =
        newClientBuilder(Dns.SYSTEM, ProxySelector::getDefault)

    @JvmStatic
    @JvmName("newClientBuilder")
    internal fun newClientBuilder(
        resolver: Dns,
        proxies: Supplier<ProxySelector?>,
    ): OkHttpClient.Builder = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .proxy(Proxy.NO_PROXY)
        .dns { host ->
            val answers = ArrayList(resolver.lookup(host))
            if (answers.isEmpty() || answers.any { !isPublic(it.address) }) {
                throw UnknownHostException("Source destination is not public")
            }
            // These are the route addresses, not a separate DNS preflight.
            Collections.unmodifiableList(answers)
        }
        .addInterceptor { chain -> followRedirects(chain, proxies) }

    @Throws(IOException::class)
    private fun followRedirects(chain: Interceptor.Chain, proxies: Supplier<ProxySelector?>): Response {
        var request = chain.request()
        var redirects = 0
        while (true) {
            val url = request.url
            if (!allowedUrl(url)) throw IOException("A source requires public HTTPS")
            requireDirectRoute(url, proxies)
            val response = chain.proceed(request)
            val location = response.header("Location")
            if (!response.isRedirect || location == null) return response
            response.close()
            val next = url.resolve(location)
            if (next == null || redirects >= MAX_REDIRECTS) {
                throw IOException("Invalid or excessive source redirects")
            }
            val follow = request.newBuilder().url(next)
            if (url.host != next.host || url.port != next.port) {
                follow.removeHeader("Authorization").removeHeader("Proxy-Authorization")
                    .removeHeader("Cookie").removeHeader("Host")
            }
            // The source clients issue only GET and HEAD. Keep method and validators.
            request = follow.build()
            redirects++
        }
    }

    @Throws(IOException::class)
    private fun requireDirectRoute(url: HttpUrl, proxies: Supplier<ProxySelector?>) {
        try {
            val selector = proxies.get() ?: return
            // CONNECT/SOCKS can resolve the origin remotely. Do not override a proxy-first route.
            val routes: List<Proxy>? = selector.select(url.toUri())
            if (Proxy.NO_PROXY != routes?.firstOrNull()) {
                throw IOException("Cannot verify the source destination through this proxy")
            }
        } catch (e: RuntimeException) {
            throw IOException("Cannot determine the proxy policy for this source", e)
        }
    }

    /** Syntactic admission only; a hostname must still pass the client's route DNS check. */
    @JvmStatic
    fun isRemoteUrl(value: String?): Boolean = parseRemoteUrl(value) != null

    internal fun parseRemoteUrl(value: String?): HttpUrl? {
        if (value == null || !value.startsWith("https://", ignoreCase = true)) return null
        return value.toHttpUrlOrNull()?.takeIf(::allowedUrl)
    }

    private fun allowedUrl(url: HttpUrl): Boolean {
        if (!url.isHttps) return false
        val host = url.host
        val name = host.removeSuffix(".")
        if (name.isEmpty() || name == "localhost" || name.endsWith(".localhost") ||
            name == "local" || name.endsWith(".local") ||
            name == "home.arpa" || name.endsWith(".home.arpa")
        ) return false
        // OkHttp can route literals without invoking its Dns. Reject ambiguous numeric forms.
        if (InetAddresses.isInetAddress(host)) return isPublic(InetAddresses.forString(host).address)
        return ':' !in host && !NUMERIC_HOST.matcher(host).matches()
    }

    @JvmStatic
    @JvmName("isPublic")
    internal fun isPublic(address: ByteArray): Boolean {
        if (PUBLIC_SPECIAL.any { it.contains(address) }) return true
        if (address.size == 4) return NON_PUBLIC_V4.none { it.contains(address) }
        if (address.size != 16) return false
        if (NAT64.contains(address)) return isPublic(address.copyOfRange(12, 16))
        return GLOBAL_V6.contains(address) && NON_PUBLIC_V6.none { it.contains(address) }
    }

    private fun prefixes(vararg values: String) = Array(values.size) { Prefix(values[it]) }

    private class Prefix(cidr: String) {
        private val network = InetAddresses.forString(cidr.substringBefore('/')).address
        private val bits = cidr.substringAfter('/').toInt()

        fun contains(address: ByteArray): Boolean {
            if (address.size != network.size) return false
            var i = 0
            while (i * 8 < bits) {
                val mask = 0xff shl maxOf(0, (i + 1) * 8 - bits)
                if (((address[i].toInt() xor network[i].toInt()) and mask) != 0) return false
                i++
            }
            return true
        }
    }
}
