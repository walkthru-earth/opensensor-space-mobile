package space.opensensor.settings

import space.opensensor.designsystem.DocumentSection
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The Third-party notices sheet reads the library list the AboutLibraries plugin generates for each
 * app (build-logic LibraryNotices.kt). The build's checkLibraryNotices fails for a library without a
 * licence or its notices. These tests cover how the sheet reads and lays out such a list.
 */
class LibraryListTest {
    private val notices = File("src/commonMain/composeResources/files/notices")

    // The shape of aboutlibraries.json from AboutLibraries 15.3.0, trimmed to the fields read here.
    private val sample = """
        {"libraries":[
          {"uniqueId":"org.maplibre.nativeffi:maplibre-native-ffi","artifactVersion":"0.202611.0","name":"MapLibre Native FFI","licenses":["BSD-2-Clause"]},
          {"uniqueId":"androidx.core:core","artifactVersion":"1.17.0","name":"Core","licenses":["Apache-2.0"]},
          {"uniqueId":"com.google.android.gms:play-services-base","artifactVersion":"18.1.0","name":"","licenses":["ASDKL"]},
          {"uniqueId":"@protomaps/basemaps","artifactVersion":"5.7.2","name":"Protomaps basemaps","licenses":["BSD-3-Clause"]}
        ],"licenses":{
          "Apache-2.0":{"name":"Apache License 2.0","spdxId":"Apache-2.0","url":"https://www.apache.org/licenses/LICENSE-2.0","content":"Apache text"},
          "BSD-2-Clause":{"name":"BSD 2-Clause License","spdxId":"BSD-2-Clause","content":"BSD 2 text"},
          "BSD-3-Clause":{"name":"BSD 3-Clause License","spdxId":"BSD-3-Clause","content":"BSD 3 text"},
          "ASDKL":{"name":"Android Software Development Kit License","spdxId":"ASDKL","url":"https://developer.android.com/studio/terms.html","content":""}
        }}
    """.trimIndent()

    @Test
    fun readsEveryLibraryWithItsLicenceNames() {
        val list = LibraryList.parse(sample)
        assertEquals(listOf("com.google.android.gms:play-services-base", "Core", "MapLibre Native FFI", "Protomaps basemaps"), list.libraries.map { it.name })
        assertEquals(listOf("BSD 2-Clause License"), list.libraries.single { it.name == "MapLibre Native FFI" }.licences)
        assertTrue(list.has("org.maplibre.nativeffi"))
        assertTrue(list.has("@protomaps/basemaps"))
        assertFalse(list.has("org.maplibre.compose"))
        val summary = list.summary().lines()
        assertEquals(4, summary.size)
        assertTrue("MapLibre Native FFI 0.202611.0 (org.maplibre.nativeffi:maplibre-native-ffi), BSD 2-Clause License" in summary)
        assertEquals("Android Software Development Kit License\nhttps://developer.android.com/studio/terms.html", list.licences.single { it.key == "ASDKL" }.document())
    }

    @Test
    fun theSheetShowsApacheOnceAndOnlyTheNoticesOfListedLibraries() {
        val list = LibraryList.parse(sample)
        val index = listOf(
            LibraryNotice("org.maplibre.nativeffi", "0.202611.0", listOf("org.maplibre.nativeffi/maplibre-native.md")),
            LibraryNotice("org.maplibre.compose", "0.21.0", listOf("org.maplibre.compose/LICENSE.txt")),
        )
        val files = NOTICE_FILES.associateWith { "text of $it" }
        val sections = noticeSections(files, list, index, { "text of $it" }, "Libraries in this app") { "$it font" }
        val headings = sections.map(DocumentSection::heading)
        assertEquals("NOTICE", headings.first())
        assertEquals("Libraries in this app", headings[1])
        assertEquals(1, headings.count { it.startsWith("Apache License 2.0") })
        assertTrue("BSD 2-Clause License" in headings && "BSD 3-Clause License" in headings)
        assertTrue("org.maplibre.nativeffi 0.202611.0, maplibre-native.md" in headings)
        assertFalse(headings.any { it.startsWith("org.maplibre.compose") })
        assertEquals(listOf("Cairo font", "Quicksand font"), headings.takeLast(2))
        assertTrue(sections.all { it.body.isNotBlank() })
    }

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

    /** The from= folders of a line are left out of its files. */
    @Test
    fun theIndexSkipsTheFromFolders() {
        val index = parseNoticeIndex("a.b 1.0 from=META-INF/x/,resources/x/ a.b/one.txt a.b/two.txt\n")
        assertEquals(listOf(LibraryNotice("a.b", "1.0", listOf("a.b/one.txt", "a.b/two.txt"))), index)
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
        assertEquals("a \"b\" <c> & d", noticeAsText("x.html", "<head><title>t</title></head><p>a &#34;b&quot; &lt;c&gt; &amp; d</p>"))
        assertEquals("plain <p>", noticeAsText("x.txt", "plain <p>"))
    }
}
