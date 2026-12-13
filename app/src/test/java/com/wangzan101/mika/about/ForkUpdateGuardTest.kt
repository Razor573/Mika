package com.wangzan101.mika.about

import com.wangzan101.mika.download.DownloadUrls
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Fork guard tests proving the fork cannot auto-download or fetch upstream wangzan101/Mika APKs
 * and that upstream's 3db8acd sidebar update button & auto-update remain disabled.
 */
class ForkUpdateGuardTest {
    private val mirrors = listOf(UpdateMirror("m", "GhFast", "https://ghfast.top/"))
    private val forkApk = "https://github.com/Razor573/Mika/releases/download/v0.1.62/Mika-v0.1.62.apk"
    private val upstreamApk = "https://github.com/wangzan101/Mika/releases/download/v0.1.62/Mika-v0.1.62.apk"

    @Test fun linksTargetForkRepoNotUpstream() {
        assertTrue(MikaLinks.REPO == "https://github.com/Razor573/Mika")
        assertTrue(MikaLinks.RELEASES == "https://github.com/Razor573/Mika/releases")
        assertTrue(MikaLinks.LATEST_RELEASE_API == "https://api.github.com/repos/Razor573/Mika/releases/latest")
        assertFalse(MikaLinks.REPO.contains("wangzan101/Mika", ignoreCase = true))
        assertFalse(MikaLinks.LATEST_RELEASE_API.contains("wangzan101/Mika", ignoreCase = true))
    }

    @Test fun autoUpdateAndSidebarButtonAreDisabled() {
        val release = ReleaseInfo(
            version = "0.1.62",
            name = "Mika 0.1.62",
            notes = "",
            date = "2026-12-13",
            pageUrl = "https://github.com/Razor573/Mika/releases/tag/v0.1.62",
            apkUrl = forkApk,
        )
        assertFalse(ForkUpdateGuard.AUTO_UPDATE_ENABLED)
        assertFalse(ForkUpdateGuard.SIDEBAR_UPDATE_BUTTON_ENABLED)
        assertFalse(ForkUpdateGuard.allowAutoFetch(release))
        assertFalse(ForkUpdateGuard.allowSidebarUpdate(release))
    }

    @Test fun rejectsUpstreamApksDirectlyAndThroughMirrors() {
        ApkIntegrity.requireOfficialUrl(forkApk)
        ApkIntegrity.requireTrustedDownloadUrl(forkApk, forkApk, mirrors)
        ApkIntegrity.requireTrustedDownloadUrl("https://ghfast.top/$forkApk", forkApk, mirrors)

        rejects { ApkIntegrity.requireOfficialUrl(upstreamApk) }
        rejects { ApkIntegrity.requireTrustedDownloadUrl(upstreamApk, upstreamApk, mirrors) }
        rejects { ApkIntegrity.requireTrustedDownloadUrl("https://ghfast.top/$upstreamApk", upstreamApk, mirrors) }
        rejects { DownloadUrls.requireRelease(upstreamApk, ".apk") }
        rejects { DownloadUrls.requireTrusted(upstreamApk, upstreamApk, mirrors, ".apk") }
        rejects { DownloadUrls.requireTrusted("https://ghfast.top/$upstreamApk", upstreamApk, mirrors, ".apk") }
    }

    private fun rejects(block: () -> Unit) {
        try {
            block()
            fail("expected rejection of upstream APK URL")
        } catch (_: IllegalArgumentException) {
        }
    }
}
