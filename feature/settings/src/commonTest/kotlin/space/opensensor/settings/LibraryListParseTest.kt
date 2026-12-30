package space.opensensor.settings

import space.opensensor.designsystem.DocumentSection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The Third-party notices sheet reads the library list the AboutLibraries plugin generates for each
 * app (build-logic LibraryNotices.kt). The build's checkLibraryNotices fails for a library without a
 * licence or its notices. These tests cover how the sheet reads and lays out such a list, on the
 * host in `verify` and on the simulator in `verifyIos`.
 */
class LibraryListParseTest {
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
            LibraryNotice("org.maplibre.nativeffi", "0.202611.0", listOf("org.maplibre.nativeffi/rust.md", "org.maplibre.nativeffi/ios/rust.md")),
            LibraryNotice("org.maplibre.compose", "0.21.0", listOf("org.maplibre.compose/LICENSE.txt")),
        )
        val files = NOTICE_FILES.associateWith { "text of $it" }
        val sections = noticeSections(files, list, index, { "text of $it" }, "Libraries in this app") { "$it font" }
        val headings = sections.map(DocumentSection::heading)
        assertEquals("NOTICE", headings.first())
        assertEquals("Libraries in this app", headings[1])
        assertEquals(1, headings.count { it.startsWith("Apache License 2.0") })
        assertTrue("BSD 2-Clause License" in headings && "BSD 3-Clause License" in headings)
        assertTrue("org.maplibre.nativeffi 0.202611.0, rust.md" in headings)
        assertTrue("org.maplibre.nativeffi 0.202611.0, ios/rust.md" in headings, "two files of one name keep their folder")
        assertFalse(headings.any { it.startsWith("org.maplibre.compose") })
        assertEquals(listOf("Cairo font", "Quicksand font"), headings.takeLast(2))
        assertTrue(sections.all { it.body.isNotBlank() })
    }

    /** The from= folders of a line are left out of its files. */
    @Test
    fun theIndexSkipsTheFromFolders() {
        val index = parseNoticeIndex("a.b 1.0 from=META-INF/x/,resources/x/ a.b/one.txt a.b/two.txt\n")
        assertEquals(listOf(LibraryNotice("a.b", "1.0", listOf("a.b/one.txt", "a.b/two.txt"))), index)
    }

    /** An HTML notice loses its markup and character references, other files stay as they are. */
    @Test
    fun anHtmlNoticeIsReadAsText() {
        assertEquals("a \"b\" <c> & d", noticeAsText("x.html", "<head><title>t</title></head><p>a &#34;b&quot; &lt;c&gt; &amp; d</p>"))
        assertEquals("one\n\ntwo", noticeAsText("x.HTML", "<h2 id=\"a\">one</h2>\n\n\n<pre>two</pre>"))
        assertEquals("'a' \"b\" <c>", noticeAsText("x.html", "<p>&#39;a&#x27; &#x22;b&#X22; &#60;c&#0062;</p>"))
        assertEquals("&#; &#x; &#zz; &#99999999; & &#34", noticeAsText("x.html", "<p>&#; &#x; &#zz; &#99999999; &#38; &#34</p>"))
        assertEquals("plain <p>", noticeAsText("x.txt", "plain <p>"))
    }
}
