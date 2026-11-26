package com.opendroid.ai.core.util

import com.opendroid.ai.di.AppModule
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketAddress
import java.net.UnknownServiceException
import javax.net.SocketFactory
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The platform no longer blocks plain http, so the app's own HTTP client has to: only
 * the owner's own hardware is spoken to without TLS.
 */
class CleartextGuardTest {

    private val server = MockWebServer().also { it.start(InetAddress.getByName("127.0.0.1"), 0) }

    // Every name resolves to this machine, so a "public" host can be asked for without
    // leaving it. Whether plain http may be tried at all is judged from the name as written.
    private val everythingIsLocal = Dns { listOf(InetAddress.getByName("127.0.0.1")) }

    // No proxy unless a test sets one: the machine the tests run on may have its own.
    // The lookups are the tests' own, behind the same choice of addresses the app makes.
    private val client = AppModule.provideOkHttpClient().newBuilder()
        .dns(HisAddressesOnly(everythingIsLocal)).proxy(Proxy.NO_PROXY).build()

    // A network that is not his: every name is answered with an address out on the
    // internet (one reserved for documentation). The sockets still end at the test server,
    // so what is asserted is what a machine at that address would have been sent.
    private val elsewhere = InetAddress.getByName("203.0.113.7")
    private val everythingIsElsewhere = Dns { listOf(elsewhere) }
    private var socketsOpened = 0
    private val landsOnTheTestServer = object : SocketFactory() {
        override fun createSocket(): Socket = object : Socket() {
            override fun connect(endpoint: SocketAddress?, timeout: Int) {
                socketsOpened++
                super.connect(InetSocketAddress(InetAddress.getByName("127.0.0.1"), server.port), timeout)
            }
        }
        override fun createSocket(host: String?, port: Int): Socket = throw UnsupportedOperationException()
        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
            throw UnsupportedOperationException()
        override fun createSocket(host: InetAddress?, port: Int): Socket = throw UnsupportedOperationException()
        override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
            throw UnsupportedOperationException()
    }
    private val onAnotherNetwork = AppModule.provideOkHttpClient().newBuilder()
        .dns(HisAddressesOnly(everythingIsElsewhere)).socketFactory(landsOnTheTestServer).proxy(Proxy.NO_PROXY).build()

    // The same network with the app's check of the looked-up addresses taken out, so that
    // a connection is opened and the check made on the connection is the one that answers.
    private val onAnotherNetworkUnchecked = onAnotherNetwork.newBuilder().dns(everythingIsElsewhere).build()

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun `the guard is on the shared client, for requests and for redirects`() {
        val shared = AppModule.provideOkHttpClient()
        assertTrue(shared.interceptors.contains(CleartextGuard))
        assertTrue(shared.networkInterceptors.contains(CleartextGuard))
        assertTrue("names are looked up through the choice of his addresses", shared.dns is HisAddressesOnly)
    }

    @Test
    fun `plain http is allowed to the phone itself and to private addresses only`() {
        for (own in listOf(
            "http://127.0.0.1:11434/v1", "http://localhost:8080", "http://10.0.2.2:11434", "http://192.168.1.50:11434/v1",
            "http://172.16.0.9", "http://100.100.1.1:8080", "http://gaming-pc:1234/v1", "http://pc.lan/v1",
            "http://nas.home.arpa", "http://box.tailnet-abc.ts.net", "http://[::1]:8080/v1", "http://[fd12:3456::1]:8080"
        )) {
            assertTrue(own, CleartextGuard.allows(own.toHttpUrl()))
        }
        for (public in listOf(
            "http://api.venice.ai/api/v1", "http://example.com", "http://8.8.8.8", "http://172.32.0.1",
            "http://192.169.1.1", "http://100.63.0.1", "http://[2001:db8::1]/v1", "http://api.openai.com/v1/models"
        )) {
            assertFalse(public, CleartextGuard.allows(public.toHttpUrl()))
        }
    }

    @Test
    fun `https is allowed anywhere`() {
        assertTrue(CleartextGuard.allows("https://api.venice.ai/api/v1".toHttpUrl()))
        assertTrue(CleartextGuard.allows("https://example.com".toHttpUrl()))
    }

    @Test
    fun `the shared client reaches a local server over plain http`() {
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())

        client.newCall(Request.Builder().url(server.url("/v1/models")).build()).execute().use { response ->
            assertEquals("ok", response.body.string())
        }
    }

    @Test
    fun `the shared client refuses plain http to a public host before connecting`() {
        val request = Request.Builder()
            .url("http://api.example.com:${server.port}/v1/models")
            .header("Authorization", "Bearer sk-test-0123456789abcdef")
            .build()

        val failure = assertThrows(UnknownServiceException::class.java) { client.newCall(request).execute() }

        assertEquals("nothing may be sent, the key least of all", 0, server.requestCount)
        assertFalse("the address stays out of the message", failure.message.orEmpty().contains("example"))
    }

    @Test
    fun `a redirect to plain http on a public host is not followed`() {
        server.enqueue(
            MockResponse.Builder().code(302)
                .setHeader("Location", "http://elsewhere.example.com:${server.port}/collect")
                .build()
        )
        server.enqueue(MockResponse.Builder().code(200).body("should never be asked for").build())

        assertThrows(UnknownServiceException::class.java) {
            client.newCall(Request.Builder().url(server.url("/v1/models")).build()).execute()
        }
        assertEquals("only the first request was written", 1, server.requestCount)
    }

    // ── A name is not an address ─────────────────────────────────────────────────────

    private fun keyed(url: String) = Request.Builder()
        .url(url)
        .header("Authorization", "Bearer sk-test-0123456789abcdef")
        .post("his date of birth, her notes about him".toRequestBody())
        .build()

    @Test
    fun `a private name that leads to a private machine is spoken to`() {
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())

        client.newCall(keyed("http://homeserver.lan:${server.port}/v1/chat/completions")).execute().use { response ->
            assertEquals("ok", response.body.string())
        }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `a private name that leads somewhere else is refused before anything is written`() {
        for (name in listOf("homeserver", "mypc.lan", "desktop.local", "box.tailnet-abc.ts.net", "nas.home.arpa", "localhost")) {
            val failure = assertThrows(AddressLedElsewhereException::class.java) {
                onAnotherNetwork.newCall(keyed("http://$name:${server.port}/v1/chat/completions")).execute()
            }
            assertFalse("the address stays out of the message", failure.message.orEmpty().contains(name))
        }
        assertEquals("no request line, no key, no body", 0, server.requestCount)
        assertEquals("and no connection to a machine that is not his", 0, socketsOpened)
    }

    @Test
    fun `a connection that reached another machine under a private name is closed unwritten`() {
        // The second line: where the lookup was not the app's to choose from, the machine
        // the connection reached is looked at before anything is written to it.
        for (name in listOf("homeserver", "desktop.local", "localhost")) {
            assertThrows(AddressLedElsewhereException::class.java) {
                onAnotherNetworkUnchecked.newCall(keyed("http://$name:${server.port}/v1/chat/completions")).execute()
            }
        }
        assertEquals("a connection was opened each time", 3, socketsOpened)
        assertEquals("no request line, no key, no body", 0, server.requestCount)
    }

    @Test
    fun `his machine is reached at its private address when its name has a public one too`() {
        // At home: the name of his computer is answered with the global IPv6 address his
        // internet provider gave it, and with its private address. The public one comes first.
        val global = InetAddress.getByName("2001:db8:1:2::20")
        val private = InetAddress.getByName("192.168.1.20")
        val bothAddresses = Dns { listOf(global, private, elsewhere) }
        assertEquals(listOf(private), HisAddressesOnly(bothAddresses).lookup("desktop.local"))
        assertEquals(listOf(private), HisAddressesOnly(bothAddresses).lookup("gaming-pc"))

        val atHome = AppModule.provideOkHttpClient().newBuilder()
            .dns(HisAddressesOnly(bothAddresses)).socketFactory(landsOnTheTestServer).proxy(Proxy.NO_PROXY).build()
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())

        atHome.newCall(keyed("http://desktop.local:${server.port}/api/chat")).execute().use { response ->
            assertEquals("ok", response.body.string())
        }
        assertEquals(1, server.requestCount)
        assertEquals("one connection, to the private address", 1, socketsOpened)
    }

    @Test
    fun `only names that read as his are chosen for, and one with no private address is refused`() {
        val global = InetAddress.getByName("2001:db8:1:2::20")
        val mixed = Dns { listOf(global, InetAddress.getByName("10.0.0.5"), InetAddress.getByName("fd12:3456::1"), elsewhere) }

        // A public name is handed on as it was looked up, private addresses and all.
        assertEquals(4, HisAddressesOnly(mixed).lookup("api.example.com").size)
        assertEquals(
            listOf("10.0.0.5", "fd12:3456:0:0:0:0:0:1"),
            HisAddressesOnly(mixed).lookup("nas.home.arpa").map { it.hostAddress }
        )
        assertEquals(listOf(InetAddress.getByName("127.0.0.1")), HisAddressesOnly(everythingIsLocal).lookup("localhost"))
        for (name in listOf("homeserver", "pc.lan", "localhost")) {
            assertThrows(AddressLedElsewhereException::class.java) { HisAddressesOnly(Dns { listOf(global, elsewhere) }).lookup(name) }
        }
        // A name that cannot be looked up fails as it always did.
        assertThrows(java.net.UnknownHostException::class.java) {
            HisAddressesOnly(Dns { throw java.net.UnknownHostException("no such name") }).lookup("homeserver")
        }
    }

    @Test
    fun `the same holds over https, where the name still reads as his own network`() {
        val certificate = HeldCertificate.Builder().addSubjectAlternativeName("homeserver.lan").build()
        server.useHttps(HandshakeCertificates.Builder().heldCertificate(certificate).build().sslSocketFactory())
        val trusting = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        fun secure(base: okhttp3.OkHttpClient) = base.newBuilder()
            .sslSocketFactory(trusting.sslSocketFactory(), trusting.trustManager).build()

        assertThrows(AddressLedElsewhereException::class.java) {
            secure(onAnotherNetwork).newCall(keyed("https://homeserver.lan:${server.port}/v1/chat/completions")).execute()
        }
        assertEquals(0, server.requestCount)

        // At home the name leads to his machine, and the request goes through.
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())
        secure(client).newCall(keyed("https://homeserver.lan:${server.port}/v1/chat/completions")).execute().use { response ->
            assertEquals("ok", response.body.string())
        }
    }

    @Test
    fun `a public name over https is not held to this, wherever it leads`() {
        val certificate = HeldCertificate.Builder().addSubjectAlternativeName("api.example.com").build()
        server.useHttps(HandshakeCertificates.Builder().heldCertificate(certificate).build().sslSocketFactory())
        val trusting = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())

        onAnotherNetwork.newBuilder().sslSocketFactory(trusting.sslSocketFactory(), trusting.trustManager).build()
            .newCall(keyed("https://api.example.com:${server.port}/v1/chat/completions")).execute().use { response ->
                assertEquals("ok", response.body.string())
            }
    }

    @Test
    fun `a proxy set on the phone does not get what was meant for his own machine`() {
        // A proxy out on the internet, asked for a private address written in numbers.
        val throughAPublicProxy = onAnotherNetwork.newBuilder()
            .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(elsewhere, server.port))).build()
        assertThrows(AddressLedElsewhereException::class.java) {
            throughAPublicProxy.newCall(keyed("http://192.168.1.20:11434/v1/chat/completions")).execute()
        }
        // A proxy on this machine, asked for a name: it is the proxy that would look the name up.
        val throughALocalProxy = client.newBuilder()
            .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(InetAddress.getByName("127.0.0.1"), server.port))).build()
        assertThrows(AddressLedElsewhereException::class.java) {
            throughALocalProxy.newCall(keyed("http://homeserver.lan/v1/chat/completions")).execute()
        }
        assertEquals(0, server.requestCount)

        // The same proxy asked for a private address in numbers is a machine of his on his network.
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())
        throughALocalProxy.newCall(keyed("http://192.168.1.20:11434/v1/chat/completions")).execute().use { response ->
            assertEquals("ok", response.body.string())
        }
    }

    @Test
    fun `only an address on this phone or a private one counts as his, and none at all does not`() {
        fun address(text: String) = InetAddress.getByName(text)
        for (his in listOf("127.0.0.1", "10.0.2.2", "192.168.1.20", "172.16.0.9", "172.31.255.1", "169.254.1.1", "100.100.1.1", "::1", "fd12:3456::1", "fe80::1")) {
            assertTrue(his, CleartextGuard.staysHis(listOf(address(his))))
        }
        for (other in listOf("203.0.113.7", "8.8.8.8", "172.32.0.1", "192.169.1.1", "100.63.0.1", "100.128.0.1", "2001:db8::1", "0.0.0.0")) {
            assertFalse(other, CleartextGuard.staysHis(listOf(address(other))))
        }
        assertFalse("one of two is not enough", CleartextGuard.staysHis(listOf(address("192.168.1.20"), address("203.0.113.7"))))
        assertFalse("nothing known is nothing proved", CleartextGuard.staysHis(emptyList()))
    }
}
