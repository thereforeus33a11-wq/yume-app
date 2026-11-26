package com.opendroid.ai.core.llm

import com.opendroid.ai.core.llm.RouteClassifier.HostKind
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.RoutePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoutePrivacyTest {

    private val custom = "Custom OpenAI Compatible"

    @Test
    fun `loopback addresses are this phone`() {
        for (endpoint in listOf(
            "http://127.0.0.1:8080/v1", "http://localhost:11434", "127.0.0.1:1234", "http://[::1]:8080/v1",
            "http://127.9.9.9", "https://LOCALHOST/v1"
        )) {
            assertEquals(endpoint, HostKind.LOOPBACK, RouteClassifier.hostKind(endpoint))
        }
    }

    @Test
    fun `private ranges and private names are his own network`() {
        for (endpoint in listOf(
            "http://192.168.1.20:11434", "http://10.0.0.5/v1", "http://172.16.4.4:8000", "http://172.31.255.1",
            "http://100.101.102.103:11434", "http://169.254.1.1", "http://desktop.local:11434",
            "http://pc.lan/v1", "http://gaming-pc:1234/v1", "https://box.tailnet-abc.ts.net/v1",
            "http://[fd12:3456::1]:8080", "http://[fe80::1]:8080", "http://nas.home.arpa"
        )) {
            assertEquals(endpoint, HostKind.PRIVATE, RouteClassifier.hostKind(endpoint))
        }
    }

    @Test
    fun `everything else is public, and doubt counts as public`() {
        for (endpoint in listOf(
            "https://api.venice.ai/api/v1", "https://example.com", "http://172.32.0.1", "http://192.169.1.1",
            "http://100.63.0.1", "http://100.128.0.1", "http://8.8.8.8", "", "   ", "http://",
            "http://999.1.1.1", "http://1.2.3", "http://10.0.0.5.evil.com/v1", "https://localhost.evil.com",
            "http://[2001:db8::1]", "http://192.168.1.1.nip.io"
        )) {
            assertEquals(endpoint, HostKind.PUBLIC, RouteClassifier.hostKind(endpoint))
        }
    }

    @Test
    fun `an address a connection reached is sorted the way the same address is when written out`() {
        for (literal in listOf(
            "127.0.0.1", "127.9.9.9", "10.0.0.5", "172.16.4.4", "172.31.255.1", "172.32.0.1", "192.168.1.20", "192.169.1.1",
            "169.254.1.1", "100.64.0.1", "100.101.102.103", "100.63.0.1", "100.128.0.1", "8.8.8.8", "203.0.113.7",
            "::1", "fd12:3456::1", "fc00::1", "fe80::1", "febf::1", "fec0::1", "2001:db8::1"
        )) {
            val written = if (':' in literal) "http://[$literal]:8080" else "http://$literal:8080"
            assertEquals(literal, RouteClassifier.hostKind(written), RouteClassifier.addressKind(java.net.InetAddress.getByName(literal)))
        }
        // An IPv4 address wrapped in an IPv6 one is the IPv4 address.
        assertEquals(HostKind.PRIVATE, RouteClassifier.addressKind(java.net.InetAddress.getByName("::ffff:192.168.1.20")))
        assertEquals(HostKind.PUBLIC, RouteClassifier.addressKind(java.net.InetAddress.getByName("::ffff:8.8.8.8")))
    }

    @Test
    fun `the on-device providers are on the phone whatever else is set`() {
        assertEquals(RoutePrivacy.ON_DEVICE, RouteClassifier.classify("On-Device AI", "gemma-4-on-device", ""))
        assertEquals(RoutePrivacy.ON_DEVICE, RouteClassifier.classify("Gemma 4 (On-device)", "x", "https://example.com"))
        assertEquals(RoutePrivacy.ON_DEVICE, RouteClassifier.classify("LiteRT-LM (On-device)", "x", ""))
        assertEquals(RoutePrivacy.HOSTED, RouteClassifier.classify("Google Gemini", "gemini-2.5-flash", ""))
        // No model id makes a hosted provider one on the phone: nothing runs under this one.
        assertEquals(RoutePrivacy.HOSTED, RouteClassifier.classify("Google Gemini", "gemini-nano", ""))
        assertEquals(RoutePrivacy.HOSTED, RouteClassifier.classify("Google Gemini", " gemini-nano ", "http://127.0.0.1"))
    }

    @Test
    fun `an endpoint he typed decides for the providers that take one`() {
        assertEquals(RoutePrivacy.ON_DEVICE, RouteClassifier.classify("Ollama", "llama3", "http://127.0.0.1:11434"))
        assertEquals(RoutePrivacy.OWN_NETWORK, RouteClassifier.classify("Ollama", "llama3", "http://192.168.1.20:11434"))
        assertEquals(RoutePrivacy.HOSTED, RouteClassifier.classify("Ollama", "llama3", "https://ollama.example.com"))
        assertEquals(RoutePrivacy.OWN_NETWORK, RouteClassifier.classify(custom, "any", "http://10.0.0.2:8080/v1"))
        assertEquals(RoutePrivacy.HOSTED, RouteClassifier.classify(custom, "any", "https://api.venice.ai/api/v1"))
        // A provider with a fixed address is hosted even if a private-looking endpoint is stored for it.
        assertEquals(RoutePrivacy.HOSTED, RouteClassifier.classify("OpenAI", "gpt-4o", "http://127.0.0.1"))
    }

    @Test
    fun `only an encrypted model on the compatible provider at the one known host counts as encrypted`() {
        val venice = "https://api.venice.ai/api/v1"
        assertEquals(RoutePrivacy.ENCRYPTED, RouteClassifier.classify(custom, "e2ee-gemma-4-26b-a4b-uncensored-p", venice))
        assertEquals(RoutePrivacy.ENCRYPTED, RouteClassifier.classify(custom, " E2EE-model ", venice))
        assertEquals(RoutePrivacy.HOSTED, RouteClassifier.classify(custom, "venice-uncensored-1-2", venice))
        assertEquals(RoutePrivacy.HOSTED, RouteClassifier.classify(custom, "not-e2ee-model", venice))
        // The other providers send plain bodies whatever the model is called.
        assertEquals(RoutePrivacy.HOSTED, RouteClassifier.classify("OpenRouter", "e2ee-anything", ""))
        assertEquals(RoutePrivacy.HOSTED, RouteClassifier.classify("OpenAI", "e2ee-anything", ""))
        // The provider refuses the exchange with any other host, so the label must not promise it.
        assertEquals(RoutePrivacy.HOSTED, RouteClassifier.classify(custom, "e2ee-model", "https://example.com/v1"))
        assertEquals(RoutePrivacy.HOSTED, RouteClassifier.classify(custom, "e2ee-model", "https://api.venice.ai.evil.com/v1"))
        assertEquals(RoutePrivacy.HOSTED, RouteClassifier.classify(custom, "e2ee-model", "http://api.venice.ai/api/v1"))
    }

    @Test
    fun `a relay on his own machine to a company's models is hosted`() {
        assertEquals(RoutePrivacy.HOSTED, RouteClassifier.classify("Copilot API", "gpt-4o", "http://127.0.0.1:4141"))
        assertEquals(RoutePrivacy.HOSTED, RouteClassifier.classify("Copilot API", "gpt-4o", "http://192.168.1.20:4141"))
        assertEquals(RoutePrivacy.HOSTED, RouteClassifier.classify("Ollama", "gpt-oss:120b-cloud", "http://127.0.0.1:11434"))
        assertEquals(RoutePrivacy.HOSTED, RouteClassifier.classify("Ollama", "qwen3-coder:cloud", "http://192.168.1.20:11434"))
        assertEquals(RoutePrivacy.ON_DEVICE, RouteClassifier.classify("Ollama", "cloudy-model:12b", "http://127.0.0.1:11434"))
    }

    @Test
    fun `a model Ollama relays to its own servers is hosted through the compatible provider too`() {
        // Ollama's /v1 address serves the same models, the relayed ones included.
        for (model in listOf("gpt-oss:120b-cloud", "qwen3-coder:cloud", " GLM-4.6:CLOUD ")) {
            for (endpoint in listOf("http://192.168.1.20:11434/v1", "http://127.0.0.1:11434/v1", "http://desktop.local:11434/v1")) {
                assertEquals("$model at $endpoint", RoutePrivacy.HOSTED, RouteClassifier.classify(custom, model, endpoint))
            }
        }
        // A model that runs on that machine stays his, whatever else its name holds.
        assertEquals(RoutePrivacy.OWN_NETWORK, RouteClassifier.classify(custom, "cloudy-model:12b", "http://192.168.1.20:11434/v1"))
        assertEquals(RoutePrivacy.OWN_NETWORK, RouteClassifier.classify(custom, "qwen3:14b", "http://192.168.1.20:11434/v1"))

        // So under the default policy nothing of his is handed to that relay, and nothing is
        // counted as private for it.
        val relayed = LLMConfig(
            activeProvider = custom,
            selectedModels = mapOf(custom to "gpt-oss:120b-cloud"),
            customEndpoints = mapOf(custom to "http://192.168.1.20:11434/v1")
        )
        assertEquals(RoutePrivacy.HOSTED, RouteClassifier.mainRoute(relayed))
        assertFalse(relayed.routePolicy.allows(RouteClassifier.mainRoute(relayed)))
        assertTrue(relayed.holdsBackDetails(RouteClassifier.mainRoute(relayed)))
    }

    @Test
    fun `her route follows her own provider and model, else the main one`() {
        val base = LLMConfig(
            activeProvider = custom,
            selectedModels = mapOf(custom to "deepseek-plain"),
            customEndpoints = mapOf(custom to "https://api.venice.ai/api/v1")
        )
        assertEquals(RoutePrivacy.HOSTED, RouteClassifier.mainRoute(base))
        assertEquals(RoutePrivacy.HOSTED, RouteClassifier.personaRoute(base))

        val encryptedReplies = base.copy(personaChatModel = "e2ee-gemma-4-26b-a4b-uncensored-p")
        assertEquals(RoutePrivacy.HOSTED, RouteClassifier.mainRoute(encryptedReplies))
        assertEquals(RoutePrivacy.ENCRYPTED, RouteClassifier.personaRoute(encryptedReplies))

        val localReplies = base.copy(personaChatProvider = "Ollama", ollamaUrl = "http://192.168.1.20:11434")
        assertEquals(RoutePrivacy.OWN_NETWORK, RouteClassifier.personaRoute(localReplies))

        val unknownProvider = base.copy(personaChatProvider = "Some Removed Provider")
        assertEquals(RoutePrivacy.HOSTED, RouteClassifier.personaRoute(unknownProvider))
    }

    @Test
    fun `private means everything but plain hosted`() {
        assertTrue(RoutePrivacy.ON_DEVICE.isPrivate)
        assertTrue(RoutePrivacy.OWN_NETWORK.isPrivate)
        assertTrue(RoutePrivacy.ENCRYPTED.isPrivate)
        assertFalse(RoutePrivacy.HOSTED.isPrivate)
    }

    @Test
    fun `each policy allows its routes and nothing less private`() {
        val allowed = mapOf(
            RoutePolicy.OWN_HARDWARE to setOf(RoutePrivacy.ON_DEVICE, RoutePrivacy.OWN_NETWORK),
            // Venice's Private tier, trusted for her, at his order: a route only a trusted call is judged to take.
            RoutePolicy.ENCRYPTED to setOf(RoutePrivacy.ON_DEVICE, RoutePrivacy.OWN_NETWORK, RoutePrivacy.ENCRYPTED, RoutePrivacy.PRIVATE_TIER),
            RoutePolicy.ANY to RoutePrivacy.entries.toSet()
        )
        for ((policy, routes) in allowed) {
            for (route in RoutePrivacy.entries) {
                assertEquals("$policy / $route", route in routes, policy.allows(route))
            }
        }
    }

    @Test
    fun `the routes are ordered from the most private to the least`() {
        val order = listOf(RoutePrivacy.ON_DEVICE, RoutePrivacy.OWN_NETWORK, RoutePrivacy.ENCRYPTED, RoutePrivacy.PRIVATE_TIER, RoutePrivacy.HOSTED)
        assertEquals(order, RoutePrivacy.entries.toList())
        for ((i, route) in order.withIndex()) {
            for ((j, other) in order.withIndex()) {
                assertEquals("$route / $other", i <= j, route.isAtLeastAsPrivateAs(other))
            }
        }
    }

    @Test
    fun `http, and no scheme at all, is cleartext`() {
        for (endpoint in listOf(
            "http://192.168.1.20:11434", "HTTP://example.com/v1", "192.168.1.20:11434", "example.com/v1",
            "  http://localhost:8080  "
        )) {
            assertTrue(endpoint, RouteClassifier.isCleartext(endpoint))
        }
        for (endpoint in listOf("https://api.venice.ai/api/v1", "HTTPS://example.com", "", "   ")) {
            assertFalse(endpoint, RouteClassifier.isCleartext(endpoint))
        }
    }

    @Test
    fun `cleartext stays his only on this phone or his own network`() {
        for (endpoint in listOf(
            "http://127.0.0.1:8080/v1", "http://localhost:11434", "192.168.1.20:11434", "http://desktop.local:11434",
            "http://100.101.102.103:11434", "gaming-pc:1234"
        )) {
            assertTrue(endpoint, RouteClassifier.cleartextStaysHis(endpoint))
        }
        for (endpoint in listOf(
            "http://api.venice.ai/api/v1", "example.com/v1", "http://8.8.8.8", "http://192.168.1.1.nip.io",
            // Text OkHttp and this check could read differently is taken for a public host.
            "http://192.168.1.20 .example.com", "http://192.168.1.20@example.com/v1"
        )) {
            assertFalse(endpoint, RouteClassifier.cleartextStaysHis(endpoint))
        }
    }

    @Test
    fun `details are held back only on a plain hosted route with private mode on`() {
        val on = LLMConfig(privateMode = true)
        val off = LLMConfig(privateMode = false)
        assertTrue(on.holdsBackDetails(RoutePrivacy.HOSTED))
        assertFalse(off.holdsBackDetails(RoutePrivacy.HOSTED))
        for (route in listOf(RoutePrivacy.ON_DEVICE, RoutePrivacy.OWN_NETWORK, RoutePrivacy.ENCRYPTED)) {
            assertFalse(on.holdsBackDetails(route))
        }
    }

    @Test
    fun `a key is sent only to the host it was typed for`() {
        val venice = "https://api.venice.ai/api/v1"
        val typedAtVenice = LLMConfig(
            activeProvider = custom,
            apiKeys = mapOf(custom to "venice-key"),
            customEndpoints = mapOf(custom to venice)
        ).let { it.withKeyHost(custom, "venice-key", it.keyHostNow(custom)) }
        assertEquals(mapOf(custom to "api.venice.ai"), typedAtVenice.apiKeyHosts)

        // The same host, however the address is written.
        for (same in listOf(venice, " https://API.VENICE.AI/api/v1/ ", "https://api.venice.ai/other/path")) {
            assertEquals(same, "venice-key", typedAtVenice.apiKeyFor(custom, same))
        }
        // Pointed at his own machine, or at another service: that one gets no key.
        for (other in listOf(
            "http://192.168.1.20:8080/v1", "http://127.0.0.1:8080/v1", "https://openrouter.ai/api/v1",
            "https://venice.ai/api/v1", "https://api.venice.ai.example.com/v1", ""
        )) {
            assertEquals(other, "", typedAtVenice.apiKeyFor(custom, other))
        }

        // A key saved before the host was recorded goes where the provider points, as it always did.
        val unrecorded = typedAtVenice.copy(apiKeyHosts = emptyMap())
        assertEquals("venice-key", unrecorded.apiKeyFor(custom, "http://192.168.1.20:8080/v1"))
        // A provider with a fixed address has no host to record, and its key is its key.
        val fixed = LLMConfig(apiKeys = mapOf("OpenAI" to "k"), customEndpoints = mapOf("OpenAI" to "http://127.0.0.1"))
        assertEquals("", fixed.keyHostNow("OpenAI"))
        assertEquals(emptyMap<String, String>(), fixed.withKeyHost("OpenAI", "k", fixed.keyHostNow("OpenAI")).apiKeyHosts)
        assertEquals("k", fixed.apiKeyFor("OpenAI", ""))
        // The other two typed addresses are held to the same.
        val ollama = LLMConfig(apiKeys = mapOf("Ollama" to "o"), ollamaUrl = "http://192.168.1.20:11434")
            .let { it.withKeyHost("Ollama", "o", it.keyHostNow("Ollama")) }
        assertEquals("o", ollama.apiKeyFor("Ollama", "192.168.1.20:11434"))
        assertEquals("", ollama.apiKeyFor("Ollama", "https://ollama.example.com"))
        // Clearing the key clears what was noted for it; typing it again notes the new host.
        assertEquals(emptyMap<String, String>(), typedAtVenice.withKeyHost(custom, "", "api.venice.ai").apiKeyHosts)
        val moved = typedAtVenice.copy(customEndpoints = mapOf(custom to "http://192.168.1.20:8080/v1"))
        val retyped = moved.withKeyHost(custom, "local-key", moved.keyHostNow(custom))
        assertEquals(mapOf(custom to "192.168.1.20"), retyped.apiKeyHosts)
    }

    @Test
    fun `a key that is tied to no host yet is tied to the first host that answers it`() {
        val venice = "https://api.venice.ai/api/v1"
        // Typed while the provider had no address: there was no host to note for it.
        val keyFirst = LLMConfig(activeProvider = custom, apiKeys = mapOf(custom to "venice-key"))
            .let { it.withKeyHost(custom, "venice-key", it.keyHostNow(custom)) }
        assertEquals(emptyMap<String, String>(), keyFirst.apiKeyHosts)
        assertTrue(keyFirst.keyIsUntied(custom))
        // Then the address. The key goes there, and the host that answers is noted as its own.
        val addressed = keyFirst.copy(customEndpoints = mapOf(custom to venice))
        assertEquals("venice-key", addressed.apiKeyFor(custom, venice))
        val tied = addressed.withKeyTiedTo(custom, venice, "venice-key")
        assertEquals(mapOf(custom to "api.venice.ai"), tied.apiKeyHosts)
        assertFalse(tied.keyIsUntied(custom))
        // Pointed at another machine afterwards, that machine gets no key.
        assertEquals("", tied.apiKeyFor(custom, "http://192.168.1.20:8080/v1"))
        assertEquals("venice-key", tied.apiKeyFor(custom, venice))

        // A key saved before hosts were noted is tied the same way, the first time it is answered.
        val fromBefore = LLMConfig(apiKeys = mapOf("Ollama" to "o"), ollamaUrl = "http://192.168.1.20:11434")
        assertTrue(fromBefore.keyIsUntied("Ollama"))
        assertEquals(mapOf("Ollama" to "192.168.1.20"), fromBefore.withKeyTiedTo("Ollama", "192.168.1.20:11434", "o").apiKeyHosts)

        // Nothing is tied that should not be: a key that has a host, a key he has typed
        // since, an address without a host, a provider with a fixed address, no key at all.
        assertEquals(tied, tied.withKeyTiedTo(custom, "http://192.168.1.20:8080/v1", "venice-key"))
        assertEquals(addressed, addressed.withKeyTiedTo(custom, venice, "an-older-key"))
        assertEquals(addressed, addressed.withKeyTiedTo(custom, "", "venice-key"))
        val fixed = LLMConfig(apiKeys = mapOf("OpenAI" to "k"))
        assertFalse(fixed.keyIsUntied("OpenAI"))
        assertEquals(fixed, fixed.withKeyTiedTo("OpenAI", "https://api.openai.com/v1", "k"))
        assertFalse(LLMConfig(customEndpoints = mapOf(custom to venice)).keyIsUntied(custom))
    }

    @Test
    fun `the small print is shown for the one label that rests on trust, and says what is checked`() {
        for (route in RoutePrivacy.values()) {
            // The two labels that rest on trust: his own network, and Venice's word about its Private tier.
            if (route == RoutePrivacy.OWN_NETWORK || route == RoutePrivacy.PRIVATE_TIER) continue
            assertEquals(route.name, null, route.smallPrint)
        }
        val smallPrint = RoutePrivacy.OWN_NETWORK.smallPrint.orEmpty()
        assertTrue(smallPrint, smallPrint.contains(RoutePrivacy.OWN_NETWORK.label, ignoreCase = true))
        // What is checked: the address of the machine that was reached. Not whose it is.
        assertTrue(smallPrint, smallPrint.contains("only where the machine it reaches is at a private address"))
        assertTrue(smallPrint, smallPrint.contains("cannot tell whose machine"))
        // It is the private ranges and names that give this route, and only those.
        for (own in listOf("http://192.168.1.20:11434", "http://homeserver/v1", "https://pc.lan/v1")) {
            assertEquals(own, RoutePrivacy.OWN_NETWORK, RouteClassifier.classify("Ollama", "llama3", own))
        }
    }

    @Test
    fun `a name typed for his own machine is said to be a name, and an Ollama port on the compatible provider to be one`() {
        // A name that reads as his: the route is judged his, and the note says on what.
        for (name in listOf("http://homeserver/v1", "http://desktop.local:8080/v1", "https://pc.lan/v1", "gaming-pc:1234", "http://box.tailnet-abc.ts.net")) {
            for (provider in listOf("Ollama", custom)) {
                val note = RouteClassifier.addressNote(provider, name).orEmpty()
                assertTrue("$provider $name: $note", note.contains("is a name"))
                assertTrue(note, note.contains("only when it leads to a private address"))
                assertEquals(name, RoutePrivacy.OWN_NETWORK, RouteClassifier.classify(provider, "some-model", name))
            }
        }
        assertTrue(RouteClassifier.addressNote("Ollama", "http://homeserver:11434").orEmpty().startsWith("\"homeserver\" is a name"))
        // An address in numbers, this phone, a public host and no address at all say nothing of the kind.
        for (other in listOf(
            "http://192.168.1.20:8080/v1", "http://127.0.0.1:8080/v1", "http://localhost:8080/v1", "http://[fd12:3456::1]:8080",
            "https://api.venice.ai/api/v1", "https://example.com/v1", "", "   ", "not a url at all"
        )) {
            for (provider in listOf("Ollama", custom)) {
                assertFalse("$provider $other", RouteClassifier.addressNote(provider, other).orEmpty().contains("is a name"))
            }
        }

        // The compatible provider at an Ollama server's port: the context cannot be asked for there.
        for (ollama in listOf("http://192.168.1.20:11434/v1", "http://127.0.0.1:11434/v1", "localhost:11434/v1", "http://desktop.local:11434/v1")) {
            val note = RouteClassifier.addressNote(custom, ollama).orEmpty()
            assertTrue("$ollama: $note", note.contains("the port of an Ollama server"))
            assertTrue(note, note.contains("num_ctx"))
            // The Ollama provider asks for the context itself, and is told nothing of this.
            assertFalse(ollama, RouteClassifier.addressNote("Ollama", ollama).orEmpty().contains("num_ctx"))
        }
        assertEquals(null, RouteClassifier.addressNote(custom, "http://192.168.1.20:8080/v1"))
        assertEquals(null, RouteClassifier.addressNote(custom, "https://api.venice.ai/api/v1"))
        // A provider whose address is not his to type has no such field.
        assertEquals(null, RouteClassifier.addressNote("OpenAI", "http://homeserver:11434/v1"))
        assertEquals(null, RouteClassifier.addressNote("Copilot API", "http://homeserver:11434/v1"))
    }

    @Test
    fun `what the key list says of a key is what is done with it`() {
        val venice = "https://api.venice.ai/api/v1"
        val own = "http://192.168.1.20:8080/v1"
        val untied = LLMConfig(apiKeys = mapOf(custom to "k"), customEndpoints = mapOf(custom to venice))
        val tied = untied.copy(apiKeyHosts = mapOf(custom to "api.venice.ai"))
        val moved = tied.copy(customEndpoints = mapOf(custom to own))
        val unaddressed = tied.copy(customEndpoints = emptyMap())

        // Not tied yet: it does go to the address that is set, and the sentence says so.
        val untiedNote = untied.keyHostNote(custom).orEmpty()
        assertTrue(untiedNote, untiedNote.contains("not tied to an address yet"))
        assertTrue(untiedNote, untiedNote.contains("goes to the address set for $custom"))
        assertEquals("k", untied.apiKeyFor(custom, venice))
        assertEquals("k", untied.apiKeyFor(custom, own))

        // Tied, and the provider points there: sent, to that host only.
        assertEquals("This key is sent to api.venice.ai only.", tied.keyHostNote(custom))
        assertEquals("k", tied.apiKeyFor(custom, venice))

        // Tied, and the provider points elsewhere or nowhere: not sent, and the host is named.
        val movedNote = moved.keyHostNote(custom).orEmpty()
        assertTrue(movedNote, movedNote.startsWith("This key belongs to api.venice.ai and is sent there only."))
        assertTrue(movedNote, movedNote.contains("nothing sent to that one carries this key"))
        assertEquals("", moved.apiKeyFor(custom, own))
        val unaddressedNote = unaddressed.keyHostNote(custom).orEmpty()
        assertTrue(unaddressedNote, unaddressedNote.contains("has no address set now"))
        assertEquals("", unaddressed.apiKeyFor(custom, ""))

        // No key, or a provider with a fixed address: nothing to say.
        assertEquals(null, LLMConfig(customEndpoints = mapOf(custom to venice)).keyHostNote(custom))
        assertEquals(null, LLMConfig(apiKeys = mapOf("OpenAI" to "k")).keyHostNote("OpenAI"))
        // The key itself is never part of what is shown.
        for (note in listOf(untiedNote, movedNote, unaddressedNote)) assertFalse(note, note.contains("\"k\""))
    }
}
