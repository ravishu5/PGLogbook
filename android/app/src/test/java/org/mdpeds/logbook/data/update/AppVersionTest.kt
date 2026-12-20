package org.mdpeds.logbook.data.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mdpeds.logbook.ui.update.releaseNotes

class AppVersionTest {
    private fun release(tag: String, vararg assets: String, prerelease: Boolean = false) =
        GithubRelease(tag, "## What's Changed\n* Fix by @x\n\n**Full Changelog**: https://x", prerelease = prerelease,
            assets = assets.map { GithubAsset(it, "https://example.org/$it", 1234) })

    @Test fun versionCodesMatchTheGradleFormula() {
        assertEquals(10100, AppVersion.codeOf("1.1.0"))
        assertEquals(10203, AppVersion.codeOf("v1.2.3"))
        assertEquals(20000, AppVersion.codeOf("2.0.0-demo"))
        assertNull(AppVersion.codeOf("1.2"))
        assertNull(AppVersion.codeOf("1.100.0"))
    }

    @Test fun picksOnlyNewerStableReleaseWithTheRightApk() {
        val newer = AppVersion.pick(release("v1.2.0", "PGLogbook.apk", "PGLogbook-demo.apk"), "PGLogbook-demo.apk", current = 10100)
        assertEquals("1.2.0", newer?.versionName)
        assertEquals("https://example.org/PGLogbook-demo.apk", newer?.downloadUrl)
        assertNull(AppVersion.pick(release("v1.1.0", "PGLogbook.apk"), "PGLogbook.apk", current = 10100))
        assertNull(AppVersion.pick(release("v1.0.9", "PGLogbook.apk"), "PGLogbook.apk", current = 10100))
        assertNull(AppVersion.pick(release("v1.2.0", "PGLogbook-demo.apk"), "PGLogbook.apk", current = 10100))
        assertNull(AppVersion.pick(release("v1.2.0", "PGLogbook.apk", prerelease = true), "PGLogbook.apk", current = 10100))
    }

    @Test fun releaseNotesDropGithubBoilerplate() {
        assertEquals("What's Changed\n* Fix by @x", releaseNotes("## What's Changed\n* Fix by @x\n\n**Full Changelog**: https://x"))
        assertNull(releaseNotes("  "))
    }
}
