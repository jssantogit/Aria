package com.music.aria.data.catalog.metadata

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.security.PublicKey

/**
 * Resolve the application-private, non-backed-up location for the signed
 * community index. The caller must pass Context.noBackupFilesDir; this helper
 * never falls back to filesDir, cacheDir, external storage or a backup domain.
 */
internal fun musicBrainzIndexStorageDirectory(noBackupFilesDir: File): Path {
    val root = noBackupFilesDir.canonicalFile.toPath()
    if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(root))
        throw IOException("MusicBrainz no-backup root is unavailable")
    val directory = root.resolve("musicbrainz-community-index")
    if (Files.isSymbolicLink(directory))
        throw IOException("MusicBrainz index directory cannot be a symbolic link")
    Files.createDirectories(directory)
    if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS) ||
        Files.isSymbolicLink(directory) || directory.toRealPath() != directory
    ) throw IOException("MusicBrainz index directory is not private and canonical")
    return directory
}

/** Factory is explicit about the no-backup root and the externally pinned trust key. */
internal fun createMusicBrainzDurableBundleStore(
    noBackupFilesDir: File,
    pinnedKey: PublicKey,
): MusicBrainzDurableBundleStore = MusicBrainzDurableBundleStore(
    musicBrainzIndexStorageDirectory(noBackupFilesDir),
    pinnedKey,
)
