package com.pythonrunner.app.update

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ReleasesTest {
    private fun release(
        tag: String, at: String, pre: Boolean = '-' in tag, draft: Boolean = false,
        name: String = "PythonRunner-$tag.apk",
        url: String = "https://github.com/kodai1350-alt/Android-Python/releases/download/$tag/$name",
    ) = """{"tag_name":"$tag","published_at":"$at","prerelease":$pre,"draft":$draft,"assets":[
        {"name":"askbot.py","size":1,"browser_download_url":"x"},
        {"name":"$name","size":58,"digest":"sha256:abc","browser_download_url":"$url"}]}"""

    private fun list(vararg releases: String) = releases.joinToString(",", "[", "]")

    private val published = list(
        release("v0.6.0-node5", "2026-12-25T00:00:00Z"), release("v0.6.0-node4", "2026-11-13T02:48:48Z"),
        release("v0.2.4", "2026-10-23T00:00:00Z"),
    )

    @Test fun offersTheNewestLaterVersion() {
        val found = Releases.newer(published, "0.6.0-node4")
        assertEquals(
            Release("v0.6.0-node5", "2026-12-25T00:00:00Z", "https://github.com/kodai1350-alt/Android-Python/releases/download/v0.6.0-node5/PythonRunner-v0.6.0-node5.apk", 58, "abc"),
            found,
        )
    }

    @Test fun nothingForTheNewestOrAnUnpublishedBuild() {
        assertNull(Releases.newer(published, "0.6.0-node5"))
        assertNull(Releases.newer(published, "0.1.0-dev"))
    }

    @Test fun trialsAreOnlyForThoseWhoRunOne() {
        assertNull(Releases.newer(published, "0.2.4"))
        assertEquals("v0.7.0", Releases.newer(list(release("v0.7.0", "2027-01-01T00:00:00Z"), release("v0.2.4", "2026-10-23T00:00:00Z")), "0.2.4")?.tag)
    }

    @Test fun aVersionTooOldForTheListIsStillUpdated() {
        assertEquals("v0.6.0-node5", Releases.newer(published, "0.3.0-test1")?.tag)
    }

    @Test fun ignoresDraftsAndFilesFromElsewhere() {
        val json = list(
            release("v9.0.0-a", "2027-01-01T00:00:00Z", draft = true),
            release("v9.0.0-b", "2027-01-01T00:00:00Z", url = "https://example.com/x.apk"),
            release("v../../x", "2027-01-01T00:00:00Z"),
            release("v0.6.0-node4", "2026-11-13T02:48:48Z"),
        )
        assertNull(Releases.newer(json, "0.6.0-node4"))
    }
}
