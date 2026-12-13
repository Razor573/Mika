package com.wangzan101.mika.settings.ui

import com.wangzan101.mika.core.cap.phone.OperatingPace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class AppPaceScreenLogicTest {
    @Test
    fun resolveAppPaceListModeDistinguishesLoadingEmptyAndContent() {
        assertEquals(AppPaceListMode.Loading, resolveAppPaceListMode(null))
        assertEquals(AppPaceListMode.Empty, resolveAppPaceListMode(emptyMap()))
        assertEquals(
            AppPaceListMode.Content,
            resolveAppPaceListMode(mapOf("com.example.shop" to OperatingPace.HUMAN)),
        )
    }

    @Test
    fun sortedAppPaceItemsOrdersByDisplayNameAndFallsBackToPackage() {
        val installed = listOf(
            "com.z.alpha" to "Alpha",
            "com.a.zeta" to "zeta",
            "com.m.beta" to "Beta",
            "com.blank.label" to "   ",
        )
        val overrides = mapOf(
            "com.a.zeta" to OperatingPace.FAST,
            "com.z.alpha" to OperatingPace.HUMAN,
            "com.m.beta" to OperatingPace.STANDARD,
            "com.blank.label" to OperatingPace.HUMAN,
            "com.uninstalled.app" to OperatingPace.STANDARD,
        )

        val sorted = sortedAppPaceItems(overrides, installed)
        assertEquals(
            listOf("Alpha", "Beta", "com.blank.label", "com.uninstalled.app", "zeta"),
            sorted.map { it.label },
        )
        assertEquals(
            listOf("com.z.alpha", "com.m.beta", "com.blank.label", "com.uninstalled.app", "com.a.zeta"),
            sorted.map { it.packageName },
        )
    }

    @Test
    fun filterAppPaceCandidatesExcludesConfiguredTrimsQueryAndSortsByName() {
        val installed = listOf(
            "com.example.zeta" to "zeta",
            "com.example.bank" to "SafeBank",
            "com.example.chat" to "ChatHub",
            "com.example.alpha" to "Alpha",
        )
        val already = setOf("com.example.chat")

        assertEquals(
            listOf("com.example.alpha", "com.example.bank", "com.example.zeta"),
            filterAppPaceCandidates(installed, already, "   ").map { it.first },
        )
        assertEquals(
            listOf("com.example.bank"),
            filterAppPaceCandidates(installed, already, "  .BANK ").map { it.first },
        )
        assertEquals(
            listOf("com.example.alpha"),
            filterAppPaceCandidates(installed, already, "alpha").map { it.first },
        )
        assertTrue(filterAppPaceCandidates(installed, already, "ChatHub").isEmpty())
    }

    @Test
    fun appPaceSaverPersistsOffCallerThreadAndKeepsLatestAcrossCancellation() {
        val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "app-pace-saver-test") }
        val dispatcher = executor.asCoroutineDispatcher()
        try {
            val callerThread = Thread.currentThread().name
            val persistThreads = mutableListOf<String>()
            val persisted = mutableListOf<Map<String, OperatingPace>>()
            val firstStarted = CountDownLatch(1)
            val releaseFirst = CountDownLatch(1)
            val allDone = CountDownLatch(2)

            val saver = AppPaceSaver(
                persist = { snapshot ->
                    val count = synchronized(persisted) {
                        persistThreads.add(Thread.currentThread().name)
                        persisted.add(snapshot)
                        persisted.size
                    }
                    if (count == 1) {
                        firstStarted.countDown()
                        assertTrue(releaseFirst.await(5, TimeUnit.SECONDS))
                    }
                    allDone.countDown()
                },
                ioDispatcher = dispatcher,
            )

            val scope = CoroutineScope(Job())
            val first = mapOf("com.a" to OperatingPace.HUMAN)
            val stale = mapOf("com.a" to OperatingPace.STANDARD)
            val latest = mapOf("com.b" to OperatingPace.FAST)

            saver.enqueue(scope, first)
            assertTrue(firstStarted.await(5, TimeUnit.SECONDS))
            saver.enqueue(scope, stale)
            saver.enqueue(scope, latest)
            scope.cancel()
            releaseFirst.countDown()

            assertTrue(allDone.await(5, TimeUnit.SECONDS))
            assertTrue(persistThreads.all { it != callerThread })
            assertEquals(listOf(first, latest), persisted)
        } finally {
            dispatcher.close()
        }
    }
}
