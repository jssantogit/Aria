package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.BuiltInProviderDescriptors
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderCapabilityPolicy
import com.music.aria.data.providers.ProviderChoice
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.data.providers.ProviderReadiness
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AppleAlbumEditionReconciliationServiceTest {
    private val releaseId = "541adf5a-48d4-4f7b-a7bb-afd3cea5af27"
    private val groupId = "529f87a1-1081-48a4-8ee1-3c08de229858"
    private val trackId = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
    private val recordingId = "e614e432-ca77-41c1-82c1-4e3a24ebbb0c"

    private fun apple(title: String = "SUPER REAL ME",
        upc: String? = "8801234567890", trackCount: Int = 1,
    ): ItunesEditorialRelease = ItunesEditorialCatalog.assemble("br", listOf(
        ItunesCatalogItem(
            type = ItunesCatalogItemType.ALBUM, id = 101, storefront = "br",
            title = title, artistName = "ILLIT", artistId = 99, collectionId = 101,
            storeUrl = null, releaseDate = "2024-03-25", genre = "K-Pop",
            durationMs = null, trackNumber = null, discNumber = null,
            artworkUrl = "https://is1-ssl.mzstatic.com/apple.jpg",
            upc = upc, trackCount = trackCount,
        ),
        ItunesCatalogItem(
            type = ItunesCatalogItemType.TRACK, id = 201, storefront = "br",
            title = "Magnetic", artistName = "ILLIT", artistId = 99, collectionId = 101,
            storeUrl = null, releaseDate = null, genre = null,
            durationMs = 120_000, trackNumber = 1, discNumber = 1,
        ),
    )).single()

    private fun mb(title: String = "SUPER REAL ME", barcode: String = "8801234567890") =
        MusicBrainzCatalogReleaseDetail(
            musicBrainzId = releaseId, groupMbid = groupId,
            title = title, artistDisplay = "ILLIT", country = "KR",
            releaseDate = "2024-03-25", barcode = barcode,
            tracks = listOf(MusicBrainzCatalogTrack(
                trackId, recordingId, "Magnetic", 1, 1, 120_000,
            )), status = "Official", artistCreditNames = listOf("ILLIT"),
            hasCompleteTracklist = true,
            completeness = MusicBrainzReleaseJsonCompleteness(
                countsExplicitAndExact = true, offsetsValid = true,
                positionsExplicitUnique = true,
            ),
        )

    private fun group(type: String = "EP") = MusicBrainzReleaseGroupHit(
        musicBrainzId = groupId, title = "SUPER REAL ME", primaryType = type,
        firstReleaseDate = "2024-03-25", artistDisplay = "ILLIT",
    )

    @Test fun runtimeClassificationCanUseUniqueExactAppleUrlRelationWithoutBarcode() = runBlocking {
        val original = apple(upc = null).copy(
            storeUrl = "https://music.apple.com/br/album/super-real-me/101",
        )
        val linked = mb().copy(barcode = null, linkedAppleAlbumIds = listOf(101L))
        var editions = listOf(linked)
        val service = AppleAlbumEditionReconciliationService(
            source = AppleAlbumEditionEvidenceSource {
                AppleAlbumEditionEvidence(editions, listOf(group()))
            },
            discogs = AppleDiscogsEditionEvidenceSource {
                com.music.aria.data.catalog.metadata.discogs.DiscogsEditionEnrichment.Disabled
            },
        )
        val verified = requireNotNull(service.resolve(original))
        assertEquals(ItunesEditorialReleaseFormat.EP, verified.classification.format)
        assertEquals(AppleEditorialFormatStatus.DECIDED, verified.classification.status)
        assertEquals(original.appleScopedId, verified.release.appleScopedId)
        assertEquals(original.storeUrl, verified.release.storeUrl)
        assertEquals(original.title, verified.release.title)
        assertEquals(original.tracks, verified.release.tracks)
        assertEquals(original.artworkUrl, verified.release.artworkUrl)
        assertNull(verified.release.upc)
        assertNull(service.resolve(original.copy(storeUrl = null)))
        editions = listOf(linked, linked.copy(
            musicBrainzId = "271b31f8-8ab6-483c-97d9-8f0fabb2d4f4",
        ))
        assertNull(service.resolve(original))
        editions = listOf(linked.copy(linkedAppleAlbumIds = listOf(102L)))
        assertNull(service.resolve(original))
    }

    @Test fun exactRuntimeProofClassifiesWithoutReplacingAnyAppleProductFields() = runBlocking {
        val initial = apple()
        val service = AppleAlbumEditionReconciliationService(
            source = AppleAlbumEditionEvidenceSource { AppleAlbumEditionEvidence(
                editions = listOf(mb()), groups = listOf(group()),
            ) },
            discogs = AppleDiscogsEditionEvidenceSource {
                com.music.aria.data.catalog.metadata.discogs
                    .DiscogsEditionEnrichment.Disabled
            },
        )
        val proof = service.resolve(initial)
        assertNotNull(proof)
        assertEquals(ItunesEditorialReleaseFormat.EP, proof?.classification?.format)
        assertEquals(AppleEditorialFormatStatus.DECIDED, proof?.classification?.status)
        assertEquals(releaseId, proof?.release?.musicBrainzReleaseId)
        assertEquals(groupId, proof?.release?.musicBrainzReleaseGroupId)
        assertEquals(mapOf("itunes:br:track:201" to recordingId),
            proof?.release?.musicBrainzRecordingIds)
        assertEquals(initial.title, proof?.release?.title)
        assertEquals(initial.artistId, proof?.release?.artistId)
        assertEquals(initial.appleScopedId, proof?.release?.appleScopedId)
        assertEquals(initial.tracks, proof?.release?.tracks)
        assertEquals(initial.artworkUrl, proof?.release?.artworkUrl)
        assertEquals(initial.upc, proof?.release?.upc)
    }

    @Test fun wrongEditionAndIncompleteTracklistNeverAttachMbids() = runBlocking {
        var requested = 0
        val service = AppleAlbumEditionReconciliationService(
            source = AppleAlbumEditionEvidenceSource {
                requested++
                AppleAlbumEditionEvidence(listOf(mb(barcode = "1111111111111")),
                    listOf(group()))
            },
        )
        assertNull(service.resolve(apple()))
        assertEquals(1, requested)
        assertNull(service.resolve(apple(trackCount = 3)))
        assertNull(service.resolve(apple(upc = null)))
        // Missing UPC now permits candidate discovery but NOT an identity link:
        // the injected source supplied no independent Apple lookup proof.
        assertEquals(2, requested)
    }

    @Test fun missingAppleUpcOnlyBecomesLinkableWithSeparateAppleLookupProof() =
        runBlocking {
            val original = apple(upc = null)
            val unavailable = AppleAlbumEditionReconciliationService(
                source = AppleAlbumEditionEvidenceSource {
                    AppleAlbumEditionEvidence(
                        editions = listOf(mb()), groups = listOf(group()),
                    )
                },
                discogs = AppleDiscogsEditionEvidenceSource {
                    com.music.aria.data.catalog.metadata.discogs
                        .DiscogsEditionEnrichment.Disabled
                },
            )
            assertNull(unavailable.resolve(original))
            val validated = AppleAlbumEditionReconciliationService(
                source = AppleAlbumEditionEvidenceSource {
                    AppleAlbumEditionEvidence(
                        editions = listOf(mb()), groups = listOf(group()),
                        verifiedAppleUpc = "8801234567890",
                    )
                },
                discogs = AppleDiscogsEditionEvidenceSource {
                    com.music.aria.data.catalog.metadata.discogs
                        .DiscogsEditionEnrichment.Disabled
                },
            )
            val proof = validated.resolve(original)
            assertEquals(releaseId, proof?.release?.musicBrainzReleaseId)
            assertEquals(groupId, proof?.release?.musicBrainzReleaseGroupId)
            assertEquals(ItunesEditorialReleaseFormat.EP, proof?.classification?.format)
            assertNull(proof?.release?.upc)
            assertEquals(original.tracks, proof?.release?.tracks)
            assertEquals(original.artworkUrl, proof?.release?.artworkUrl)
            assertEquals(original.appleScopedId, proof?.release?.appleScopedId)
        }

    @Test fun explicitAppleSingleRemainsSingleWhenMbGroupClaimsEp() = runBlocking {
        val service = AppleAlbumEditionReconciliationService(
            source = AppleAlbumEditionEvidenceSource {
                AppleAlbumEditionEvidence(
                    editions = listOf(mb()), groups = listOf(group("EP")),
                )
            },
            discogs = AppleDiscogsEditionEvidenceSource {
                com.music.aria.data.catalog.metadata.discogs
                    .DiscogsEditionEnrichment.Disabled
            },
        )
        val result = service.resolve(apple(title = "SUPER REAL ME - Single"))
        assertEquals(ItunesEditorialReleaseFormat.SINGLE, result?.classification?.format)
        assertEquals(setOf(ItunesEditorialReleaseFormat.EP),
            result?.classification?.disputedExternalFormats)
    }

    @Test fun discogsIsQueriedOnlyAfterMbEditionProofAndProvidesAttributedKind() =
        runBlocking {
            val record = com.music.aria.data.catalog.metadata.discogs.DiscogsRecord(
                link = com.music.aria.data.catalog.metadata.discogs.DiscogsLink(
                    com.music.aria.data.catalog.metadata.discogs.DiscogsKind.RELEASE, 25,
                ),
                title = "SUPER REAL ME", artistNames = listOf("ILLIT"),
                country = "South Korea", year = 2024,
                labels = listOf("BELIFT LAB" to "123"),
                barcodes = listOf("8801234567890"),
                formats = listOf("EP"), tracklist = listOf("1" to "Magnetic"),
                unofficial = false,
            )
            var observedMbid: String? = null
            val service = AppleAlbumEditionReconciliationService(
                source = AppleAlbumEditionEvidenceSource {
                    AppleAlbumEditionEvidence(listOf(mb()), listOf(group()))
                },
                discogs = AppleDiscogsEditionEvidenceSource { id ->
                    observedMbid = id
                    com.music.aria.data.catalog.metadata.discogs
                        .DiscogsEditionEnrichment.Verified(
                            com.music.aria.data.catalog.metadata.discogs
                                .DiscogsObservation(
                                    canonicalMbid = id,
                                    kind = com.music.aria.data.catalog.metadata.discogs
                                        .DiscogsKind.RELEASE,
                                    record = record,
                                    fetchedAtMillis = 1_000L,
                                ),
                        )
                },
                nowMillis = { 1_100L },
            )
            val proof = service.resolve(apple())
            assertEquals(releaseId, observedMbid)
            assertEquals(setOf(
                AppleEditorialFormatSource.MUSICBRAINZ,
                AppleEditorialFormatSource.DISCOGS,
            ), proof?.classification?.sources)
            assertEquals("https://www.discogs.com/release/25",
                proof?.discogsEdition?.attributionUrl)
            assertEquals(ItunesEditorialReleaseFormat.EP, proof?.classification?.format)
        }

    @Test fun unverifiedMbEditionNeverTriggersDiscogsNetworkWork() = runBlocking {
        var discogsCalls = 0
        val service = AppleAlbumEditionReconciliationService(
            source = AppleAlbumEditionEvidenceSource {
                AppleAlbumEditionEvidence(listOf(mb(barcode = "1111111111111")),
                    listOf(group()))
            },
            discogs = AppleDiscogsEditionEvidenceSource {
                discogsCalls++
                com.music.aria.data.catalog.metadata.discogs
                    .DiscogsEditionEnrichment.Candidate
            },
        )
        assertNull(service.resolve(apple()))
        assertEquals(0, discogsCalls)
    }

    @Test fun foreignOrContradictoryAppleIdentityCannotBeReassembledAsValidEdition() = runBlocking {
        var called = false
        val service = AppleAlbumEditionReconciliationService(
            source = AppleAlbumEditionEvidenceSource {
                called = true
                AppleAlbumEditionEvidence(listOf(mb()), listOf(group()))
            },
        )
        assertNull(service.resolve(apple().copy(
            appleScopedId = "itunes:us:album:101",
        )))
        assertNull(service.resolve(apple().copy(
            tracks = apple().tracks + apple().tracks.first().copy(title = "Contradictory"),
        )))
        assertFalse(called)
    }
    private fun authority(
        appleEnabled: Boolean = true,
        mbEditorialEnabled: Boolean = true,
        discogsEnabled: Boolean = true,
        mbIdentityEnabled: Boolean = false,
    ): ProviderCapabilityPolicy = ProviderCapabilityPolicy(
        descriptors = listOf(
            BuiltInProviderDescriptors.itunes(ProviderReadiness.READY),
            BuiltInProviderDescriptors.musicBrainz(ProviderReadiness.READY),
            BuiltInProviderDescriptors.discogs(tokenConfigured = true, implemented = true),
        ),
        choices = mapOf(
            ProviderCapability.IDENTITY to listOf(
                ProviderChoice(BuiltInProviderKeys.MUSICBRAINZ, mbIdentityEnabled, 0),
            ),
            ProviderCapability.CATALOG_SEARCH to listOf(
                ProviderChoice(BuiltInProviderKeys.MUSICBRAINZ, enabled = false, order = 0),
            ),
            ProviderCapability.EDITORIAL_DISCOGRAPHY to listOf(
                ProviderChoice(BuiltInProviderKeys.ITUNES, appleEnabled, 0),
                ProviderChoice(BuiltInProviderKeys.MUSICBRAINZ, mbEditorialEnabled, 1),
            ),
            ProviderCapability.EDITION_METADATA to listOf(
                ProviderChoice(BuiltInProviderKeys.DISCOGS, discogsEnabled, 0),
            ),
        ),
    )

    @Test fun identityOnlyDoesNotRequireMusicBrainzEditorialOrInvokeDiscogs() = runBlocking {
        val gate = ProviderPolicyGate(authority(mbEditorialEnabled = false, mbIdentityEnabled = true))
        var identityCalls = 0
        val service = AppleAlbumEditionReconciliationService(
            source = AppleAlbumEditionEvidenceSource { error("Editorial source must not be called") },
            identitySource = AppleAlbumEditionEvidenceSource {
                identityCalls++
                AppleAlbumEditionEvidence(listOf(mb()), emptyList())
            },
            discogs = AppleDiscogsEditionEvidenceSource { error("Discogs must not be called") },
            policyGate = { gate },
        )
        assertEquals(recordingId, service.resolveIdentity(apple())?.release
            ?.musicBrainzRecordingIds?.get("itunes:br:track:201"))
        assertNull(service.resolve(apple()))
        gate.replace(authority(mbEditorialEnabled = false, mbIdentityEnabled = false))
        assertNull(service.resolveIdentity(apple()))
        assertEquals(1, identityCalls)
    }

    @Test fun identityRevocationDuringDiscoveryDiscardsProof() = runBlocking {
        val gate = ProviderPolicyGate(authority(mbEditorialEnabled = false, mbIdentityEnabled = true))
        val service = AppleAlbumEditionReconciliationService(
            identitySource = AppleAlbumEditionEvidenceSource {
                gate.replace(authority(mbEditorialEnabled = false, mbIdentityEnabled = false))
                AppleAlbumEditionEvidence(listOf(mb()), emptyList())
            },
            policyGate = { gate },
        )
        assertNull(service.resolveIdentity(apple()))
    }

    @Test fun optionalEditionProofUsesEditorialPermissionAndDoesNotRequireCatalogSearch() =
        runBlocking {
            val gate = ProviderPolicyGate(authority())
            var mbEvidenceCalls = 0
            val service = AppleAlbumEditionReconciliationService(
                source = AppleAlbumEditionEvidenceSource {
                    mbEvidenceCalls++
                    AppleAlbumEditionEvidence(listOf(mb()), listOf(group()))
                },
                discogs = AppleDiscogsEditionEvidenceSource {
                    com.music.aria.data.catalog.metadata.discogs
                        .DiscogsEditionEnrichment.Disabled
                },
                policyGate = { gate },
            )
            assertNotNull(service.resolve(apple()))
            assertEquals(1, mbEvidenceCalls)

            gate.replace(authority(mbEditorialEnabled = false))
            assertNull(service.resolve(apple()))
            assertEquals(1, mbEvidenceCalls)
            gate.replace(authority(appleEnabled = false))
            assertNull(service.resolve(apple()))
            assertEquals(1, mbEvidenceCalls)
        }

    @Test fun midFlightRevocationDropsCrossProviderEditionProofBeforePublication() =
        runBlocking {
            val gate = ProviderPolicyGate(authority())
            var discogsCalls = 0
            val service = AppleAlbumEditionReconciliationService(
                source = AppleAlbumEditionEvidenceSource {
                    // Simulate an already-returned MB response after opt-out.
                    gate.replace(authority(mbEditorialEnabled = false))
                    AppleAlbumEditionEvidence(listOf(mb()), listOf(group()))
                },
                discogs = AppleDiscogsEditionEvidenceSource {
                    discogsCalls++
                    com.music.aria.data.catalog.metadata.discogs
                        .DiscogsEditionEnrichment.Disabled
                },
                policyGate = { gate },
            )
            assertNull(service.resolve(apple()))
            assertEquals(0, discogsCalls)
        }

    @Test fun disabledDiscogsDoesNotBlockExactMbEditionOrCallDiscogs() = runBlocking {
        val gate = ProviderPolicyGate(authority(discogsEnabled = false))
        var discogsCalls = 0
        val service = AppleAlbumEditionReconciliationService(
            source = AppleAlbumEditionEvidenceSource {
                AppleAlbumEditionEvidence(listOf(mb()), listOf(group()))
            },
            discogs = AppleDiscogsEditionEvidenceSource {
                discogsCalls++
                com.music.aria.data.catalog.metadata.discogs
                    .DiscogsEditionEnrichment.Disabled
            },
            policyGate = { gate },
        )
        assertNotNull(service.resolve(apple()))
        assertEquals(0, discogsCalls)
    }

}
