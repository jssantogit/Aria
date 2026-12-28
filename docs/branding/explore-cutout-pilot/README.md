# Explore solid-color subject cutout

Reference provided by João: Explore/category landing grid uses a representative artist isolated on a uniform solid color, with title composed by the UI. The existing ExploreScreen applies a duotone to the ENTIRE photograph, then a gradient scrim and title shadow; this treatment cannot remove a photographic background.

This bounded pilot uses the exact prior licensed source photos for Jazz, Metal, K-pop, Vocal Jazz and Progressive Metal. Local CPU U2-Net foreground segmentation (upstream model release and checksum verified) yields an alpha mask; a tone-mapped foreground is composited on a truly solid canonically keyed color. Landscape 16:9 follows existing Explore geometry; square variants for genre-relation cards; no title, wordmark, gradient or shadow embedded. Preview label contrast is measured at opaque glyph pixels. An illustrated anonymous chorus is proposed only as the no-photo fallback. Existing approved Search square portraits are untouched. Mask diagnostics allow human review of heads, edges, instruments and complete groups; an acceptable coverage statistic does not itself prove cutout quality.

Prototypes are not a signed taxonomy-to-artist association or production artwork. No playback, publication, main merge, APK, or mass rendering.
