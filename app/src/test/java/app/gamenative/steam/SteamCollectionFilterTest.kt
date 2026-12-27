package app.gamenative.steam

import app.gamenative.data.SteamCollection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SteamCollectionFilterTest {
    private val favorites = SteamCollection("fav", "Favorites", setOf(440, 570))
    private val shooters = SteamCollection("sht", "Shooters", setOf(730))
    private val all = listOf(favorites, shooters)

    @Test fun notLoadedShowsAll() =
        assertTrue(SteamCollectionFilter.passes(999, setOf("fav"), collections = null))

    @Test fun emptySelectionShowsAll() =
        assertTrue(SteamCollectionFilter.passes(999, emptySet(), all))

    @Test fun unionMatchAcrossSelected() {
        val sel = setOf("fav", "sht")
        assertTrue(SteamCollectionFilter.passes(440, sel, all))
        assertTrue(SteamCollectionFilter.passes(730, sel, all))
        assertFalse(SteamCollectionFilter.passes(999, sel, all))
    }

    @Test fun selectionAllDeletedShowsAll() {
        // selected id no longer exists in collections -> effective selection empty -> show all
        assertTrue(SteamCollectionFilter.passes(999, setOf("gone"), all))
    }

    @Test fun reconcileDropsMissingIds() {
        val r = SteamCollectionFilter.reconcile(setOf("fav", "gone"), all)
        assertEquals(setOf("fav"), r.cleaned)
        assertTrue(r.removedAny)
    }

    @Test fun reconcileNoChangeWhenAllPresent() {
        val r = SteamCollectionFilter.reconcile(setOf("fav"), all)
        assertEquals(setOf("fav"), r.cleaned)
        assertFalse(r.removedAny)
    }

    @Test fun reconcileSkippedWhenNotLoaded() {
        // not loaded -> don't drop anything (avoid wiping a valid selection before data arrives)
        val r = SteamCollectionFilter.reconcile(setOf("fav"), collections = null)
        assertEquals(setOf("fav"), r.cleaned)
        assertFalse(r.removedAny)
    }

    @Test fun compileAllowAllForFailOpenCases() {
        assertFalse(SteamCollectionFilter.compile(setOf("fav"), collections = null).isActive)
        assertFalse(SteamCollectionFilter.compile(emptySet(), all).isActive)
        assertFalse(SteamCollectionFilter.compile(setOf("gone"), all).isActive)
        assertEquals(SteamCollectionFilter.Matcher.AllowAll, SteamCollectionFilter.compile(setOf("fav"), collections = null))
        assertEquals(SteamCollectionFilter.Matcher.AllowAll, SteamCollectionFilter.compile(emptySet(), all))
        assertEquals(SteamCollectionFilter.Matcher.AllowAll, SteamCollectionFilter.compile(setOf("gone"), all))
    }

    @Test fun compileUnionsSelectedCollections() {
        val favOnly = SteamCollectionFilter.compile(setOf("fav"), all)
        assertTrue(favOnly.isActive)
        assertTrue(favOnly.matches(440))
        assertTrue(favOnly.matches(570))
        assertFalse(favOnly.matches(730))

        val both = SteamCollectionFilter.compile(setOf("fav", "sht"), all)
        assertTrue(both.isActive)
        assertTrue(both.matches(440))
        assertTrue(both.matches(570))
        assertTrue(both.matches(730))
        assertFalse(both.matches(999))

        val uncategorized = SteamCollectionFilter.compile(
            setOf(SteamCollection.ID_UNCATEGORIZED),
            all,
            includeUncategorized = true,
        )
        assertTrue(uncategorized.isActive)
    }

    @Test fun uncategorizedAloneKeepsOnlyAppsNotInAnyCollectionIncludingHidden() {
        val hidden = SteamCollection(SteamCollection.ID_HIDDEN, "Hidden", setOf(880))
        val collections = listOf(favorites, shooters, hidden)
        val sel = setOf(SteamCollection.ID_UNCATEGORIZED)

        assertTrue(SteamCollectionFilter.passes(999, sel, collections, includeUncategorized = true))
        assertFalse(SteamCollectionFilter.passes(440, sel, collections, includeUncategorized = true))
        assertFalse(SteamCollectionFilter.passes(730, sel, collections, includeUncategorized = true))
        assertFalse(SteamCollectionFilter.passes(880, sel, collections, includeUncategorized = true))
    }

    @Test fun uncategorizedUnionsWithNamedCollection() {
        val sel = setOf(SteamCollection.ID_UNCATEGORIZED, "sht")

        assertTrue(SteamCollectionFilter.passes(999, sel, all, includeUncategorized = true))
        assertTrue(SteamCollectionFilter.passes(730, sel, all, includeUncategorized = true))
        assertFalse(SteamCollectionFilter.passes(440, sel, all, includeUncategorized = true))
    }

    @Test fun uncategorizedWithEmptyCollectionsKeepsAllApps() {
        val sel = setOf(SteamCollection.ID_UNCATEGORIZED)
        assertTrue(SteamCollectionFilter.passes(440, sel, emptyList(), includeUncategorized = true))
        assertTrue(SteamCollectionFilter.passes(999, sel, emptyList(), includeUncategorized = true))
    }

    @Test fun uncategorizedWithNullCollectionsFailsOpen() {
        val sel = setOf(SteamCollection.ID_UNCATEGORIZED)
        assertEquals(
            SteamCollectionFilter.Matcher.AllowAll,
            SteamCollectionFilter.compile(sel, collections = null, includeUncategorized = true),
        )
        assertTrue(SteamCollectionFilter.passes(440, sel, collections = null, includeUncategorized = true))
    }

    @Test fun includeUncategorizedFalseIgnoresUncategorizedId() {
        val sel = setOf(SteamCollection.ID_UNCATEGORIZED)
        assertEquals(
            SteamCollectionFilter.Matcher.AllowAll,
            SteamCollectionFilter.compile(sel, all, includeUncategorized = false),
        )
        assertTrue(SteamCollectionFilter.passes(440, sel, all, includeUncategorized = false))

        val r = SteamCollectionFilter.reconcile(sel, all, includeUncategorized = false)
        assertEquals(emptySet<String>(), r.cleaned)
        assertTrue(r.removedAny)
    }

    @Test fun reconcilePreservesUncategorizedWhenEnabledAndDropsDeletedIds() {
        val r = SteamCollectionFilter.reconcile(
            setOf(SteamCollection.ID_UNCATEGORIZED, "gone"),
            all,
            includeUncategorized = true,
        )
        assertEquals(setOf(SteamCollection.ID_UNCATEGORIZED), r.cleaned)
        assertTrue(r.removedAny)

        val emptyCollectionsRecon = SteamCollectionFilter.reconcile(
            setOf(SteamCollection.ID_UNCATEGORIZED),
            emptyList(),
            includeUncategorized = true,
        )
        assertEquals(setOf(SteamCollection.ID_UNCATEGORIZED), emptyCollectionsRecon.cleaned)
        assertFalse(emptyCollectionsRecon.removedAny)
    }

    @Test fun visibleCollectionCountsKeepHiddenCollectionFullButExcludeHiddenElsewhere() {
        val hidden = SteamCollection(SteamCollection.ID_HIDDEN, "Hidden", setOf(440, 570))
        val favorites = SteamCollection("fav", "Favorites", setOf(440, 570, 730))

        val counts = SteamCollectionFilter.visibleCollectionCounts(
            collections = listOf(hidden, favorites),
            visibleAppIds = listOf(440, 730), // 570 is hidden and filtered out by default
            preHiddenAppIds = listOf(440, 570, 730),
        )

        assertEquals(2, counts[SteamCollection.ID_HIDDEN]) // full count, includes the hidden game
        assertEquals(2, counts["fav"]) // excludes the hidden game, so the badge matches the list
        assertFalse(SteamCollection.ID_UNCATEGORIZED in counts)
    }

    @Test fun visibleCollectionCountsUncategorizedCountsOnlyVisibleUncategorizedApps() {
        val hidden = SteamCollection(SteamCollection.ID_HIDDEN, "Hidden", setOf(570, 880))
        val favorites = SteamCollection("fav", "Favorites", setOf(440))

        val counts = SteamCollectionFilter.visibleCollectionCounts(
            collections = listOf(hidden, favorites),
            visibleAppIds = listOf(440, 999, 1000),
            preHiddenAppIds = listOf(440, 570, 880, 999, 1000),
            includeUncategorized = true,
        )

        assertEquals(2, counts[SteamCollection.ID_UNCATEGORIZED])

        val emptyCounts = SteamCollectionFilter.visibleCollectionCounts(
            collections = emptyList(),
            visibleAppIds = listOf(440, 999),
            preHiddenAppIds = listOf(440, 570, 999),
            includeUncategorized = true,
        )
        assertEquals(2, emptyCounts[SteamCollection.ID_UNCATEGORIZED])
    }

    @Test fun visibleCollectionCountsAreEmptyWhenCollectionsNotLoaded() {
        assertEquals(
            emptyMap<String, Int>(),
            SteamCollectionFilter.visibleCollectionCounts(null, listOf(440), listOf(440), includeUncategorized = true),
        )
    }

    @Test fun passesAllRequiresMembershipInEveryActiveGroup() {
        val first = SteamCollectionFilter.compile(setOf("fav"), all)
        val curated = listOf(SteamCollection("cur", "Curated", setOf(570, 730)))
        val second = SteamCollectionFilter.compile(setOf("cur"), curated)
        assertTrue(SteamCollectionFilter.passesAll(570, first, second))
        assertFalse(SteamCollectionFilter.passesAll(440, first, second))
    }

    @Test fun passesAllIntersectsUncategorizedSteamMatcherWithCuratedMatcher() {
        val steamMatcher = SteamCollectionFilter.compile(
            setOf(SteamCollection.ID_UNCATEGORIZED),
            all,
            includeUncategorized = true,
        )
        val curated = listOf(SteamCollection("cur", "Curated", setOf(440, 999)))
        val curatedMatcher = SteamCollectionFilter.compile(setOf("cur"), curated)

        assertTrue(SteamCollectionFilter.passesAll(999, steamMatcher, curatedMatcher))
        assertFalse(SteamCollectionFilter.passesAll(440, steamMatcher, curatedMatcher))
        assertFalse(SteamCollectionFilter.passesAll(1000, steamMatcher, curatedMatcher))
    }

    @Test fun passesAllIgnoresInactiveGroups() {
        val first = SteamCollectionFilter.compile(setOf("fav"), all)
        val allowAll = SteamCollectionFilter.Matcher.AllowAll
        assertTrue(SteamCollectionFilter.passesAll(440, first, allowAll))
        assertFalse(SteamCollectionFilter.passesAll(999, first, allowAll))
        assertTrue(SteamCollectionFilter.passesAll(999, allowAll, allowAll))
    }
}
