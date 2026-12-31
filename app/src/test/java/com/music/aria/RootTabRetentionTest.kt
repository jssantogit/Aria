package com.music.aria

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** Guard the actual root route and search reset ownership, not just tab selection. */
class RootTabRetentionTest {
    private val root by lazy {
        generateSequence(File(requireNotNull(System.getProperty("user.dir"))).canonicalFile) { it.parentFile }
            .first { File(it, "app/src/main/java/com/music/aria/MainActivity.kt").isFile }
    }

    @Test fun saveableRootStateOutlivesAnimatedPageSlots() {
        val activity = File(root, "app/src/main/java/com/music/aria/MainActivity.kt").readText()
        val holder = activity.indexOf("val rootTabStates = rememberSaveableStateHolder()")
        val animated = activity.indexOf("targetState = pageRouteKey")
        val roots = activity.indexOf("rootTabStates.SaveableStateProvider(key)")
        assertTrue(holder >= 0 && holder < animated && animated < roots)
        val rootBranch = activity.substring(roots).substringBefore("// A detail route can be selected")
        fun assertTab(route: String, content: String, screen: String) {
            assertTrue("Missing route for $content", rootBranch.contains("$route -> $content()"))
            val declaration = "val $content:"
            val start = activity.indexOf(declaration)
            assertTrue("Missing content for $route", start in 0 until animated)
            val indent = activity.substring(0, start).substringAfterLast('\n')
            val body = activity.substring(start, animated).substringBefore("\n$indent}")
            assertTrue("$content must render $screen", body.contains("$screen("))
        }
        assertTab("TAB_HOME", "homeTabContent", "HomeScreen")
        assertTab("TAB_EXPLORE", "exploreTabContent", "ExploreScreen")
        assertTab("TAB_SEARCH", "searchTabContent", "SearchScreen")
        assertTab("else", "libraryTabContent", "LibraryScreen")
    }

    @Test fun searchResetIsConsumedAndExistingQueryIsNotClearedOnReturn() {
        val activity = File(root, "app/src/main/java/com/music/aria/MainActivity.kt").readText()
        assertTrue(activity.contains("startingTab == TAB_SEARCH || viewModel.query.value.isBlank()"))
        val search = File(root, "sharedUi/src/jvmSharedMain/kotlin/com/music/aria/ui/screens/SearchScreen.kt").readText()
        assertTrue(search.contains("appliedScrollReset by rememberSaveable"))
        assertTrue(search.contains("scrollResetTrigger != appliedScrollReset"))
        assertTrue(search.contains("appliedScrollReset = scrollResetTrigger"))
    }
}
