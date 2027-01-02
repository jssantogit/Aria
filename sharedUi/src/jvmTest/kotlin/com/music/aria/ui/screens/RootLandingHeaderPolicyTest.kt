package com.music.aria.ui.screens

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

class RootLandingHeaderPolicyTest {
    @Test fun floatingActionsAndLongTitlesHaveSeparateHorizontalSpace() {
        assertEquals(68.dp, rootLandingTitleTrailingInset(76.dp, 20.dp, 1))
        assertEquals(120.dp, rootLandingTitleTrailingInset(76.dp, 20.dp, 2))
        assertEquals(20.dp, rootLandingTitleTrailingInset(0.dp, 20.dp, 2))
        assertEquals(20.dp, rootLandingTitleTrailingInset(76.dp, 20.dp, 0))
    }
}
