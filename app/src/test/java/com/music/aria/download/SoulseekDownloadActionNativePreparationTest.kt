package com.music.aria.download

import com.music.aria.acquisition.a0.A0AcquisitionDiagnostics.AdmissionReason
import org.junit.Assert.assertEquals
import org.junit.Test

class SoulseekDownloadActionNativePreparationTest {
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
