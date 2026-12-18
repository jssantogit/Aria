package com.music.aria.ui.screens

import android.app.Application
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performTextInput
import androidx.compose.runtime.CompositionLocalProvider
import com.music.aria.ui.components.LocalCanonicalRatingDisplay
import com.music.aria.ui.components.CanonicalRatingDisplaySnapshot
import com.music.aria.ui.components.RatingDisplay
import com.music.aria.data.catalog.CanonicalBrowseAssetRow
import com.music.aria.data.listening.SmartPlaylistRule
import com.music.aria.data.listening.SmartPlaylistRuleField
import com.music.aria.data.listening.SmartPlaylistRuleJoin
import com.music.aria.data.listening.SmartPlaylistRuleOperator
import com.music.aria.data.listening.SmartPlaylistV2Sort
import com.music.aria.data.listening.SmartPlaylistV2Query
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** Screen contract without any DB, playback or fake catalog responses. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class SmartPlaylistV2WizardComposeTest {
    @get:Rule val compose = createComposeRule()

    @Test fun emptyPlaylistSuggestionsShowFiveDistinctAvailableTracksAndRotateWithoutFabrication() {
        val rows = (1..12).map { index ->
            V2DisplayRow(id = "recording-$index", title = "Faixa $index", artist = "Artista")
        }
        val selected = setOf("recording-1", "recording-3")
        val first = suggestedCanonicalPlaylistTracks(rows, selected, page = 0)
        val second = suggestedCanonicalPlaylistTracks(rows, selected, page = 1)
        assertEquals(5, first.size)
        assertEquals(5, second.size)
        assertEquals(5, first.map { it.id }.distinct().size)
        assertEquals(0, first.count { it.id in selected })
        assertEquals(0, first.map { it.id }.intersect(second.map { it.id }.toSet()).size)
        // A new cycle reshuffles instead of always restarting the alphabetical
        // first page. Its own contents remain reproducible for the same seed.
        val third = suggestedCanonicalPlaylistTracks(rows, selected, page = 2)
        assertEquals(5, third.size)
        assertEquals(5, third.map { it.id }.distinct().size)
        assertEquals(0, third.count { it.id in selected })
        assertEquals(third, suggestedCanonicalPlaylistTracks(rows, selected, page = 2))
    }

    @Test fun suggestionRefreshShufflesDeterministicallyAndAvoidsRepeatsUntilExhausted() {
        val rows = (1..30).map { index ->
            V2DisplayRow(id = "recording-$index", title = "Faixa $index", artist = "Artista")
        }
        val pages = (0..5).map { page ->
            suggestedCanonicalPlaylistTracks(rows, emptySet(), page, shuffleSeed = 42L)
        }
        val ids = pages.flatten().map { it.id }
        assertEquals(30, ids.distinct().size)
        assertEquals(30, ids.size)
        assertEquals(false, ids == rows.map { it.id })
        assertEquals(pages[0], suggestedCanonicalPlaylistTracks(rows, emptySet(), 0, shuffleSeed = 42L))
    }

    @Test fun suggestionsDoNotImmediatelyRepeatAcrossRandomCycleBoundaries() {
        val rows = (1..24).map { index ->
            V2DisplayRow(id = "recording-$index", title = "Faixa $index", artist = "Artista")
        }
        // 24 candidates: four full groups and one four-track final group.
        // The last four songs must not immediately reappear on the next refresh.
        for (seed in 0L..20L) {
            val last = suggestedCanonicalPlaylistTracks(rows, emptySet(), 4, seed)
                .map { it.id }.toSet()
            val next = suggestedCanonicalPlaylistTracks(rows, emptySet(), 5, seed)
                .map { it.id }.toSet()
            assertEquals(emptySet<String>(), last.intersect(next))
        }
        val small = rows.take(6)
        for (seed in 0L..20L) {
            val last = suggestedCanonicalPlaylistTracks(small, emptySet(), 1, seed)
                .map { it.id }.toSet()
            val next = suggestedCanonicalPlaylistTracks(small, emptySet(), 2, seed)
                .map { it.id }.toSet()
            assertEquals(emptySet<String>(), last.intersect(next))
        }
    }

    @Test fun previewRemoteRatingAssetIsIndependentOfArtworkAndNeverGuessBetweenRenditions() {
        // Local art and an unrated image must not suppress a verified remote
        // MediaAsset's rating. Neither a foreign account nor two renditions
        // may be chosen arbitrarily.
        val remote = CanonicalBrowseAssetRow(
            recordingId = "rec-1", mediaAssetId = "remote:1",
            providerKey = "opensubsonic:active", title = "Track",
            artistDisplay = "Artist", durationMs = 180_000L, artworkUri = null,
        )
        val local = remote.copy(
            mediaAssetId = "local:1", providerKey = "local-mediastore",
            artworkUri = "content://media/cover",
        )
        assertEquals("remote:1", playlistRemoteRatingAssetId(
            listOf(local, remote), "opensubsonic:active",
        ))
        assertEquals(null, playlistRemoteRatingAssetId(
            listOf(local, remote), "opensubsonic:another",
        ))
        assertEquals(null, playlistRemoteRatingAssetId(
            listOf(local, remote, remote.copy(mediaAssetId = "remote:2")),
            "opensubsonic:active",
        ))
    }

    @Test fun universalGenreAsksForTextAndLegacyLocalGenreRemainsReadable() {
        val comparison = smartRuleNewComparison(SmartPlaylistRuleField.GENRE)
        assertEquals(SmartPlaylistRuleOperator.CONTAINS, comparison.operator)
        assertEquals("", comparison.textValue)
        assertEquals("music", smartConditionCategories.single {
            SmartPlaylistRuleField.GENRE in it.fields
        }.id)
        // Universal genre and local MediaStore genre are distinct sources,
        // both offered because both evaluator branches already exist.
        assertEquals("music", smartConditionCategories.single {
            SmartPlaylistRuleField.LOCAL_GENRE in it.fields
        }.id)
        val legacy = smartRuleNewComparison(SmartPlaylistRuleField.LOCAL_GENRE)
        assertEquals(SmartPlaylistRuleOperator.CONTAINS, legacy.operator)
    }

    @Test fun addingSuggestedRecordingPreservesMetadataAndPreventsDuplicates() {
        val existing = com.music.aria.data.listening.SavedCanonicalStaticPlaylist(
            id = "saved-1", name = "Minha playlist", recordingIds = listOf("rec-1"),
            description = "Descrição", sourceProviderKey = "local-mediastore",
            coverUri = "content://media/example",
        )
        val appended = appendSuggestedRecording(existing, "rec-2")
        assertEquals(listOf("rec-1", "rec-2"), appended.recordingIds)
        assertEquals(existing.description, appended.description)
        assertEquals(existing.coverUri, appended.coverUri)
        assertEquals(existing.sourceProviderKey, appended.sourceProviderKey)
        assertEquals(appended, appendSuggestedRecording(appended, "rec-2"))
    }

    @Test fun countOfSmartConditionsUsesNaturalPortugueseForZeroOneAndPlural() {
        assertEquals("0 condições", smartConditionCountLabel(0))
        assertEquals("1 condição", smartConditionCountLabel(1))
        assertEquals("2 condições", smartConditionCountLabel(2))
        assertEquals("1 condição configurada", smartConditionCountLabel(1, configured = true))
        assertEquals("2 condições configuradas", smartConditionCountLabel(2, configured = true))
    }

    @Test fun categoryRowsUseReadableNativeIconBadgesAndKeepTheirClickTarget() {
        var pressed = 0
        compose.setContent {
            PlaylistWizardNavigationList(listOf(
                PlaylistWizardNavOption(
                    title = "Músicas e metadados",
                    description = "Título e artista",
                    icon = Icons.Rounded.MusicNote,
                    onClick = { pressed++ },
                ),
            ))
        }
        // The native clickable SettingsRow merges its descendants for accessibility.
        // Inspect the unmerged tree to assert the actual icon badge is rendered.
        compose.onNodeWithTag(
            "playlist-category-icon-badge", useUnmergedTree = true,
        ).assertExists()
        compose.onNodeWithText("Músicas e metadados").performClick()
        compose.runOnIdle { assertEquals(1, pressed) }
    }

    @Test fun conditionCatalogIncludesSupportedLocalEvidenceFieldsExactlyOnce() {
        val all = smartConditionCategories.flatMap { it.fields }
        val library = smartConditionCategories.single { it.id == "library" }.fields
        val music = smartConditionCategories.single { it.id == "music" }.fields
        assertTrue(SmartPlaylistRuleField.LOCAL_FOLDER in library)
        assertTrue(SmartPlaylistRuleField.LOCAL_FILE_PATH in library)
        assertTrue(SmartPlaylistRuleField.LOCAL_GENRE in music)
        assertEquals(all.size, all.toSet().size)
    }

    @Test fun musicTabsPartitionEveryFieldWithoutSectionHeadersOrPills() {
        val category = smartConditionCategories.single { it.id == "music" }
        val tabs = smartConditionFieldTabs(category)
        assertEquals(listOf("Todos", "Identidade", "Créditos", "Organização"),
            tabs.map { it.label })
        assertEquals(category.fields, tabs.first().fields)
        val partition = tabs.drop(1).flatMap { it.fields }
        assertEquals(category.fields.size, partition.size)
        assertEquals(category.fields.toSet(), partition.toSet())
        assertEquals(emptyList<SmartConditionFieldTab>(),
            smartConditionFieldTabs(smartConditionCategories.single { it.id == "ratings" }))
    }

    @Test fun conditionEditorDisablesSaveForAnInvalidCalendarYear() {
        val rule = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(
            SmartPlaylistRule.Comparison(
                SmartPlaylistRuleField.TITLE, SmartPlaylistRuleOperator.IS_PRESENT,
            ),
        ))
        compose.setContent {
            SmartPlaylistV2WizardUi(
                name = "Teste", rule = rule, hasConfiguredRules = false,
                sort = SmartPlaylistV2Sort.TITLE_ASC, limit = "100", seed = "0",
                preview = null, loading = false, error = null,
                editingId = null, editingFilterId = null, savedDefinitions = emptyList(),
                onNameChange = {}, onRuleChange = {}, onSortChange = {},
                onLimitChange = {}, onSeedChange = {}, onPreview = {},
                onSave = {}, onSaveFilter = {}, onPreviewAction = null,
                currentPreviewQuery = null, onManage = {}, onBack = {},
            )
        }
        compose.onNodeWithText("Continuar").performClick()
        compose.onNodeWithTag("smart-playlist-wizard-list").performScrollToIndex(3)
        compose.onNodeWithText("Adicionar primeira condição").performClick()
        compose.onNodeWithText("Datas e lançamentos").performClick()
        compose.onNodeWithText("Ano de lançamento da edição").performClick()
        compose.onNodeWithContentDescription("Ano desta edição (ex.: 2024)")
            .performTextInput("999")
        compose.onNodeWithText("Adicionar condição").assertIsNotEnabled()
    }

    @Test fun conditionEditorRejectsValuesInvalidForTheRealV2RuleContract() {
        val year = SmartPlaylistRule.Comparison(
            SmartPlaylistRuleField.RELEASE_YEAR,
            SmartPlaylistRuleOperator.EQUAL,
            value = 999.0,
        )
        assertEquals(false, smartConditionDraftValid(year))
        assertTrue(smartConditionDraftValid(year.copy(value = 2024.0)))

        val days = SmartPlaylistRule.Comparison(
            SmartPlaylistRuleField.DAYS_SINCE_LAST_SKIP,
            SmartPlaylistRuleOperator.EQUAL,
            value = -1.0,
        )
        assertEquals(false, smartConditionDraftValid(days))
        assertTrue(smartConditionDraftValid(days.copy(value = 0.0)))

        val invalidText = SmartPlaylistRule.Comparison(
            SmartPlaylistRuleField.TITLE,
            SmartPlaylistRuleOperator.CONTAINS,
            textValue = "x".repeat(161),
        )
        assertEquals(false, smartConditionDraftValid(invalidText))
        assertTrue(smartConditionDraftValid(invalidText.copy(textValue = "Artista")))
    }

    @Test fun historyAndLibrarySubTabsCoverAvailableEvidenceWithoutDuplication() {
        // Only groups that have multiple meaningful evidence families get
        // subtabs. Do not fabricate library-state or offline predicates.
        for (id in listOf("history", "library")) {
            val category = smartConditionCategories.single { it.id == id }
            val tabs = smartConditionFieldTabs(category)
            assertTrue(tabs.size >= 3)
            assertEquals("Todos", tabs.first().label)
            assertEquals(category.fields, tabs.first().fields)
            val partition = tabs.drop(1).flatMap { it.fields }
            assertEquals(category.fields.size, partition.size)
            assertEquals(category.fields.toSet(), partition.toSet())
        }
        assertEquals(emptyList<SmartConditionFieldTab>(),
            smartConditionFieldTabs(smartConditionCategories.single { it.id == "audio" }))
    }

    @Test fun fieldTabsAndFlatRowsAreIndependentOfSectionHeadings() {
        var clicked = 0
        compose.setContent {
            androidx.compose.material3.MaterialTheme {
                androidx.compose.foundation.layout.Column {
                    PlaylistWizardFieldTabs(
                        smartConditionFieldTabs(smartConditionCategories.first()),
                        "all", onSelect = {},
                    )
                    PlaylistWizardFieldList(listOf(PlaylistWizardNavOption(
                        title = "Título da música",
                        description = "Palavras presentes no título",
                        icon = Icons.Rounded.MusicNote,
                        onClick = { clicked++ },
                    )))
                }
            }
        }
        compose.onNodeWithTag("playlist-field-search-tabs").assertExists()
        compose.onNodeWithTag("playlist-field-flat-list").assertExists()
        compose.onAllNodesWithTag("playlist-navigation-chevron").assertCountEquals(0)
        compose.onNodeWithText("Título da música").performClick()
        compose.runOnIdle { assertEquals(1, clicked) }
    }

    @Test fun conditionTabsReuseTheSearchUnderlineAndPreserveTabIdentity() {
        val tabs = smartConditionFieldTabs(smartConditionCategories.single { it.id == "music" })
        var selectedKey by mutableStateOf("all")
        compose.setContent {
            androidx.compose.material3.MaterialTheme {
                PlaylistWizardFieldTabs(tabs, selectedKey) { selectedKey = it }
            }
        }
        // Search's shared selected indicator (blue, underlined) belongs to
        // the category selector too. A second row of chips is not allowed.
        compose.onNodeWithTag("playlist-field-search-tabs").assertExists()
        compose.onAllNodesWithTag(
            "apple-selected-origin-indicator", useUnmergedTree = true,
        ).assertCountEquals(1)
        compose.onAllNodesWithTag("playlist-navigation-chevron").assertCountEquals(0)
        compose.onNodeWithText("CRÉDITOS").performScrollTo().performClick()
        compose.onNodeWithText("CRÉDITOS").assertIsSelected()
        compose.runOnIdle { assertEquals("credits", selectedKey) }
        compose.onAllNodesWithTag(
            "apple-selected-origin-indicator", useUnmergedTree = true,
        ).assertCountEquals(1)
        compose.onNodeWithText("ORGANIZAÇÃO").performScrollTo().performClick()
        compose.runOnIdle { assertEquals("organization", selectedKey) }
    }

    @Test fun secondaryPlaylistActionsAreExplicitNativeButtonsNotBareText() {
        var clicked = 0
        compose.setContent {
            PlaylistWizardSecondaryAction(label = "Escolher capa", onClick = { clicked++ })
        }
        compose.onNodeWithTag("playlist-wizard-secondary-button").assertExists()
        compose.onNodeWithText("Escolher capa").performClick()
        compose.runOnIdle { assertEquals(1, clicked) }
    }

    @Test fun playlistWizardUsesNativeSettingsContainersAndSearchSurface() {
        val rule = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(
            SmartPlaylistRule.Comparison(
                SmartPlaylistRuleField.TITLE, SmartPlaylistRuleOperator.IS_PRESENT,
            ),
        ))
        compose.setContent {
            SmartPlaylistV2WizardUi(
                name = "Nova", rule = rule, hasConfiguredRules = false, normalMode = false,
                sort = SmartPlaylistV2Sort.TITLE_ASC, limit = "100", seed = "0",
                preview = null, loading = false, error = null,
                editingId = null, editingFilterId = null, savedDefinitions = emptyList(),
                onNameChange = {}, onRuleChange = {}, onSortChange = {},
                onLimitChange = {}, onSeedChange = {}, onPreview = {},
                onSave = {}, onSaveFilter = {}, onPreviewAction = null,
                currentPreviewQuery = null, onManage = {}, onBack = {},
            )
        }
        // Choose the playlist type before selecting its playable sources.
        // The source options depend on whether the playlist is normal or smart.
        compose.onNodeWithTag("smart-playlist-wizard-list").performScrollToIndex(3)
        compose.onNodeWithText("Tipo de playlist").assertExists()
        compose.onNodeWithTag("playlist-kind-smart").assertIsSelected()
        compose.onNodeWithTag("smart-playlist-wizard-list").performScrollToIndex(4)
        compose.onNodeWithText("Fontes de origem").assertExists()
        compose.onNodeWithTag("playlist-source-selector").assertExists()
        compose.onNodeWithText("Continuar").performClick()
        compose.onNodeWithTag("smart-playlist-wizard-list").performScrollToIndex(3)
        compose.onNodeWithText("Adicionar primeira condição").performClick()
        compose.onNodeWithTag("native-detail-search-field").assertExists()
    }

    @Test fun normalOnlyCreationDisplaysTheFullWidthNormalTypeCardInsteadOfBareText() {
        val rule = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(
            SmartPlaylistRule.Comparison(
                SmartPlaylistRuleField.TITLE, SmartPlaylistRuleOperator.IS_PRESENT,
            ),
        ))
        compose.setContent {
            SmartPlaylistV2WizardUi(
                name = "Nova playlist", rule = rule, hasConfiguredRules = false,
                normalMode = true, normalOnlyCreation = true,
                sort = SmartPlaylistV2Sort.TITLE_ASC, limit = "100", seed = "0",
                preview = null, loading = false, error = null,
                editingId = null, editingFilterId = null, savedDefinitions = emptyList(),
                onNameChange = {}, onRuleChange = {}, onSortChange = {},
                onLimitChange = {}, onSeedChange = {}, onPreview = {},
                onSave = {}, onSaveFilter = {}, onPreviewAction = null,
                currentPreviewQuery = null, onManage = {}, onBack = {},
            )
        }
        compose.onNodeWithTag("smart-playlist-wizard-list").performScrollToIndex(3)
        compose.onNodeWithTag("playlist-kind-normal").assertExists().assertIsSelected()
        compose.onNodeWithTag("playlist-kind-smart").assertDoesNotExist()
        compose.onNodeWithText("Escolha suas músicas").assertExists()
    }

    @Test fun reviewDisplaysOnlyReturnedCanonicalPreviewMetadata() {
        val rule = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(
            SmartPlaylistRule.Comparison(
                SmartPlaylistRuleField.AUDIBLE_COMPLETIONS,
                SmartPlaylistRuleOperator.IS_PRESENT,
            ),
        ))
        val query = SmartPlaylistV2Query(rule, SmartPlaylistV2Sort.TITLE_ASC, 100)
        compose.setContent {
            SmartPlaylistV2WizardUi(
                name = "Favoritas",
                rule = rule, sort = query.sort, limit = "100", seed = "0",
                preview = listOf(V2DisplayRow("rec:verified", "Hurt", "NewJeans")),
                loading = false, error = null, editingId = null,
                editingFilterId = null, savedDefinitions = emptyList(),
                onNameChange = {}, onRuleChange = {},
                onSortChange = {}, onLimitChange = {}, onSeedChange = {},
                onPreview = {}, onSave = {}, onSaveFilter = {},
                onPreviewAction = null, currentPreviewQuery = query,
                onManage = {}, onBack = {},
            )
        }
        compose.onNodeWithText("Continuar").performClick()
        compose.onNodeWithText("Revisar playlist").performClick()
        compose.onNodeWithTag("smart-playlist-wizard-list").performScrollToIndex(5)
        compose.onNodeWithText("Hurt").assertExists()
        compose.onNodeWithText("NewJeans").assertExists()
    }

    @Test fun normalCatalogSelectionUsesSharedTrackRowAndPreservesRecordingId() {
        val rule = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(
            SmartPlaylistRule.Comparison(
                SmartPlaylistRuleField.TITLE,
                SmartPlaylistRuleOperator.IS_PRESENT,
            ),
        ))
        var selectedId: String? = null
        var browseType = CanonicalPlaylistBrowseType.TRACKS
        compose.setContent {
            SmartPlaylistV2WizardUi(
                name = "Nova playlist",
                rule = rule,
                normalMode = true,
                normalRows = listOf(V2DisplayRow("canonical:recording-25", "Faixa exata", "Artista real")),
                onToggleNormalTrack = { selectedId = it },
                onNormalBrowseTypeChange = { browseType = it },
                sort = SmartPlaylistV2Sort.TITLE_ASC, limit = "100", seed = "0",
                preview = null, loading = false, error = null,
                editingId = null, editingFilterId = null, savedDefinitions = emptyList(),
                onNameChange = {}, onRuleChange = {}, onSortChange = {},
                onLimitChange = {}, onSeedChange = {}, onPreview = {},
                onSave = {}, onSaveFilter = {}, onPreviewAction = null,
                currentPreviewQuery = null, onManage = {}, onBack = {},
            )
        }
        compose.onNodeWithText("Continuar").performClick()
        // A LazyColumn intentionally does not compose off-screen recording rows.
        compose.onNodeWithTag("smart-playlist-wizard-list").performScrollToIndex(3)
        compose.onNodeWithText("Faixa exata").performClick()
        compose.runOnIdle { assertEquals("canonical:recording-25", selectedId) }
        compose.onNodeWithTag("smart-playlist-wizard-list").performScrollToIndex(1)
        compose.onNodeWithText("Álbuns").performClick()
        compose.runOnIdle { assertEquals(CanonicalPlaylistBrowseType.ALBUMS, browseType) }
    }

    @Test fun normalPickerUsesNativeTrackGeometryAndAlbumCredit() {
        val rules = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(
            SmartPlaylistRule.Comparison(
                SmartPlaylistRuleField.TITLE, SmartPlaylistRuleOperator.IS_PRESENT,
            ),
        ))
        val album = CanonicalPlaylistBrowseGroup(
            "release:verified", "Bad Idea", CanonicalPlaylistBrowseType.ALBUMS,
            artworkRow = V2DisplayRow("recording:verified", "Bad Idea", "SAY MY NAME"),
        )
        var added = 0
        compose.setContent {
            SmartPlaylistV2WizardUi(
                name = "Minha playlist",
                rule = rules, normalMode = true,
                normalBrowseType = CanonicalPlaylistBrowseType.ALBUMS,
                normalGroups = listOf(album),
                onAddNormalAlbum = { added++ },
                sort = SmartPlaylistV2Sort.TITLE_ASC, limit = "100", seed = "0",
                preview = null, loading = false, error = null,
                editingId = null, editingFilterId = null, savedDefinitions = emptyList(),
                onNameChange = {}, onRuleChange = {}, onSortChange = {},
                onLimitChange = {}, onSeedChange = {}, onPreview = {},
                onSave = {}, onSaveFilter = {}, onPreviewAction = null,
                currentPreviewQuery = null, onManage = {}, onBack = {},
            )
        }
        compose.onNodeWithText("Continuar").performClick()
        compose.onNodeWithTag("smart-playlist-wizard-list").performScrollToIndex(2)
        compose.onNodeWithText("SAY MY NAME").assertExists()
        compose.onNodeWithTag("canonical-album-picker-release:verified").assertExists()
        compose.onNodeWithContentDescription("Adicionar álbum inteiro").performClick()
        compose.runOnIdle { assertEquals(1, added) }
    }

    @Test fun albumRowOffersBulkAddWithoutNavigatingToAlbum() {
        val rule = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(
            SmartPlaylistRule.Comparison(
                SmartPlaylistRuleField.TITLE,
                SmartPlaylistRuleOperator.IS_PRESENT,
            ),
        ))
        val album = CanonicalPlaylistBrowseGroup(
            "release:exact-1", "Get Up", CanonicalPlaylistBrowseType.ALBUMS,
        )
        var addedId: String? = null
        var openedId: String? = null
        compose.setContent {
            SmartPlaylistV2WizardUi(
                name = "Minha playlist", rule = rule, normalMode = true,
                normalBrowseType = CanonicalPlaylistBrowseType.ALBUMS,
                normalGroups = listOf(album),
                onAddNormalAlbum = { addedId = it.id },
                onNormalBrowseGroupChange = { openedId = it?.id },
                sort = SmartPlaylistV2Sort.TITLE_ASC, limit = "100", seed = "0",
                preview = null, loading = false, error = null,
                editingId = null, editingFilterId = null, savedDefinitions = emptyList(),
                onNameChange = {}, onRuleChange = {}, onSortChange = {},
                onLimitChange = {}, onSeedChange = {}, onPreview = {},
                onSave = {}, onSaveFilter = {}, onPreviewAction = null,
                currentPreviewQuery = null, onManage = {}, onBack = {},
            )
        }
        compose.onNodeWithText("Continuar").performClick()
        compose.onNodeWithText("Selecionadas: 0").assertExists()
        compose.onNodeWithTag("smart-playlist-wizard-list").performScrollToIndex(3)
        compose.onNodeWithContentDescription("Adicionar álbum inteiro").performClick()
        compose.runOnIdle {
            assertEquals("release:exact-1", addedId)
            assertEquals(null, openedId)
        }
    }

    @Test fun expandingAlbumKeepsItsRowAndRendersTracksNestedUnderIt() {
        val rule = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(
            SmartPlaylistRule.Comparison(
                SmartPlaylistRuleField.TITLE, SmartPlaylistRuleOperator.IS_PRESENT,
            ),
        ))
        val album = CanonicalPlaylistBrowseGroup(
            "release:newjeans", "Get Up", CanonicalPlaylistBrowseType.ALBUMS,
        )
        val expanded = mutableStateOf<CanonicalPlaylistBrowseGroup?>(null)
        compose.setContent {
            SmartPlaylistV2WizardUi(
                name = "Nova playlist", rule = rule, normalMode = true,
                normalBrowseType = CanonicalPlaylistBrowseType.ALBUMS,
                normalBrowseGroup = expanded.value, normalGroups = listOf(album),
                normalRows = if (expanded.value != null)
                    listOf(V2DisplayRow("recording:hurt", "Hurt", "NewJeans"))
                    else emptyList(),
                onNormalBrowseGroupChange = { expanded.value = it },
                sort = SmartPlaylistV2Sort.TITLE_ASC, limit = "100", seed = "0",
                preview = null, loading = false, error = null,
                editingId = null, editingFilterId = null, savedDefinitions = emptyList(),
                onNameChange = {}, onRuleChange = {}, onSortChange = {},
                onLimitChange = {}, onSeedChange = {}, onPreview = {},
                onSave = {}, onSaveFilter = {}, onPreviewAction = null,
                currentPreviewQuery = null, onManage = {}, onBack = {},
            )
        }
        compose.onNodeWithText("Continuar").performClick()
        compose.onNodeWithTag("smart-playlist-wizard-list").performScrollToIndex(3)
        compose.onNodeWithText("Get Up").performClick()
        compose.onNodeWithTag("smart-playlist-wizard-list").performScrollToIndex(4)
        compose.onNodeWithText("Hurt").assertExists()
        compose.onNodeWithText("Get Up").assertExists()
        compose.runOnIdle { assertEquals(album, expanded.value) }
    }

    @Test fun normalReviewShowsTrackAfterFiftyWithoutArtificialTruncation() {
        val rows = (1..81).map { index ->
            V2DisplayRow("rec-${index}", "Track ${index}", "Artist ${index}")
        }
        val rule = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(
            SmartPlaylistRule.Comparison(
                SmartPlaylistRuleField.TITLE,
                SmartPlaylistRuleOperator.IS_PRESENT,
            ),
        ))
        compose.setContent {
            SmartPlaylistV2WizardUi(
                name = "Todas as faixas",
                rule = rule,
                normalMode = true,
                normalSelectedIds = rows.map { it.id },
                normalSelectedRows = rows,
                sort = SmartPlaylistV2Sort.RATING_DESC,
                limit = "100", seed = "0",
                preview = null, loading = false, error = null,
                editingId = null, editingFilterId = null,
                savedDefinitions = emptyList(),
                onNameChange = {}, onRuleChange = {}, onSortChange = {},
                onLimitChange = {}, onSeedChange = {}, onPreview = {},
                onSave = {}, onSaveFilter = {}, onPreviewAction = null,
                currentPreviewQuery = null, onManage = {}, onBack = {},
            )
        }
        compose.onNodeWithText("Continuar").performClick()
        compose.onNodeWithText("Revisar playlist").performClick()
        compose.onNodeWithTag("smart-playlist-wizard-list").performScrollToIndex(83)
        compose.onNodeWithText("Track 81").assertExists()
        compose.onNodeWithText("Artist 81").assertExists()
    }

    @Test fun deletingSavedPlaylistRequiresExplicitConfirmation() {
        var confirmed = 0
        var cancelled = 0
        val isOpen = mutableStateOf(true)
        compose.setContent {
            if (isOpen.value) SmartPlaylistDeletionConfirmation(
                name = "Favoritas", isFilter = false,
                onCancel = { cancelled++; isOpen.value = false },
                onConfirm = { confirmed++; isOpen.value = false },
            )
        }
        compose.onNodeWithText("Excluir playlist?").assertExists()
        compose.runOnIdle { assertEquals(0, confirmed) }
        compose.onNodeWithText(
            org.robolectric.RuntimeEnvironment.getApplication()
                .getString(com.music.aria.R.string.cancel),
        ).performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(0, confirmed); assertEquals(1, cancelled) }
        compose.runOnIdle { isOpen.value = true }
        compose.onNodeWithText("Excluir definitivamente").performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(1, confirmed); assertEquals(1, cancelled) }
    }

    @Test fun existingNormalPlaylistOpensDedicatedEditPageInsteadOfNewPlaylistWizard() {
        compose.setContent {
            SmartPlaylistV2WizardUi(
                name = "Minha lista", description = "Faixas selecionadas",
                rule = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(
                    SmartPlaylistRule.Comparison(
                        SmartPlaylistRuleField.TITLE, SmartPlaylistRuleOperator.IS_PRESENT,
                    ),
                )),
                sort = SmartPlaylistV2Sort.TITLE_ASC,
                limit = "100", seed = "0", preview = null, loading = false,
                error = null, editingId = null, editingFilterId = null,
                savedDefinitions = emptyList(), onNameChange = {}, onRuleChange = {},
                onSortChange = {}, onLimitChange = {}, onSeedChange = {},
                onPreview = {}, onSave = {}, onSaveFilter = {},
                normalMode = true, editingNormalId = "normal-1",
                onPreviewAction = null, currentPreviewQuery = null,
                onManage = {}, onBack = {},
            )
        }
        compose.onNodeWithText("Editar playlist").assertExists()
        compose.onNodeWithText("Editar músicas").assertExists()
        compose.onNodeWithText("Nova playlist").assertDoesNotExist()
        compose.onNodeWithContentDescription("Mais opções").performClick()
        compose.onNodeWithText("Excluir playlist").performClick()
        compose.onNodeWithText("Excluir playlist normal?").assertExists()
    }

    @Test fun existingSmartPlaylistCanOpenNativeRuleEditorFromEditPage() {
        compose.setContent {
            SmartPlaylistV2WizardUi(
                name = "Automática",
                rule = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(
                    SmartPlaylistRule.Comparison(
                        SmartPlaylistRuleField.TITLE, SmartPlaylistRuleOperator.IS_PRESENT,
                    ),
                )),
                sort = SmartPlaylistV2Sort.TITLE_ASC,
                limit = "100", seed = "0", preview = null, loading = false,
                error = null, editingId = "smart-1", editingFilterId = null,
                savedDefinitions = emptyList(), onNameChange = {}, onRuleChange = {},
                onSortChange = {}, onLimitChange = {}, onSeedChange = {},
                onPreview = {}, onSave = {}, onSaveFilter = {},
                normalMode = false, onPreviewAction = null, currentPreviewQuery = null,
                onManage = {}, onBack = {},
            )
        }
        compose.onNodeWithText("Editar playlist").assertExists()
        compose.onNodeWithContentDescription("Mais opções").performClick()
        compose.onNodeWithText("Excluir playlist").performClick()
        compose.onNodeWithText("Excluir playlist inteligente?").assertExists()
        compose.onNodeWithText(
            org.robolectric.RuntimeEnvironment.getApplication()
                .getString(com.music.aria.R.string.cancel),
        ).performClick()
        compose.onNodeWithText("Editar regras").performClick()
        compose.onNodeWithText("Regras da playlist").assertExists()
    }

    @Test fun editingReusableFilterShowsOnlyPersistentFieldsAndNamesItsRuleEditor() {
        compose.setContent {
            SmartPlaylistV2WizardUi(
                name = "Filtro de avaliações",
                rule = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(
                    SmartPlaylistRule.Comparison(
                        SmartPlaylistRuleField.TITLE, SmartPlaylistRuleOperator.IS_PRESENT,
                    ),
                )),
                sort = SmartPlaylistV2Sort.TITLE_ASC,
                limit = "100", seed = "0", preview = null, loading = false,
                error = null, editingId = null, editingFilterId = "filter-1",
                savedDefinitions = emptyList(), onNameChange = {}, onRuleChange = {},
                onSortChange = {}, onLimitChange = {}, onSeedChange = {},
                onPreview = {}, onSave = {}, onSaveFilter = {},
                normalMode = false, onPreviewAction = null, currentPreviewQuery = null,
                onManage = {}, onBack = {},
            )
        }
        compose.onNodeWithText("Editar filtro").assertExists()
        compose.onNodeWithText("Nome do filtro").assertExists()
        compose.onNodeWithText("Nome da playlist").assertDoesNotExist()
        compose.onNodeWithText("Descrição (opcional)").assertDoesNotExist()
        compose.onNodeWithText("Editar regras").performClick()
        compose.onNodeWithText("Regras do filtro").assertExists()
        compose.onNodeWithText("Limite e ordenação").assertDoesNotExist()
    }


    @Test fun playlistCreatorThreeDotsUsesRootToolbarPlateAndKeepsFilterActions() {
        var manageCalls = 0
        compose.setContent {
            SmartPlaylistV2WizardUi(
                name = "",
                rule = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, emptyList()),
                hasConfiguredRules = false,
                sort = SmartPlaylistV2Sort.TITLE_ASC, limit = "100", seed = "0",
                preview = null, loading = false, error = null,
                editingId = null, editingFilterId = null,
                savedDefinitions = emptyList(),
                onNameChange = {}, onRuleChange = {}, onSortChange = {},
                onLimitChange = {}, onSeedChange = {}, onPreview = {},
                onSave = {}, onSaveFilter = {},
                onPreviewAction = null, currentPreviewQuery = null,
                onManage = { manageCalls++ }, onBack = {},
            )
        }
        compose.onNodeWithContentDescription("Mais opções").performClick()
        compose.onNodeWithTag("native-compact-overflow")
            .assertWidthIsEqualTo(com.music.aria.ui.components.APPLE_SETTINGS_SINGLE_ACTION_WIDTH)
        compose.onNodeWithText("Seus filtros").assertExists()
        compose.onNodeWithText("Salvar filtro").assertExists()
        compose.onNodeWithText("Salvar como filtro reutilizável").assertDoesNotExist()
        compose.onNodeWithText("Seus filtros").performClick()
        compose.runOnIdle { assertEquals(1, manageCalls) }
    }

    @Test fun sourceSelectorIsInlineOnCreationPageAndPreservesExactNavidromeId() {
        val selected = androidx.compose.runtime.mutableStateOf<String?>(null)
        val available = listOf(
            "local-mediastore", "opensubsonic:account-a", "opensubsonic:account-b",
        )
        compose.setContent {
            SmartPlaylistV2WizardUi(
                name = "Nova", rule = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, emptyList()),
                hasConfiguredRules = false, normalMode = true,
                sort = SmartPlaylistV2Sort.TITLE_ASC, limit = "100", seed = "0",
                preview = null, loading = false, error = null,
                editingId = null, editingFilterId = null, savedDefinitions = emptyList(),
                availableSourceKeys = available,
                normalSourceProviderKey = selected.value,
                onNormalSourceChange = { selected.value = it },
                onNameChange = {}, onRuleChange = {}, onSortChange = {},
                onLimitChange = {}, onSeedChange = {}, onPreview = {},
                onSave = {}, onSaveFilter = {}, onPreviewAction = null,
                currentPreviewQuery = null, onManage = {}, onBack = {},
            )
        }
        compose.onNodeWithTag("smart-playlist-wizard-list").performScrollToIndex(4)
        compose.onNodeWithTag("playlist-source-selector").assertExists()
        compose.onNodeWithTag("playlist-source-choice-list").assertDoesNotExist()
        compose.onNodeWithTag("playlist-source-selector").performClick()
        // The expanded list is nested in the wizard's LazyColumn. Account B
        // can start below the viewport; a coordinate click without scrolling
        // may hit the visible "Todas as fontes" row and select null instead.
        // Exercise the actual visible row, not a clipped semantic target.
        compose.waitForIdle()
        compose.onNodeWithTag("playlist-source-option-opensubsonic-account-b")
            .performScrollTo()
            .performClick()
        compose.runOnIdle {
            assertEquals("opensubsonic:account-b", selected.value)
        }
        compose.onNodeWithTag("playlist-source-choice-list").assertDoesNotExist()
        compose.onNodeWithContentDescription("Fonte selecionada: Navidrome 2").assertExists()
    }

    @Test fun onlineCreatorUsesOrdinaryReviewAndSecondInvocationStartsEmpty() {
        val host = PlaylistCreatorHostState().apply { open() }
        val saved = mutableListOf<SmartPlaylistV2Query>()
        compose.setContent {
            val request = host.request
            if (request.visible) androidx.compose.runtime.key(request.generation) {
                var rule by androidx.compose.runtime.remember {
                    mutableStateOf<SmartPlaylistRule>(SmartPlaylistRule.Group(
                        SmartPlaylistRuleJoin.ALL, emptyList(),
                    ))
                }
                var configured by androidx.compose.runtime.remember { mutableStateOf(false) }
                SmartPlaylistV2WizardUi(
                    name = "Sorteio", rule = rule, hasConfiguredRules = configured,
                    sort = SmartPlaylistV2Sort.RATING_DESC, limit = "1000", seed = "765",
                    preview = null, loading = false, error = null, editingId = null,
                    editingFilterId = null, savedDefinitions = emptyList(), onNameChange = {},
                    onSmartSourceChange = { source ->
                        val selected = smartRuleWithGlobalSource(rule, source, configured)
                        if (selected != null) { rule = editableSmartPlaylistRuleRoot(selected); configured = true }
                    },
                    onRuleChange = { rule = it; configured = true }, onSortChange = {},
                    onLimitChange = {}, onSeedChange = {}, onPreview = {},
                    onSave = {
                        saved += smartPlaylistWizardQuery(rule, configured, SmartPlaylistV2Sort.RATING_DESC, 1000, 765)
                        host.close(request.generation)
                    },
                    onSaveFilter = {}, onPreviewAction = null, currentPreviewQuery = null,
                    onManage = {}, onBack = { host.close(request.generation) },
                )
            }
        }
        compose.onNodeWithTag("smart-playlist-wizard-list").performScrollToIndex(4)
        compose.onNodeWithTag("playlist-source-selector").performClick()
        compose.onNodeWithTag("playlist-source-option-online-catalog").performScrollTo().performClick()
        compose.onNodeWithText("Identificar lançamentos de um backup Symfonium").assertDoesNotExist()
        compose.onNodeWithText("Continuar").performClick()
        compose.onNodeWithText("Regras da playlist").assertExists()
        compose.onNodeWithText("Nenhuma condição adicionada").assertExists()
        compose.onNodeWithText("Revisar playlist").performClick()
        compose.onNodeWithText("Revisar e criar").assertExists()
        compose.onNodeWithText("Criar playlist").performClick()
        compose.runOnIdle {
            assertEquals(SmartPlaylistV2Sort.STABLE_RANDOM, saved.single().sort)
            assertEquals(1000, saved.single().limit)
            host.open()
        }
        compose.onNodeWithText("Nova playlist").assertExists()
        compose.onNodeWithTag("smart-playlist-wizard-list").performScrollToIndex(4)
        compose.onNodeWithContentDescription("Fonte selecionada: Todas as fontes").assertExists()
        compose.onNodeWithText("Revisar e criar").assertDoesNotExist()
    }

    @Test fun existingSmartPlaylistCanExportReusableFilterWithoutLeavingEditFlow() {
        var exports = 0
        compose.setContent {
            SmartPlaylistV2WizardUi(
                name = "Minha inteligente",
                rule = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(
                    SmartPlaylistRule.Comparison(
                        SmartPlaylistRuleField.TITLE, SmartPlaylistRuleOperator.IS_PRESENT,
                    ),
                )),
                hasConfiguredRules = true, sort = SmartPlaylistV2Sort.TITLE_ASC,
                limit = "100", seed = "0", preview = null, loading = false,
                error = null, editingId = "smart-1", editingFilterId = null,
                savedDefinitions = emptyList(), onNameChange = {},
                onRuleChange = {}, onSortChange = {}, onLimitChange = {},
                onSeedChange = {}, onPreview = {}, onSave = {},
                onSaveFilter = { exports++ }, onPreviewAction = null,
                currentPreviewQuery = null, onManage = {}, onBack = {},
            )
        }
        compose.onNodeWithText("Editar playlist").assertExists()
        compose.onNodeWithContentDescription("Mais opções").performClick()
        compose.onNodeWithTag("native-compact-overflow")
            .assertWidthIsEqualTo(com.music.aria.ui.components.APPLE_SETTINGS_SINGLE_ACTION_WIDTH)
        compose.onNodeWithText("Salvar filtro").performClick()
        compose.runOnIdle { assertEquals(1, exports) }
        compose.onNodeWithText("Editar playlist").assertExists()
    }

    @Test fun newReusableFilterUsesExistingRuleEditorAndSavesWithoutPlaylistControls() {
        var saves = 0
        val rule = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(
            SmartPlaylistRule.Comparison(
                SmartPlaylistRuleField.TITLE, SmartPlaylistRuleOperator.IS_PRESENT,
            ),
        ))
        compose.setContent {
            SmartPlaylistV2WizardUi(
                name = "Só músicas",
                rule = rule, creatingFilter = true, hasConfiguredRules = true,
                sort = SmartPlaylistV2Sort.RATING_DESC,
                limit = "100", seed = "0", preview = null, loading = false,
                error = null, editingId = null, editingFilterId = null,
                savedDefinitions = emptyList(), onNameChange = {},
                onRuleChange = {}, onSortChange = {}, onLimitChange = {},
                onSeedChange = {}, onPreview = {}, onSave = {},
                onSaveFilter = { saves++ }, onPreviewAction = null,
                currentPreviewQuery = null, onManage = {}, onBack = {},
            )
        }
        compose.onNodeWithText("Novo filtro").assertExists()
        compose.onNodeWithText("Nome do filtro").assertExists()
        compose.onNodeWithText("Nome da playlist").assertDoesNotExist()
        compose.onNodeWithText("Descrição (opcional)").assertDoesNotExist()
        compose.onNodeWithText("Editar regras").performClick()
        compose.onNodeWithText("Regras do filtro").assertExists()
        compose.onNodeWithText("Concluir regras").performClick()
        compose.onNodeWithText("Salvar filtro").performClick()
        compose.runOnIdle { assertEquals(1, saves) }
    }

    @Test fun maximalDepthFilterRemainsValidWhenOpeningItsEditor() {
        var deep: SmartPlaylistRule = SmartPlaylistRule.Comparison(
            SmartPlaylistRuleField.TITLE, SmartPlaylistRuleOperator.IS_PRESENT,
        )
        repeat(8) { deep = SmartPlaylistRule.Not(deep) }
        SmartPlaylistV2Query(deep)
        assertEquals(deep, editableSmartPlaylistRuleRoot(deep))
    }

    @Test fun singleConditionOrNegatedFilterGetsEditableRootWithoutChangingMeaning() {
        val condition = SmartPlaylistRule.Comparison(
            SmartPlaylistRuleField.TITLE, SmartPlaylistRuleOperator.IS_PRESENT,
        )
        val negated = SmartPlaylistRule.Not(condition)
        assertEquals(
            SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(condition)),
            editableSmartPlaylistRuleRoot(condition),
        )
        assertEquals(
            SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(negated)),
            editableSmartPlaylistRuleRoot(negated),
        )
        val grouped = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ANY, listOf(
            condition, negated,
        ))
        assertEquals(grouped, editableSmartPlaylistRuleRoot(grouped))
    }

    @Test fun savedFilterActionsIncludeIntersectionUnionAndSafeNormalMode() {
        assertEquals(listOf(
            "Aplicar regras ao rascunho",
            "Combinar com o rascunho (E)",
            "Combinar com o rascunho (OU)",
            "Editar filtro", "Criar playlist com este filtro", "Excluir filtro",
        ), savedFilterActionsForDraft(false, null))
        assertEquals(listOf(
            "Editar filtro", "Criar playlist com este filtro", "Excluir filtro",
        ), savedFilterActionsForDraft(true, "normal-id"))
    }

    @Test fun savingExportedFilterKeepsPlaylistDraftWhileEditingFilterReturnsToManager() {
        assertEquals(false, shouldClosePlaylistDraftAfterSavingFilter(null, false))
        assertEquals(true, shouldClosePlaylistDraftAfterSavingFilter("filter-existing", false))
        assertEquals(true, shouldClosePlaylistDraftAfterSavingFilter(null, true))
    }

    @Test fun derivedPlaylistFromSavedFilterDoesNotInheritOriginalEditMode() {
        assertEquals(true, shouldOpenPlaylistAsEdit(
            initialPlaylistId = null, initialNormalPlaylistId = "normal-1",
            editorEpoch = 0, editingId = null, editingNormalId = null, editingFilterId = null,
        ))
        assertEquals(true, shouldOpenPlaylistAsEdit(
            initialPlaylistId = null, initialNormalPlaylistId = "normal-1",
            editorEpoch = 1, editingId = null, editingNormalId = "normal-1", editingFilterId = null,
        ))
        assertEquals(false, shouldOpenPlaylistAsEdit(
            initialPlaylistId = null, initialNormalPlaylistId = "normal-1",
            editorEpoch = 2, editingId = null, editingNormalId = null, editingFilterId = null,
        ))
        assertEquals(true, shouldOpenPlaylistAsEdit(
            initialPlaylistId = "smart-1", initialNormalPlaylistId = null,
            editorEpoch = 3, editingId = null, editingNormalId = null, editingFilterId = "filter-2",
        ))
    }

    @Test fun switchingEditorsRequiresConfirmationForExistingOrPopulatedDraft() {
        assertEquals(true, shouldConfirmReplacingDraft(
            editing = true, name = "", description = "", coverUri = null,
            selectedCount = 0, hasConfiguredRules = false,
        ))
        assertEquals(true, shouldConfirmReplacingDraft(
            editing = false, name = "", description = "", coverUri = null,
            selectedCount = 1, hasConfiguredRules = false,
        ))
        assertEquals(true, shouldConfirmReplacingDraft(
            editing = false, name = "", description = "", coverUri = "content://covers/1",
            selectedCount = 0, hasConfiguredRules = false,
        ))
        assertEquals(false, shouldConfirmReplacingDraft(
            editing = false, name = "", description = "", coverUri = null,
            selectedCount = 0, hasConfiguredRules = false,
        ))
    }

    @Test fun newPlaylistDoesNotClaimAnAutomaticPlaybackRule() {
        val placeholder = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(
            SmartPlaylistRule.Comparison(
                SmartPlaylistRuleField.AUDIBLE_COMPLETIONS,
                SmartPlaylistRuleOperator.GREATER_OR_EQUAL,
                1.0,
            ),
        ))
        compose.setContent {
            SmartPlaylistV2WizardUi(
                name = "Nova seleção",
                rule = placeholder, hasConfiguredRules = false,
                sort = SmartPlaylistV2Sort.RATING_DESC,
                limit = "100", seed = "0",
                preview = null, loading = false, error = null,
                editingId = null, editingFilterId = null,
                savedDefinitions = emptyList(),
                onNameChange = {}, onRuleChange = {},
                onSortChange = {}, onLimitChange = {}, onSeedChange = {},
                onPreview = {}, onSave = {}, onSaveFilter = {},
                onPreviewAction = null, currentPreviewQuery = null,
                onManage = {}, onBack = {},
            )
        }
        compose.onNodeWithText("Continuar").performClick()
        compose.onNodeWithText("Nenhuma condição adicionada").assertExists()
        // Scroll to the primary empty-state action on Robolectric's compact viewport.
        compose.onNodeWithTag("smart-playlist-wizard-list").performScrollToIndex(3)
        compose.onNodeWithText("Adicionar primeira condição", substring = true).performClick()
        compose.onNodeWithText("Adicionar condição").assertExists()
    }

    @Test fun editorStartsWithIdentityAndKeepsRuleEngineOutOfTheMainForm() {
        var previewRequests = 0
        val rule = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(
            SmartPlaylistRule.Comparison(
                SmartPlaylistRuleField.AUDIBLE_COMPLETIONS,
                SmartPlaylistRuleOperator.GREATER_OR_EQUAL,
                1.0,
            ),
        ))
        compose.setContent {
            SmartPlaylistV2WizardUi(
                name = "Só lançamentos",
                rule = rule,
                sort = SmartPlaylistV2Sort.RATING_DESC,
                limit = "100",
                seed = "0",
                preview = null,
                loading = false,
                error = null,
                editingId = null,
                editingFilterId = null,
                savedDefinitions = emptyList(),
                onNameChange = {},
                onRuleChange = {},
                onSortChange = {},
                onLimitChange = {},
                onSeedChange = {},
                onPreview = { previewRequests++ },
                onSave = {},
                onSaveFilter = {},
                onPreviewAction = null,
                currentPreviewQuery = null,
                onManage = {},
                onBack = {},
            )
        }
        compose.onNodeWithText("Nova playlist").assertExists()
        // Identity retains the real artwork; the editorial source summary
        // remains below the fold on Robolectric's compact test window.
        compose.onNodeWithTag("smart-playlist-wizard-list").performScrollToIndex(3)
        compose.onNodeWithText("Fontes de origem").assertExists()
        compose.onNodeWithText("Continuar").performClick()
        compose.onNodeWithText("Regras da playlist").assertExists()
        compose.onNodeWithText("Grupo 1").assertExists()
        compose.onNodeWithText("Revisar playlist").performClick()
        compose.onNodeWithText("Revisar e criar").assertExists()
        compose.onNodeWithTag("smart-playlist-wizard-list").performScrollToIndex(4)
        compose.onNodeWithText("Prévia").assertExists()
        compose.runOnIdle { assertEquals(1, previewRequests) }
        compose.onNodeWithText("Buscando músicas…").assertDoesNotExist()
        compose.onNodeWithText("Criar playlist").assertIsNotEnabled()
    }

    @Test fun playlistRatingPrefersExactRemoteAssetAndSafelyFallsBackToRecording() {
        val snapshot = CanonicalRatingDisplaySnapshot(
            byMediaAssetId = mapOf("active:1" to RatingDisplay(remoteValue = 5)),
            byRecordingId = mapOf("rec" to RatingDisplay(localValue = 4.0)),
        )
        assertEquals(5, V2DisplayRow("rec", "Faixa", "Artista",
            remoteMediaAssetId = "active:1").canonicalPlaylistRating(snapshot)?.remoteValue)
        assertEquals(4.0, V2DisplayRow("rec", "Faixa", "Artista",
            remoteMediaAssetId = "absent").canonicalPlaylistRating(snapshot)?.localValue)
        assertEquals(null, V2DisplayRow("unknown", "Faixa", "Artista",
            remoteMediaAssetId = "other-account:1").canonicalPlaylistRating(snapshot))
    }

    @Test fun playlistTrackRowShowsTrustedNativeAndRemoteStarsWithoutPerRowLookup() {
        compose.setContent {
            CompositionLocalProvider(LocalCanonicalRatingDisplay provides
                CanonicalRatingDisplaySnapshot(byRecordingId = mapOf(
                    "rated" to RatingDisplay(remoteValue = 5),
                ))) {
                CanonicalPlaylistTrackRow(
                    track = V2DisplayRow(id = "rated", title = "Faixa", artist = "Artista"),
                    onPlay = {},
                )
            }
        }
        compose.onNodeWithContentDescription("Avaliação: 5 de 5 estrelas", substring = true).assertExists()
    }

    @Test fun lastRuleCanBeDeletedWithNativeIconAndReturnsToUnconfiguredState() {
        val rule = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(
            SmartPlaylistRule.Comparison(
                SmartPlaylistRuleField.TITLE,
                SmartPlaylistRuleOperator.CONTAINS,
                textValue = "illit",
            ),
        ))
        var cleared = 0
        compose.setContent {
            SmartPlaylistV2WizardUi(
                name = "Nova", rule = rule, normalMode = false,
                sort = SmartPlaylistV2Sort.RATING_DESC, limit = "100", seed = "0",
                preview = null, loading = false, error = null,
                editingId = null, editingFilterId = null, savedDefinitions = emptyList(),
                onNameChange = {}, onRuleChange = {},
                onClearRules = { cleared++ },
                onSortChange = {}, onLimitChange = {}, onSeedChange = {},
                onPreview = {}, onSave = {}, onSaveFilter = {},
                onPreviewAction = null, currentPreviewQuery = null,
                onManage = {}, onBack = {},
            )
        }
        compose.onNodeWithText("Continuar").performClick()
        // The condition card follows the heading and join card in the LazyColumn.
        // Scroll it into the viewport before injecting a physical touch.
        compose.onNodeWithTag("smart-playlist-wizard-list").performScrollToIndex(2)
        compose.onNodeWithContentDescription("Excluir condição").performClick()
        compose.onNodeWithText("Excluir").performClick()
        compose.runOnIdle { assertEquals(1, cleared) }
    }

    @Test fun ruleGroupExpansionAndOptionsUseAccessibleIconsInsteadOfTextButtons() {
        val rule = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(
            SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(
                smartRuleNewComparison(SmartPlaylistRuleField.SOURCE_KIND)
            ), name = "Fonte"),
        ))
        compose.setContent {
            SmartPlaylistV2WizardUi(
                name = "Teste", rule = rule,
                sort = SmartPlaylistV2Sort.RATING_DESC, limit = "100", seed = "0",
                preview = null, loading = false, error = null,
                editingId = null, editingFilterId = null, savedDefinitions = emptyList(),
                onNameChange = {}, onRuleChange = {},
                onSortChange = {}, onLimitChange = {}, onSeedChange = {},
                onPreview = {}, onSave = {}, onSaveFilter = {},
                onPreviewAction = null, currentPreviewQuery = null,
                onManage = {}, onBack = {},
            )
        }
        compose.onNodeWithText("Continuar").performClick()
        compose.onNodeWithTag("smart-playlist-wizard-list").performScrollToIndex(2)
        compose.onNodeWithContentDescription("Expandir").performClick()
        compose.onNodeWithContentDescription("Recolher").assertExists()
        compose.onAllNodesWithText("Recolher").assertCountEquals(0)
        compose.onNodeWithText("Fonte").performClick()
        compose.onNodeWithTag("smart-playlist-wizard-list").performScrollToIndex(2)
        compose.onNodeWithContentDescription("Opções").assertExists()
        compose.onNodeWithContentDescription("Excluir condição").assertExists()
        compose.onAllNodesWithText("Opções").assertCountEquals(0)
    }

    @Test fun smartPreviewDoesNotOfferPlaybackOrQueueControlsDuringCreation() {
        val rule = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(
            smartRuleNewComparison(SmartPlaylistRuleField.SOURCE_KIND),
        ))
        val query = SmartPlaylistV2Query(rule)
        compose.setContent {
            SmartPlaylistV2WizardUi(
                name = "Teste", rule = rule,
                sort = query.sort, limit = "100", seed = "0",
                preview = listOf(V2DisplayRow("r1", "Música", "Artista")),
                loading = false, error = null,
                editingId = null, editingFilterId = null, savedDefinitions = emptyList(),
                onNameChange = {}, onRuleChange = {},
                onSortChange = {}, onLimitChange = {}, onSeedChange = {},
                onPreview = {}, onSave = {}, onSaveFilter = {},
                onPreviewAction = { _, _, _ -> error("Preview playback must be absent") },
                currentPreviewQuery = query, onManage = {}, onBack = {},
            )
        }
        compose.onNodeWithText("Continuar").performClick()
        compose.onNodeWithText("Revisar playlist").performClick()
        compose.onNodeWithTag("smart-playlist-wizard-list").performScrollToIndex(4)
        compose.onNodeWithText("Prévia").assertExists()
        compose.onNodeWithText("1 música encontrada").assertExists()
        compose.onNodeWithText("Prévia atualizada após aplicar regras, limite e ordenação.")
            .assertDoesNotExist()
        compose.onAllNodesWithText("Reproduzir").assertCountEquals(0)
        compose.onAllNodesWithText("Adicionar à fila").assertCountEquals(0)
    }

    @Test fun comparisonOptionsShowTheCurrentOperatorAsSelected() {
        val rule = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(
            SmartPlaylistRule.Comparison(
                SmartPlaylistRuleField.TITLE, SmartPlaylistRuleOperator.IS_PRESENT,
            ),
        ))
        compose.setContent {
            SmartPlaylistV2WizardUi(
                name = "Teste", rule = rule, hasConfiguredRules = false,
                sort = SmartPlaylistV2Sort.TITLE_ASC, limit = "100", seed = "0",
                preview = null, loading = false, error = null,
                editingId = null, editingFilterId = null, savedDefinitions = emptyList(),
                onNameChange = {}, onRuleChange = {}, onSortChange = {},
                onLimitChange = {}, onSeedChange = {}, onPreview = {},
                onSave = {}, onSaveFilter = {}, onPreviewAction = null,
                currentPreviewQuery = null, onManage = {}, onBack = {},
            )
        }
        compose.onNodeWithText("Continuar").performClick()
        compose.onNodeWithTag("smart-playlist-wizard-list").performScrollToIndex(3)
        compose.onNodeWithText("Adicionar primeira condição").performClick()
        compose.onNodeWithText("Músicas e metadados").performClick()
        compose.onNodeWithText("Título da música").performClick()
        compose.onNodeWithText("Comparação").performClick()
        // TITLE defaults to CONTAINS. The native operator picker should
        // expose which choice is currently active, not a set of blind rows.
        compose.onNodeWithTag("playlist-choice-option-Contém").assertIsSelected()
    }

    @Test fun nestedConditionGroupBackReturnsToItsParentRatherThanRuleRoot() {
        val inner = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(
            SmartPlaylistRule.Comparison(
                SmartPlaylistRuleField.TITLE, SmartPlaylistRuleOperator.IS_PRESENT,
            ),
        ), name = "Interno")
        val parent = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(
            inner,
            SmartPlaylistRule.Comparison(
                SmartPlaylistRuleField.ARTIST_DISPLAY, SmartPlaylistRuleOperator.IS_PRESENT,
            ),
        ), name = "Externo")
        val rule = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(parent))
        compose.setContent {
            SmartPlaylistV2WizardUi(
                name = "Teste", rule = rule,
                sort = SmartPlaylistV2Sort.TITLE_ASC, limit = "100", seed = "0",
                preview = null, loading = false, error = null,
                editingId = null, editingFilterId = null, savedDefinitions = emptyList(),
                onNameChange = {}, onRuleChange = {}, onSortChange = {},
                onLimitChange = {}, onSeedChange = {}, onPreview = {},
                onSave = {}, onSaveFilter = {}, onPreviewAction = null,
                currentPreviewQuery = null, onManage = {}, onBack = {},
            )
        }
        compose.onNodeWithText("Continuar").performClick()
        compose.onNodeWithText("Externo").performClick()
        // Group items are lazy; the second child can be outside the compact
        // test viewport until the enclosing LazyColumn is scrolled.
        compose.onNodeWithTag("smart-playlist-wizard-list").performScrollToIndex(4)
        compose.onNodeWithText("Condição 2").assertExists()
        compose.onNodeWithTag("smart-playlist-wizard-list").performScrollToIndex(3)
        compose.onNodeWithText("Condição 1").performClick()
        compose.onNodeWithText("Condição 2").assertDoesNotExist()
        compose.onNodeWithTag("apple-toolbar-back-button").performClick()
        compose.onNodeWithTag("smart-playlist-wizard-list").performScrollToIndex(4)
        compose.onNodeWithText("Condição 2").assertExists()
        // Save is navigation too; it must not jump over the parent group.
        compose.onNodeWithTag("smart-playlist-wizard-list").performScrollToIndex(3)
        compose.onNodeWithText("Condição 1").performClick()
        compose.onNodeWithText("Salvar grupo").performClick()
        compose.onNodeWithTag("smart-playlist-wizard-list").performScrollToIndex(4)
        compose.onNodeWithText("Condição 2").assertExists()
    }

    @Test fun reopeningAConditionCategoryStartsAtTopRatherThanAnOldScrollPosition() {
        val rule = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(
            SmartPlaylistRule.Comparison(
                SmartPlaylistRuleField.TITLE, SmartPlaylistRuleOperator.IS_PRESENT,
            ),
        ))
        compose.setContent {
            SmartPlaylistV2WizardUi(
                name = "Teste", rule = rule, hasConfiguredRules = false,
                sort = SmartPlaylistV2Sort.TITLE_ASC, limit = "100", seed = "0",
                preview = null, loading = false, error = null,
                editingId = null, editingFilterId = null, savedDefinitions = emptyList(),
                onNameChange = {}, onRuleChange = {}, onSortChange = {},
                onLimitChange = {}, onSeedChange = {}, onPreview = {},
                onSave = {}, onSaveFilter = {}, onPreviewAction = null,
                currentPreviewQuery = null, onManage = {}, onBack = {},
            )
        }
        compose.onNodeWithText("Continuar").performClick()
        compose.onNodeWithTag("smart-playlist-wizard-list").performScrollToIndex(3)
        compose.onNodeWithText("Adicionar primeira condição").performClick()
        compose.onNodeWithText("Músicas e metadados").performClick()
        // FIELDS has only search, tabs and a tall field-list item.
        // Swipe its content instead of scrolling to a nonexistent LazyColumn index.
        compose.onNodeWithTag("smart-playlist-wizard-list").performTouchInput { swipeUp() }
        compose.onNodeWithTag("apple-toolbar-back-button").performClick()
        compose.onNodeWithText("Músicas e metadados").performClick()
        // A new category visit is not a return from the editor; its title
        // and search field should be composed at the top again.
        compose.onNodeWithText("Músicas e metadados").assertExists()
        compose.onNodeWithContentDescription("Buscar nesta categoria").assertExists()
    }

    @Test fun categorySearchFindsOtherTabsWithoutKeepingAStaleTabFilter() {
        val rule = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(
            SmartPlaylistRule.Comparison(
                SmartPlaylistRuleField.TITLE, SmartPlaylistRuleOperator.IS_PRESENT,
            ),
        ))
        compose.setContent {
            SmartPlaylistV2WizardUi(
                name = "Teste", rule = rule, hasConfiguredRules = false,
                sort = SmartPlaylistV2Sort.TITLE_ASC, limit = "100", seed = "0",
                preview = null, loading = false, error = null,
                editingId = null, editingFilterId = null, savedDefinitions = emptyList(),
                onNameChange = {}, onRuleChange = {}, onSortChange = {},
                onLimitChange = {}, onSeedChange = {}, onPreview = {},
                onSave = {}, onSaveFilter = {}, onPreviewAction = null,
                currentPreviewQuery = null, onManage = {}, onBack = {},
            )
        }
        compose.onNodeWithText("Continuar").performClick()
        compose.onNodeWithTag("smart-playlist-wizard-list").performScrollToIndex(3)
        compose.onNodeWithText("Adicionar primeira condição").performClick()
        compose.onNodeWithText("Músicas e metadados").performClick()
        compose.onNodeWithText("CRÉDITOS").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Buscar nesta categoria")
            .performTextInput("gênero")
        // Switching into all-fields search must not remount the editing
        // field and close the keyboard while the user is still typing.
        compose.onNodeWithContentDescription("Buscar nesta categoria").assertIsFocused()
        // Search belongs to the entire category, not to the old sub-tab.
        compose.onNodeWithText("Gênero musical").assertExists()
    }

    @Test fun categorySearchDoesNotTurnBackNavigationIntoGlobalSearchResults() {
        val rule = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(
            SmartPlaylistRule.Comparison(
                SmartPlaylistRuleField.TITLE, SmartPlaylistRuleOperator.IS_PRESENT,
            ),
        ))
        compose.setContent {
            SmartPlaylistV2WizardUi(
                name = "Teste", rule = rule, hasConfiguredRules = false,
                sort = SmartPlaylistV2Sort.TITLE_ASC, limit = "100", seed = "0",
                preview = null, loading = false, error = null,
                editingId = null, editingFilterId = null, savedDefinitions = emptyList(),
                onNameChange = {}, onRuleChange = {}, onSortChange = {},
                onLimitChange = {}, onSeedChange = {}, onPreview = {},
                onSave = {}, onSaveFilter = {}, onPreviewAction = null,
                currentPreviewQuery = null, onManage = {}, onBack = {},
            )
        }
        compose.onNodeWithText("Continuar").performClick()
        compose.onNodeWithTag("smart-playlist-wizard-list").performScrollToIndex(3)
        compose.onNodeWithText("Adicionar primeira condição").performClick()
        compose.onNodeWithText("Músicas e metadados").performClick()
        compose.onNodeWithContentDescription("Buscar nesta categoria")
            .performTextInput("avaliação")
        compose.onNodeWithText("Nenhuma condição encontrada.").assertExists()
        compose.onNodeWithTag("apple-toolbar-back-button").performClick()

        // The field search is local to its category. It must not become
        // a global query on the preceding category-selection page.
        compose.onNodeWithTag("playlist-category-grid").assertExists()
        compose.onNodeWithText("Avaliações").assertExists()
        compose.onNodeWithText("Avaliação em estrelas").assertDoesNotExist()
    }

    @Test fun editingComparisonPickerKeepsChoiceRowsWithoutNavigationChevrons() {
        var selected: String? = null
        var closed = false
        compose.setContent {
            androidx.compose.material3.MaterialTheme {
                WizardChoiceDialog(
                    title = "Comparar por",
                    options = listOf("Contém", "Não contém"),
                    label = { it },
                    onChosen = { selected = it },
                    onClose = { closed = true },
                )
            }
        }
        compose.onAllNodesWithTag("playlist-navigation-chevron").assertCountEquals(0)
        // Choose the tappable native row, not its unmerged text descendant.
        // ModalBottomSheet's test window can intercept simulated pointer taps.
        // Invoke the row's declared accessibility click, not its text child.
        compose.onNodeWithTag("playlist-choice-option-Não contém")
            .performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle {
            assertEquals("Não contém", selected)
            assertTrue(closed)
        }
    }

    @Test fun globalConditionSearchReturnsToItsResultsAfterOpeningAnEditor() {
        val rule = SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(
            SmartPlaylistRule.Comparison(
                SmartPlaylistRuleField.TITLE, SmartPlaylistRuleOperator.IS_PRESENT,
            ),
        ))
        compose.setContent {
            SmartPlaylistV2WizardUi(
                name = "Teste", rule = rule, hasConfiguredRules = false,
                sort = SmartPlaylistV2Sort.TITLE_ASC, limit = "100", seed = "0",
                preview = null, loading = false, error = null,
                editingId = null, editingFilterId = null, savedDefinitions = emptyList(),
                onNameChange = {}, onRuleChange = {}, onSortChange = {},
                onLimitChange = {}, onSeedChange = {}, onPreview = {},
                onSave = {}, onSaveFilter = {}, onPreviewAction = null,
                currentPreviewQuery = null, onManage = {}, onBack = {},
            )
        }
        compose.onNodeWithText("Continuar").performClick()
        compose.onNodeWithTag("smart-playlist-wizard-list").performScrollToIndex(3)
        compose.onNodeWithText("Adicionar primeira condição").performClick()
        compose.onNodeWithContentDescription("Buscar condições")
            .performTextInput("Avaliação em estrelas")
        // The query is also accessible as editable text. Target the one
        // actual result row rather than an ambiguous onNodeWithText match.
        compose.onAllNodesWithTag("playlist-field-row")[0].performClick()
        compose.onNodeWithTag("apple-toolbar-back-button").performClick()

        // Returning must preserve the search scope and query, not fall into
        // the initial "Músicas e metadados" field tabs.
        compose.onNodeWithText("Adicionar condição").assertExists()
        // The query and result both contain the same title; text-only lookup
        // matches two nodes. Assert the actual search-result surface instead.
        compose.onNodeWithContentDescription("Buscar condições").assertExists()
        compose.onAllNodesWithTag("playlist-field-row").assertCountEquals(1)
        compose.onNodeWithText("Músicas e metadados").assertDoesNotExist()
    }

    @Test fun conditionCatalogAddsOnlyTheSelectedFieldAndPreservesExistingGroup() {
        val original = SmartPlaylistRule.Comparison(
            SmartPlaylistRuleField.TITLE,
            SmartPlaylistRuleOperator.CONTAINS,
            textValue = "shy",
        )
        val state = mutableStateOf<SmartPlaylistRule>(
            SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(
                SmartPlaylistRule.Group(SmartPlaylistRuleJoin.ALL, listOf(original)),
            )),
        )
        compose.setContent {
            SmartPlaylistV2WizardUi(
                name = "Teste",
                rule = state.value,
                sort = SmartPlaylistV2Sort.RATING_DESC,
                limit = "100",
                seed = "0",
                preview = null,
                loading = false,
                error = null,
                editingId = null,
                editingFilterId = null,
                savedDefinitions = emptyList(),
                onNameChange = {},
                onRuleChange = { state.value = it },
                onSortChange = {},
                onLimitChange = {},
                onSeedChange = {},
                onPreview = {},
                onSave = {},
                onSaveFilter = {},
                onPreviewAction = null,
                currentPreviewQuery = null,
                onManage = {},
                onBack = {},
            )
        }
        compose.onNodeWithText("Continuar").performClick()
        compose.onNodeWithText("Grupo 1").performClick()
        compose.onNodeWithTag("smart-playlist-wizard-list").performScrollToIndex(3)
        compose.onNodeWithText("Adicionar condição").performClick()
        compose.onNodeWithText("Adicionar condição").assertExists()
        // This category used to be offscreen because GROUP's scroll index
        // was retained in the newly opened CATEGORIES page.
        compose.onNodeWithText("Músicas e metadados").assertExists()
        compose.onNodeWithText("Músicas e metadados").performClick()
        compose.onNodeWithText("Título da música").performClick()
        compose.onNodeWithContentDescription("Texto a comparar").performTextInput("novo")
        compose.onNodeWithText("Adicionar condição").performClick()
        compose.runOnIdle {
            val root = state.value as SmartPlaylistRule.Group
            val group = root.children.single() as SmartPlaylistRule.Group
            assertEquals(original, group.children.first())
            assertEquals(SmartPlaylistRule.Comparison(
                SmartPlaylistRuleField.TITLE,
                SmartPlaylistRuleOperator.CONTAINS,
                textValue = "novo",
            ), group.children.last())
        }
    }
}
