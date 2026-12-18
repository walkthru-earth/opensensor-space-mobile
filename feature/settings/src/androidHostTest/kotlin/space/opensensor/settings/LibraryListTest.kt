package space.opensensor.settings

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The bundled notice files of the Third-party notices sheet, read from the source folder. How the
 * sheet reads and lays out a library list is in `LibraryListParseTest` of `commonTest`.
 */
class LibraryListTest {
    private val notices = File("src/commonMain/composeResources/files/notices")

    /** index.txt names real, non-empty files, and every file in the folder is in it. */
    @Test
    fun theNoticeIndexListsEveryBundledLibraryNotice() {
        val dir = File(notices, "libraries")
        val index = parseNoticeIndex(File(dir, "index.txt").readText())
        assertTrue(index.any { it.id == "org.maplibre.nativeffi" } && index.any { it.id == "@protomaps/basemaps" })
        val listed = index.flatMap { it.files }
        listed.forEach { assertTrue(File(dir, it).length() > 0, "$it is missing or empty") }
        val present = dir.walkTopDown().filter { it.isFile && it.name != "index.txt" }.map { it.relativeTo(dir).invariantSeparatorsPath }.toSet()
        assertEquals(present, listed.toSet())
    }

    /** MapLibre Native's own notice, BSD-2-Clause with its copyright lines, ships in both apps. */
    @Test
    fun theMapLibreNativeNoticeIsBundled() {
        val text = File(notices, "libraries/org.maplibre.nativeffi/maplibre-native.md").readText()
        assertTrue("Copyright (c) 2021 MapLibre contributors" in text)
        assertTrue("Redistributions in binary form must reproduce the above copyright" in text)
    }

    /** Skia's BSD notice and those of the libraries Skiko links into the iOS app ship with Skiko's line. */
    @Test
    fun theSkikoNativeNoticesAreBundled() {
        val dir = File(notices, "libraries")
        val skiko = parseNoticeIndex(File(dir, "index.txt").readText()).single { it.id == "org.jetbrains.skiko" }
        val names = skiko.files.map { it.substringAfterLast('/') }
        listOf("skia-LICENSE", "harfbuzz-COPYING", "icu-LICENSE", "libpng-LICENSE", "libjpeg-turbo-LICENSE.md", "libwebp-COPYING", "expat-COPYING", "zlib-LICENSE", "dng_sdk-LICENSE", "piex-LICENSE")
            .forEach { assertTrue(it in names, "$it is not on the Skiko line") }
        assertTrue("Copyright (c) 2011 Google Inc." in File(dir, "org.jetbrains.skiko/skia-LICENSE").readText())
    }

    /** The Rust standard library notices are HTML, shown as text with their licence texts kept. */
    @Test
    fun anHtmlNoticeIsShownAsText() {
        val path = "org.maplibre.nativeffi/rust-std.html"
        val text = noticeAsText(path, File(notices, "libraries/$path").readText())
        assertFalse('<' in text.substringBefore("Out-of-tree"), "markup is left in the head of the text")
        assertTrue(text.startsWith("Copyright notices for The Rust Standard Library"), text.take(80))
        assertTrue("hashbrown" in text)
        assertTrue("Permission is hereby granted, free of charge" in text)
    }
}
