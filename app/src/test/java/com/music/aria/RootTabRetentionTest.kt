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
        assertTrue(rootBranch.contains("TAB_HOME ->"))
        assertTrue(rootBranch.contains("TAB_EXPLORE ->"))
        assertTrue(rootBranch.contains("TAB_SEARCH ->"))
        assertTrue(rootBranch.contains("else -> LibraryScreen("))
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
