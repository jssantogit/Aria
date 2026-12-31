package com.music.aria

import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebExchange
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebHost
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebHttpException
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebHttpResponse
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebPolicyTransport
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebToken
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebTokenSource
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderCapabilityPolicy
import com.music.aria.data.providers.ProviderChoice
import com.music.aria.data.providers.ProviderDescriptor
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.data.providers.ProviderReadiness
import com.music.aria.data.providers.RateLimitedProviderTransport
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AppleMusicWebTransportPolicyTest {
    private val provider = BuiltInProviderKeys.APPLE_MUSIC_WEB
    private val search = ProviderCapability.CATALOG_SEARCH
    private val disco = ProviderCapability.EDITORIAL_DISCOGRAPHY

    private fun policy(enabled: Set<ProviderCapability>): ProviderCapabilityPolicy =
        ProviderCapabilityPolicy(
            descriptors = listOf(ProviderDescriptor(
                key = provider, capabilities = setOf(search, disco),
                readiness = ProviderReadiness.READY,
            )),
            choices = enabled.associateWith { capability ->
                listOf(ProviderChoice(provider, enabled = true, order = 0))
            },
        )

    private class FakeToken : AppleMusicWebTokenSource {
        val calls = mutableListOf<Boolean>()
        override suspend fun token(forceRefresh: Boolean): AppleMusicWebToken {
            calls += forceRefresh
            return AppleMusicWebToken(
                value = if (forceRefresh) "refreshed" else "old",
                expiresAtEpochSeconds = 9_000_000_000,
            )
        }
    }

    @Test fun linkedArtistBatchIsAdmittedOnlyForExactBoundedEditorialIds() = runBlocking {
        val gate = ProviderPolicyGate(policy(setOf(search, disco)))
        val token = FakeToken()
        var calls = 0
        val transport = AppleMusicWebPolicyTransport(
            AppleMusicWebExchange { _, path, params, _, _ ->
                calls++
                assertEquals("/v1/catalog/br/artists", path)
                assertEquals(mapOf("ids" to "11,22"), params)
                AppleMusicWebHttpResponse(200, """{"data":[]}""")
            }, token, RateLimitedProviderTransport { gate },
        )
        assertEquals("""{"data":[]}""", transport.get(disco, "/v1/catalog/br/artists", mapOf("ids" to "11,22")))
        val invalid = listOf(emptyMap(), mapOf("ids" to "11,11"), mapOf("ids" to "0"),
            mapOf("ids" to (1..13).joinToString(",")), mapOf("ids" to "11", "include" to "library"))
        for (params in invalid) {
            try {
                transport.get(disco, "/v1/catalog/br/artists", params)
                fail("Invalid batch must not dispatch")
            } catch (_: IllegalArgumentException) { }
        }
        try {
            transport.get(search, "/v1/catalog/br/artists", mapOf("ids" to "11,22"))
            fail("Search cannot dispatch editorial batch")
        } catch (_: IllegalArgumentException) { }
        assertEquals(1, calls)
        assertEquals(listOf(false), token.calls)
    }

    @Test fun linkedSongBatchRequiresExactMetadataParameters() = runBlocking {
        val gate = ProviderPolicyGate(policy(setOf(search, disco)))
        val token = FakeToken()
        var calls = 0
        val transport = AppleMusicWebPolicyTransport(
            AppleMusicWebExchange { _, path, _, _, _ ->
                calls++
                assertEquals("/v1/catalog/br/songs",path)
                AppleMusicWebHttpResponse(200,"""{"data":[]}""")
            },token,RateLimitedProviderTransport { gate })
        transport.get(disco,"/v1/catalog/br/songs",mapOf("ids" to "11,22","include" to "artists"))
        transport.get(disco,"/v1/catalog/br/songs",mapOf("filter[isrc]" to "USAAA1234567","include" to "artists","limit" to "25"))
        for (p in listOf(emptyMap(),mapOf("ids" to "11,11","include" to "artists"),
            mapOf("filter[isrc]" to "bad","include" to "artists","limit" to "25"),
            mapOf("ids" to "11","include" to "library"),
            mapOf("ids" to "11","include" to "artists","filter[isrc]" to "USAAA1234567"))) {
            try { transport.get(disco,"/v1/catalog/br/songs",p);fail("Invalid batch dispatched") }
            catch (_:IllegalArgumentException) { }
        }
        assertEquals(2,calls)
    }

    @Test fun deniedSearchNeverAttemptsTokenOrNetwork() = runBlocking {
        val gate = ProviderPolicyGate(policy(emptySet()))
        val token = FakeToken()
        var calls = 0
        val fake = AppleMusicWebExchange { _, _, _, _, _ ->
            calls++
            AppleMusicWebHttpResponse(200, "{}")
        }
        val transport = AppleMusicWebPolicyTransport(fake, token,
            RateLimitedProviderTransport { gate })
        try {
            transport.get(search, "/v1/catalog/br/search", mapOf("term" to "Jazz"))
            fail("Disabled capability must reject request")
        } catch (_: Exception) {
            assertEquals(0, calls)
            assertTrue(token.calls.isEmpty())
        }
    }

    @Test fun permittedSearchCanRunButSameProviderDiscographyRemainsDisabled() = runBlocking {
        val gate = ProviderPolicyGate(policy(setOf(search)))
        val token = FakeToken()
        val calls = mutableListOf<Pair<AppleMusicWebHost, String>>()
        val fake = AppleMusicWebExchange { host, path, _, _, _ ->
            calls += host to path
            AppleMusicWebHttpResponse(200, """{"results":{}}""")
        }
        val transport = AppleMusicWebPolicyTransport(fake, token,
            RateLimitedProviderTransport { gate })
        assertEquals("""{"results":{}}""", transport.get(
            search, "/v1/catalog/br/search", mapOf("term" to "Jazz"),
        ))
        assertEquals(AppleMusicWebHost.API, calls.single().first)
        try {
            transport.get(disco, "/v1/catalog/br/artists/31", emptyMap())
            fail("Discography is independently disabled")
        } catch (_: Exception) {
            assertEquals(1, calls.size)
        }
    }

    @Test fun unauthorizedJwtRefreshesExactlyOnceWithinAuthorizedRequest() = runBlocking {
        val gate = ProviderPolicyGate(policy(setOf(search)))
        val token = FakeToken()
        val headersSeen = mutableListOf<String?>()
        val fake = AppleMusicWebExchange { _, _, _, headers, _ ->
            headersSeen += headers["Authorization"]
            if (headersSeen.size == 1) AppleMusicWebHttpResponse(401, "")
            else AppleMusicWebHttpResponse(200, """{"data":[]}""")
        }
        val transport = AppleMusicWebPolicyTransport(fake, token,
            RateLimitedProviderTransport { gate })
        assertEquals("""{"data":[]}""", transport.get(search,
            "/v1/catalog/br/search", mapOf("term" to "Jazz")))
        assertEquals(listOf(false, true), token.calls)
        assertEquals(listOf("Bearer old", "Bearer refreshed"), headersSeen)
    }

    @Test fun forbiddenAndRateLimitedResponsesNeverRetryOrDiscloseBody() = runBlocking {
        for (status in listOf(403, 429)) {
            val gate = ProviderPolicyGate(policy(setOf(search)))
            val token = FakeToken()
            var requests = 0
            val transport = AppleMusicWebPolicyTransport(
                AppleMusicWebExchange { _, _, _, _, _ ->
                    requests++
                    AppleMusicWebHttpResponse(status, "secret upstream body")
                },
                token, RateLimitedProviderTransport { gate },
            )
            try {
                transport.get(search, "/v1/catalog/br/search", emptyMap())
                fail("HTTP $status must fail closed")
            } catch (exc: AppleMusicWebHttpException) {
                assertEquals(status, exc.status)
                assertFalse(exc.toString().contains("secret"))
                assertEquals(1, requests)
                assertEquals(listOf(false), token.calls)
            }
        }
    }

    @Test fun rejectsNonCatalogHostsAndPathTraversalBeforeTransport() = runBlocking {
        val gate = ProviderPolicyGate(policy(setOf(search)))
        val token = FakeToken()
        var requests = 0
        val transport = AppleMusicWebPolicyTransport(
            AppleMusicWebExchange { _, _, _, _, _ ->
                requests++
                AppleMusicWebHttpResponse(200, "{}")
            },
            token, RateLimitedProviderTransport { gate },
        )
        for (path in listOf(
            "https://evil.example/v1/catalog/br/search",
            "/v1/catalog/br/../../me", "/v1/catalog/br/search?token=leak",
        )) {
            try {
                transport.get(search, path, emptyMap())
                fail("Unsafe URL must not be dispatched")
            } catch (_: IllegalArgumentException) { }
        }
        assertEquals(0, requests)
        assertTrue(token.calls.isEmpty())
    }
}
