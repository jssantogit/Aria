package com.music.aria.ui.components

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp

/**
 * Shared media card *roles*, not a single shape/blur for every kind of content.
 *
 * Standard square shelves retain 150dp width with a more compact 8dp/6dp
 * composition. The Explore genre tile is a deliberate adaptation of the
 * am-descomp search_landing_tile: declared 1.777 ratio, rounded 14dp visual candidate and 10dp
 * bottom-title inset. No runtime measure for Apple editorial/album cards is
 * claimed, and no unverified global blur is added.
 */
object NativeMediaCardMetrics {
    // S23 portrait, 1080px: expanded cover grid has 45px margins and a 44px gap.
    val expandedGridInset = 16.dp
    val expandedGridGap = 16.dp
    val shelfWidth = 150.dp
    val shelfCaptionGap = 6.dp
    // The pressed state shades artwork only, without touching the captions.
    const val pressedArtworkAlpha = 0.08f
    // Recent-listen covers use the existing square shelf composition, not the
    // editorials' tall overlay. Keep the skeleton and real cards identical.
    val recentCoverWidth = shelfWidth
    const val recentCoverRatio = 1f
    val squareCoverRadius = 8.dp
    val squareCoverShape = RoundedCornerShape(squareCoverRadius)
    val detailArtwork = 52.dp
    val compactCollectionArtwork = 48.dp
    val detailRowVerticalInset = 4.dp
    val detailTitleGap = 14.dp
    val rowSeparator = 0.5.dp

    const val discoveryAspect = 1.777f
    val discoveryCornerRadius = 14.dp
    val discoveryHorizontalGap = 12.dp
    val discoveryVerticalGap = 18.dp
    val discoveryShape = RoundedCornerShape(discoveryCornerRadius)
    val discoveryTitleInset = 10.dp

    // Capture-derived search geometry: 158–161px artwork, 212–216px pitch,
    // at estimated 2.80645px/dp. Rounded implementation target, not a proven resource link.
    val searchArtwork = 56.dp
    val searchRowVerticalInset = 10.dp
    // Reference: x56 artwork, x250 text at 1080px; target shared gutter and text start.
    val searchGutter = 20.dp
    val searchTitleGap = 14.dp
    val compactCollectionTitleGap = 12.dp
    fun searchDividerStart(horizontalInset: androidx.compose.ui.unit.Dp, compact: Boolean) =
        horizontalInset + (if (compact) compactCollectionArtwork + compactCollectionTitleGap else searchArtwork + searchTitleGap)
    val searchRowSeparator = rowSeparator
    val resultTabIndicatorHeight = 3.dp

    // Existing Bitchord effect roles, not original Apple pixel measurements.
    // Hero contrast belongs only behind titles over cover art.
    val heroShape = RoundedCornerShape(12.dp)
    const val horizontalEditorialAspect = 1.5f
    fun horizontalEditorialWidth(viewport: androidx.compose.ui.unit.Dp) =
        (viewport * 0.835f).coerceAtMost(440.dp)
    const val heroScrimAlpha = 0.78f

    // Discovery cards use a lighter overlay and text shadow over their duotone.
    const val discoveryScrimAlpha = 0.44f
    const val discoveryTitleShadowAlpha = 0.30f

    // The featured-release glass panel is a separate card family, not a cover.
    val featuredShape = RoundedCornerShape(28.dp)
    val featuredArtworkSize = 88.dp
    val featuredArtworkGap = 14.dp
    const val featuredFillAlpha = 0.07f
    const val featuredEdgeAlpha = 0.215f
}
