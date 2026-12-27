package app.gamenative.steam

import app.gamenative.data.SteamCollection

object SteamCollectionFilter {
    sealed interface Matcher {
        val isActive: Boolean
        fun matches(appId: Int): Boolean

        data object AllowAll : Matcher {
            override val isActive: Boolean = false
            override fun matches(appId: Int): Boolean = true
        }

        data class ByMembership(
            val includedAppIds: Set<Int>,
            val categorizedAppIds: Set<Int>? = null,
        ) : Matcher {
            override val isActive: Boolean = true
            override fun matches(appId: Int): Boolean =
                appId in includedAppIds || (categorizedAppIds != null && appId !in categorizedAppIds)
        }
    }

    /** True = keep the app. Fail-open: not-loaded or effectively-empty selection shows everything. */
    fun passes(
        appId: Int,
        selectedIds: Set<String>,
        collections: List<SteamCollection>?,
        includeUncategorized: Boolean = false,
    ): Boolean = compile(selectedIds, collections, includeUncategorized).matches(appId)

    fun passesAll(appId: Int, first: Matcher, second: Matcher): Boolean =
        first.matches(appId) && second.matches(appId)

    fun compile(
        selectedIds: Set<String>,
        collections: List<SteamCollection>?,
        includeUncategorized: Boolean = false,
    ): Matcher {
        if (collections == null || selectedIds.isEmpty()) return Matcher.AllowAll
        val uncategorizedSelected = includeUncategorized && SteamCollection.ID_UNCATEGORIZED in selectedIds
        val selected = collections.filter { it.id in selectedIds }
        if (selected.isEmpty() && !uncategorizedSelected) return Matcher.AllowAll
        return Matcher.ByMembership(
            includedAppIds = buildSet { selected.forEach { addAll(it.appIds) } },
            categorizedAppIds = if (uncategorizedSelected) {
                buildSet { collections.forEach { addAll(it.appIds) } }
            } else {
                null
            },
        )
    }

    fun visibleCollectionCounts(
        collections: List<SteamCollection>?,
        visibleAppIds: Collection<Int>,
        preHiddenAppIds: Collection<Int>,
        hiddenCollectionId: String = SteamCollection.ID_HIDDEN,
        includeUncategorized: Boolean = false,
    ): Map<String, Int> {
        if (collections == null) return emptyMap()
        return buildMap {
            collections.forEach { collection ->
                val appIds = if (collection.id == hiddenCollectionId) preHiddenAppIds else visibleAppIds
                put(collection.id, appIds.count { it in collection.appIds })
            }
            if (includeUncategorized) {
                val categorizedAppIds = buildSet { collections.forEach { addAll(it.appIds) } }
                put(SteamCollection.ID_UNCATEGORIZED, visibleAppIds.count { it !in categorizedAppIds })
            }
        }
    }

    data class Reconciliation(val cleaned: Set<String>, val removedAny: Boolean)

    fun reconcile(
        selectedIds: Set<String>,
        collections: List<SteamCollection>?,
        includeUncategorized: Boolean = false,
    ): Reconciliation {
        if (collections == null) return Reconciliation(selectedIds, removedAny = false)
        val present = collections.mapTo(HashSet()) { it.id }
        if (includeUncategorized) present.add(SteamCollection.ID_UNCATEGORIZED)
        val cleaned = selectedIds.filterTo(LinkedHashSet()) { it in present }
        return Reconciliation(cleaned, removedAny = cleaned.size != selectedIds.size)
    }
}
