package com.music.aria.ui

import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.HomeShelf

/** Canonical labels emitted by AMS's own verified projections, not remote
 * arbitrary titles or translated UI headings. Keep provenance-specific rails
 * distinct, even when their cards have the same native resource kind. */
internal fun amsGenreModuleRole(canonicalHeading: String): CatalogShelfRole? =
    when (canonicalHeading) {
        "Lançamentos" -> CatalogShelfRole.GENRE_RELEASES
        "Álbuns do estilo" -> CatalogShelfRole.GENRE_STYLE_ALBUMS
        "Músicas do estilo" -> CatalogShelfRole.GENRE_STYLE_SONGS
        "Artistas do estilo" -> CatalogShelfRole.GENRE_STYLE_ARTISTS
        "Músicas das playlists" -> CatalogShelfRole.GENRE_PLAYLIST_SONGS
        "Artistas das playlists" -> CatalogShelfRole.GENRE_PLAYLIST_ARTISTS
        "Álbuns das playlists" -> CatalogShelfRole.GENRE_PLAYLIST_ALBUMS
        "Lançamentos das playlists" -> CatalogShelfRole.GENRE_PLAYLIST_RELEASES
        "Músicas dos álbuns do estilo" -> CatalogShelfRole.GENRE_STYLE_ALBUM_SONGS
        "Artistas dos álbuns do estilo" -> CatalogShelfRole.GENRE_STYLE_ALBUM_ARTISTS
        "Lançamentos dos artistas" -> CatalogShelfRole.GENRE_ARTIST_RELEASES
        "Essenciais dos artistas" -> CatalogShelfRole.GENRE_ARTIST_ESSENTIALS
        "Playlists" -> CatalogShelfRole.GENRE_PLAYLISTS
        "Estações" -> CatalogShelfRole.GENRE_STATIONS
        "Seleções em áudio espacial" -> CatalogShelfRole.GENRE_SPATIAL_COLLECTIONS
        "Faixas em destaque" -> CatalogShelfRole.GENRE_FEATURED_SONGS
        "Melhores músicas novas" -> CatalogShelfRole.GENRE_NEW_SONGS
        "Álbuns em destaque" -> CatalogShelfRole.GENRE_EDITORIAL_ALBUMS
        "Se aprofunde mais" -> CatalogShelfRole.GENRE_DEEP_PLAYLISTS
        "Setlists" -> CatalogShelfRole.GENRE_SETLISTS
        "Rock do mundo" -> CatalogShelfRole.GENRE_WORLD_PLAYLISTS
        "Álbuns essenciais" -> CatalogShelfRole.GENRE_ESSENTIAL_ALBUMS
        "Artistas que amamos" -> CatalogShelfRole.GENRE_FEATURED_ARTISTS
        "Playlists de artistas" -> CatalogShelfRole.GENRE_ARTIST_PLAYLISTS
        "Sucessos por década" -> CatalogShelfRole.GENRE_DECADE_HITS
        "Sucessos por ano" -> CatalogShelfRole.GENRE_YEAR_HITS
        "Música ao vivo" -> CatalogShelfRole.GENRE_LIVE_ALBUMS
        "Em breve" -> CatalogShelfRole.GENRE_COMING_SOON
        "Artistas emergentes de R&B e soul" -> CatalogShelfRole.GENRE_EMERGING_ARTISTS
        else -> null
    }

/**
 * Exact cross-module overlaps observed in AMS genre landings. These are
 * alternate editorial views of the same native playlist/album identities;
 * unrelated evidence roles deliberately remain independent.
 */
internal fun amsGenreRelatedOverlapRoles(role: CatalogShelfRole?): Set<CatalogShelfRole> =
    when (role) {
        CatalogShelfRole.GENRE_PLAYLISTS, CatalogShelfRole.GENRE_YEAR_HITS ->
            setOf(CatalogShelfRole.GENRE_PLAYLISTS, CatalogShelfRole.GENRE_YEAR_HITS)
        CatalogShelfRole.GENRE_RELEASES, CatalogShelfRole.GENRE_LIVE_ALBUMS ->
            setOf(CatalogShelfRole.GENRE_RELEASES, CatalogShelfRole.GENRE_LIVE_ALBUMS)
        else -> emptySet()
    }

/** Only use on a producer's canonical shelf before presentation/localization. */
internal fun HomeShelf.withAmsGenreRole(): HomeShelf =
    if (catalogRole != null) this else copy(catalogRole = amsGenreModuleRole(title))

/** A producer deliberately changes evidence, not merely the display label. */
internal fun HomeShelf.withAmsGenreHeading(heading: String): HomeShelf =
    copy(title = heading, catalogRole = amsGenreModuleRole(heading))
