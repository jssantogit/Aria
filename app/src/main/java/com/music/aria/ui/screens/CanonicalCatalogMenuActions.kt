package com.music.aria.ui.screens

import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.music.aria.playback.CanonicalCollectionIntent

internal enum class CollectionMenuCommand(val intent: CanonicalCollectionIntent, val shuffle: Boolean) {
    PLAY(CanonicalCollectionIntent.PLAY_NOW, false),
    SHUFFLE(CanonicalCollectionIntent.PLAY_NOW, true),
    PLAY_NEXT(CanonicalCollectionIntent.ADD_NEXT, false),
    QUEUE(CanonicalCollectionIntent.ADD_TO_QUEUE, false),
}

internal data class CatalogCollectionPlaybackActions(
    val play: (() -> Unit)?,
    val shuffle: (() -> Unit)?,
    val playNext: (() -> Unit)?,
    val queue: (() -> Unit)?,
)

/** Resolve the same four collection commands independently of the origin/provider. */
internal fun catalogCollectionPlaybackActions(
    resolve: (CollectionMenuCommand) -> (() -> Unit)?,
): CatalogCollectionPlaybackActions = CatalogCollectionPlaybackActions(
    play = resolve(CollectionMenuCommand.PLAY),
    shuffle = resolve(CollectionMenuCommand.SHUFFLE),
    playNext = resolve(CollectionMenuCommand.PLAY_NEXT),
    queue = resolve(CollectionMenuCommand.QUEUE),
)

internal fun catalogShareText(title: String, credit: String, sourceUrl: String?): String = buildString {
    append(title)
    if (credit.isNotBlank()) append(" — ").append(credit)
    sourceUrl?.let { append("\n").append(it) }
}

/** Share only the admitted catalogue text and verified source link. */
@Composable
internal fun canonicalCatalogShareAction(
    title: String,
    credit: String,
    sourceUrl: String?,
    isCurrent: () -> Boolean,
    onDismiss: () -> Unit,
    chooserTitle: String = "Compartilhar catálogo",
): () -> Unit {
    val context = LocalContext.current
    return {
        if (isCurrent()) {
            onDismiss()
            val share = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, catalogShareText(title, credit, sourceUrl))
            }
            context.startActivity(Intent.createChooser(share, chooserTitle))
        }
    }
}

/** Launch only an already-admitted source link, and recheck the host lease at tap time.
 * The caller chooses the appropriate UriHandler or Activity context; this helper
 * never constructs URLs, infers a provider, or grants a capability.
 */
internal fun catalogSourceViewAction(
    sourceUrl: String?,
    isCurrent: () -> Boolean,
    onDismiss: () -> Unit,
    open: (String) -> Unit,
): (() -> Unit)? = sourceUrl?.let { url ->
    {
        if (isCurrent()) {
            onDismiss()
            runCatching { open(url) }
        }
        Unit
    }
}
