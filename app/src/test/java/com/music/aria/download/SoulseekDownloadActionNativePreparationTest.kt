package com.music.aria.download

import com.music.aria.acquisition.a0.A0AcquisitionDiagnostics.AdmissionReason
import org.junit.Assert.assertEquals
import org.junit.Test

class SoulseekDownloadActionNativePreparationTest {
    @Test fun nativeEditionCollectionKeepsA0SlotIdsAndRunningOrder() {
        val target = DownloadTarget(id = "itunes:album:42", title = "Example EP")
        val rows = SoulseekDownloadAction.nativeCollectionSongs(
            target,
            listOf(
                SoulseekBatchPlan.Entry("recording-b", "Artist B - Song B", "Example EP", 180),
                SoulseekBatchPlan.Entry("recording-a", "Artist A - Song A", "Example EP", 190),
            ),
            "content://covers/example",
        )

        assertEquals(listOf("recording-b", "recording-a"), rows.map { it.videoId })
        assertEquals(listOf("Song B", "Song A"), rows.map { it.title })
        assertEquals(listOf("Example EP", "Example EP"), rows.map { it.albumName })
        assertEquals("content://covers/example", rows.first().thumbnailUrl)
    }

    @Test fun missingProviderAuthorizationExplainsWhereToOptIn() {
        assertEquals(
            "Permita downloads do Soulseek em Configurações > Provedores > Downloads.",
            SoulseekDownloadAction.nativePreparationRefusalMessage(
                AdmissionReason.DOWNLOAD_PERMISSION_REQUIRED,
            ),
        )
    }

    @Test fun automaticAcquisitionConsentRemainsAnExplicitSeparateChoice() {
        assertEquals(
            "Ative downloads automáticos do Soulseek nas configurações de Downloads.",
            SoulseekDownloadAction.nativePreparationRefusalMessage(AdmissionReason.CONSENT_REQUIRED),
        )
    }

    @Test fun unrelatedPreparationFailuresKeepTheGeneralMessage() {
        assertEquals(
            "Não foi possível preparar esta edição.",
            SoulseekDownloadAction.nativePreparationRefusalMessage(AdmissionReason.NATIVE_PREPARATION_UNAVAILABLE),
        )
    }

    @Test fun overlappingPreviouslyAttemptedEditionExplainsWhyItWasNotQueued() {
        assertEquals(
            "Esta edição contém faixas já tentadas anteriormente. Para evitar downloads duplicados, a fila não foi iniciada.",
            SoulseekDownloadAction.queueRefusalMessage(
                SoulseekAutoAttemptGuard.Refusal.SOURCE_ID_PREVIOUSLY_ATTEMPTED,
            ),
        )
    }
}
