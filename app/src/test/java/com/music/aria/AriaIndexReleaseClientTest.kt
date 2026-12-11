package com.music.aria

import com.music.aria.data.catalog.metadata.isAllowedAriaIndexUri
import com.music.aria.data.catalog.metadata.isValidAriaIndexReaderToken
import org.junit.Assert.*
import org.junit.Test
import java.net.URI

class AriaIndexReleaseClientTest {
    @Test fun transportAllowsOnlyExactPrivateRepoAndTokenlessAssetRedirects() {
        val api = "https://api.github.com/repos/jssantogit/Aria-Index/releases/"
        assertTrue(isAllowedAriaIndexUri(URI.create(api + "latest"), true))
        assertTrue(isAllowedAriaIndexUri(URI.create(api + "assets/42"), true))
        for (url in listOf(api + "assets/0", api + "latest?x=1",
            api.replace("Aria-Index", "Aria") + "latest",
            "https://api.github.com.evil.example/repos/jssantogit/Aria-Index/releases/latest",
            "https://api.github.com:444/repos/jssantogit/Aria-Index/releases/latest",
            "http://api.github.com/repos/jssantogit/Aria-Index/releases/latest",
            "https://x@api.github.com/repos/jssantogit/Aria-Index/releases/latest")) {
            assertFalse(url, isAllowedAriaIndexUri(URI.create(url), true))
        }
        assertTrue(isAllowedAriaIndexUri(URI.create("https://release-assets.githubusercontent.com/a?sig=x"), false))
        assertFalse(isAllowedAriaIndexUri(URI.create(api + "latest"), false))
        assertFalse(isAllowedAriaIndexUri(URI.create("https://release-assets.githubusercontent.com.evil.example/a"), false))
    }
    @Test fun deviceCredentialRejectsClassicOrMalformedTokens() {
        assertTrue(isValidAriaIndexReaderToken("github_pat_" + "A".repeat(80)))
        assertFalse(isValidAriaIndexReaderToken("ghp_" + "A".repeat(80)))
        assertFalse(isValidAriaIndexReaderToken("github_pat_short"))
        assertFalse(isValidAriaIndexReaderToken("github_pat_" + "A".repeat(50) + "\n"))
    }
}
