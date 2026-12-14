package com.music.aria

import com.music.aria.data.catalog.metadata.metadataEndpointLabel
import com.music.aria.data.catalog.metadata.metadataHttpStatusLabel
import com.music.aria.data.catalog.metadata.metadataHttpOutcome
import com.music.aria.data.catalog.metadata.metadataTransportFailure
import com.music.aria.data.catalog.metadata.MusicBrainzBoundedResponseException
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebHost
import com.music.aria.data.catalog.provider.applemusicweb.appleMusicWebHttpEndpoint
import org.junit.Assert.assertEquals
import org.junit.Test

class MetadataNetworkDiagnosticsTest {
    @Test fun transportFailuresDistinguishDnsTimeoutAndInternalErrorsWithoutMessages() {
        assertEquals("dns_failure", metadataTransportFailure(java.net.UnknownHostException("private")))
        assertEquals("timeout", metadataTransportFailure(java.net.SocketTimeoutException("private")))
        assertEquals("connect_failure", metadataTransportFailure(java.net.ConnectException("private")))
        assertEquals("bounded_response_rejected", metadataTransportFailure(MusicBrainzBoundedResponseException("private")))
        assertEquals("internal_failure", metadataTransportFailure(IllegalStateException("private")))
    }

    @Test fun amsEndpointFamilyNeverContainsIdentityOrCredentials() {
        assertEquals("artist_collection", appleMusicWebHttpEndpoint(AppleMusicWebHost.API, "/v1/catalog/us/artists/123/albums"))
        assertEquals("room", appleMusicWebHttpEndpoint(AppleMusicWebHost.API, "/v1/editorial/us/rooms/secret"))
        assertEquals("token_bundle", appleMusicWebHttpEndpoint(AppleMusicWebHost.MUSIC, "/assets/secret.js"))
        assertEquals("other", appleMusicWebHttpEndpoint(AppleMusicWebHost.API, "/v1/catalog/us/secret"))
    }

    @Test fun endpointLabelsNeverExposeUserQueriesOrRecordingIds() {
        assertEquals("recording", metadataEndpointLabel("recording/725ac47a-74c8-4f48-8294-9ab980cf5f92"))
        assertEquals("artist", metadataEndpointLabel("artist/UUID?query=personal"))
        assertEquals("release_group", metadataEndpointLabel("release-group/secret"))
        assertEquals("other", metadataEndpointLabel("sensitive-user-input"))
        assertEquals("other", metadataEndpointLabel(""))
    }

    @Test fun outcomesAreBoundedNonIdentifyingCategories() {
        assertEquals("ok", metadataHttpOutcome(200))
        assertEquals("empty", metadataHttpOutcome(204))
        assertEquals("rate_limited", metadataHttpOutcome(429))
        assertEquals("not_found", metadataHttpOutcome(404))
        assertEquals("server_error", metadataHttpOutcome(503))
        assertEquals("request_error", metadataHttpOutcome(400))
        assertEquals("network_error", metadataHttpOutcome(null))
    }
    @Test fun httpCodesRevealActionablePublicApiFailuresWithoutUrls() {
        assertEquals("400", metadataHttpStatusLabel(400))
        assertEquals("401", metadataHttpStatusLabel(401))
        assertEquals("403", metadataHttpStatusLabel(403))
        assertEquals("429", metadataHttpStatusLabel(429))
        assertEquals("503", metadataHttpStatusLabel(503))
        assertEquals("unknown", metadataHttpStatusLabel(null))
        assertEquals("unknown", metadataHttpStatusLabel(0))
        assertEquals("unknown", metadataHttpStatusLabel(999))
    }
}
