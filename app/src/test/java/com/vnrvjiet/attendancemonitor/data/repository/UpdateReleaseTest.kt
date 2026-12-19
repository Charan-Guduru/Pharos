package com.vnrvjiet.attendancemonitor.data.repository

import com.vnrvjiet.attendancemonitor.data.model.GitHubAsset
import com.vnrvjiet.attendancemonitor.data.model.GitHubRelease
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UpdateReleaseTest {
    private val apk = GitHubAsset("app-release.apk", "https://github.com/example/app/releases/download/v1.1.0/app-release.apk")

    @Test
    fun explicitCodeTakesPrecedenceOverVersionName() {
        val release = GitHubRelease("v1.1.0", "Pharos (10)", "Notes", listOf(apk))
        assertEquals(10, parseGitHubRelease(release, "1.0.10", 10)?.versionCode)
        val tagWithCode = release.copy(tagName = "v1.1.0 (11)", name = null)
        assertEquals(11, parseGitHubRelease(tagWithCode, "1.0.10", 10)?.versionCode)
    }

    @Test
    fun publishedTagFallbackComparesNumericComponentsWithOptionalMetadata() {
        val release = GitHubRelease("v1.0.10", null, null, listOf(apk))
        val update = parseGitHubRelease(release, "1.0.7", 7)
        assertEquals(8, update?.versionCode)
        assertEquals("", update?.releaseNotes)
        assertEquals(11, parseGitHubRelease(release, "1.1.0", 11)?.versionCode)
    }

    @Test
    fun malformedVersionOrMissingTrustedApkCannotOfferAnUpdate() {
        val release = GitHubRelease("v1.1.0", null, null, listOf(apk))
        assertNull(parseGitHubRelease(release.copy(tagName = "v1.beta.99"), "1.0.10", 10))
        assertNull(parseGitHubRelease(release.copy(name = "Pharos (99999999999)"), "1.0.10", 10))
        assertNull(parseGitHubRelease(release.copy(assets = null), "1.0.10", 10))
        val invalid = apk.copy(downloadUrl = "https://example.org/app-release.apk")
        assertNull(parseGitHubRelease(release.copy(assets = listOf(invalid)), "1.0.10", 10))
    }
}
