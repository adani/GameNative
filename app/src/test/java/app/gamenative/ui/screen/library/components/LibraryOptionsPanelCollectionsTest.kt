package app.gamenative.ui.screen.library.components

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import app.gamenative.PrefManager
import app.gamenative.data.SteamCollection
import app.gamenative.ui.enums.AppFilter
import app.gamenative.ui.enums.PaneType
import app.gamenative.ui.enums.SortOption
import app.gamenative.ui.theme.PluviaTheme
import java.util.EnumSet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [29])
class LibraryOptionsPanelCollectionsTest {
    @get:Rule val compose = createComposeRule()

    @Before
    fun setUp() {
        PrefManager.init(ApplicationProvider.getApplicationContext())
    }

    @Test
    fun expandingSteamCollectionsShowsSortedItemsAndUncategorizedWithCountAndHandlesClick() {
        val toggled = mutableListOf<String>()
        render(
            steamCollections = listOf(
                SteamCollection(id = "rpg", name = "RPGs", appIds = setOf(292030)),
                SteamCollection(id = "fav", name = "Favorites", appIds = setOf(440, 570)),
            ),
            steamCollectionCounts = mapOf(
                "fav" to 2,
                "rpg" to 1,
                SteamCollection.ID_UNCATEGORIZED to 3,
            ),
            onSteamCollectionToggle = { toggled += it },
        )

        compose.onNodeWithText("Steam collections", ignoreCase = true)
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)

        val favorites = compose.onNodeWithText("Favorites").performScrollTo().assertIsDisplayed()
        val rpgs = compose.onNodeWithText("RPGs").performScrollTo().assertIsDisplayed()
        val uncategorized = compose.onNodeWithText("Uncategorized").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("3").performScrollTo().assertIsDisplayed()

        val favTop = favorites.fetchSemanticsNode().boundsInRoot.top
        val rpgTop = rpgs.fetchSemanticsNode().boundsInRoot.top
        val uncatTop = uncategorized.fetchSemanticsNode().boundsInRoot.top
        assertTrue(favTop < rpgTop && rpgTop < uncatTop)

        uncategorized.performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf(SteamCollection.ID_UNCATEGORIZED), toggled)
    }

    @Test
    fun selectedUncategorizedStartsExpandedAndClearInvokesCallback() {
        var cleared = 0
        render(
            steamCollections = listOf(
                SteamCollection(id = "fav", name = "Favorites", appIds = setOf(440)),
            ),
            selectedSteamCollectionIds = setOf(SteamCollection.ID_UNCATEGORIZED),
            steamCollectionCounts = mapOf(
                "fav" to 1,
                SteamCollection.ID_UNCATEGORIZED to 5,
            ),
            onClearSteamCollections = { cleared++ },
        )

        compose.onNodeWithText("Uncategorized")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsSelected()
        compose.onNodeWithText("Clear")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(1, cleared)
    }

    @Test
    fun emptySteamCollectionsStillShowsUncategorizedWithCount() {
        render(
            steamCollections = emptyList(),
            steamCollectionCounts = mapOf(SteamCollection.ID_UNCATEGORIZED to 4),
        )

        compose.onNodeWithText("Steam collections", ignoreCase = true)
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText("Uncategorized").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("4").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun nullSteamCollectionsShowsLoadingInsteadOfUncategorized() {
        render(
            steamCollections = null,
            steamCollectionCounts = emptyMap(),
        )

        compose.onNodeWithText("Steam collections", ignoreCase = true)
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText("Loading collections…").performScrollTo().assertIsDisplayed()
        compose.onNode(hasText("Uncategorized")).assertDoesNotExist()
    }

    @Test
    fun expandingCuratedListsDoesNotShowUncategorized() {
        render(
            steamCollections = listOf(
                SteamCollection(id = "fav", name = "Favorites", appIds = setOf(440)),
            ),
            curatedLists = listOf(
                SteamCollection(id = "curated:4-3", name = "4:3 games", appIds = setOf(730)),
            ),
            curatedListCounts = mapOf("curated:4-3" to 1),
        )

        compose.onNodeWithText("Steam curated lists", ignoreCase = true)
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText("4:3 games").performScrollTo().assertIsDisplayed()
        compose.onNode(hasText("Uncategorized")).assertDoesNotExist()
    }

    private fun render(
        steamCollections: List<SteamCollection>? = emptyList(),
        selectedSteamCollectionIds: Set<String> = emptySet(),
        steamCollectionCounts: Map<String, Int> = emptyMap(),
        onSteamCollectionToggle: (String) -> Unit = {},
        onClearSteamCollections: () -> Unit = {},
        curatedLists: List<SteamCollection>? = emptyList(),
        selectedCuratedListIds: Set<String> = emptySet(),
        curatedListCounts: Map<String, Int> = emptyMap(),
    ) {
        compose.setContent {
            PluviaTheme {
                LibraryOptionsPanel(
                    isOpen = true,
                    onDismiss = {},
                    selectedFilters = EnumSet.noneOf(AppFilter::class.java),
                    onFilterChanged = {},
                    currentSortOption = SortOption.NAME_ASC,
                    onSortOptionChanged = {},
                    currentView = PaneType.GRID_HERO,
                    onViewChanged = {},
                    steamCollections = steamCollections,
                    selectedSteamCollectionIds = selectedSteamCollectionIds,
                    steamCollectionCounts = steamCollectionCounts,
                    skippedDynamicCollections = false,
                    isSteamConnected = true,
                    hasSteamCredentials = true,
                    isOffline = false,
                    onSteamCollectionToggle = onSteamCollectionToggle,
                    onClearSteamCollections = onClearSteamCollections,
                    curatedLists = curatedLists,
                    selectedCuratedListIds = selectedCuratedListIds,
                    curatedListCounts = curatedListCounts,
                    onCuratedListToggle = {},
                    onClearCuratedLists = {},
                )
            }
        }
    }
}
