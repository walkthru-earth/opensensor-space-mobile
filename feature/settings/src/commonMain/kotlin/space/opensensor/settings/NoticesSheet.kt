package space.opensensor.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import org.jetbrains.compose.resources.stringResource
import space.opensensor.designsystem.DocumentSection
import space.opensensor.designsystem.DocumentSheet
import space.opensensor.settings.resources.Res
import space.opensensor.settings.resources.settings_notices
import space.opensensor.settings.resources.settings_notices_body
import space.opensensor.settings.resources.settings_notices_libraries

/**
 * The files under `composeResources/files/notices/` that both apps show under About, *Third-party
 * notices*, with their headings. They are byte copies of the repository `NOTICE`, the Apache License
 * 2.0 text of the vendored H3 library (Apache-2.0 section 4) and the OFL texts of the bundled fonts,
 * kept equal by `BundledNoticesTest`. `NOTICE` carries the GeoNames (CC BY 4.0) and Natural Earth
 * credits. The own notices of the MIT and BSD libraries live in `files/notices/libraries/`.
 */
internal val NOTICE_FILES: List<Pair<String, String>> = listOf(
    "NOTICE.txt" to "NOTICE",
    "Apache-2.0.txt" to "Apache License 2.0",
    "Cairo-OFL.txt" to "Cairo font, SIL Open Font License 1.1",
    "Quicksand-OFL.txt" to "Quicksand font, SIL Open Font License 1.1",
)

/**
 * The sections of the sheet, in order: `NOTICE`, the app's library list, the licence texts it
 * names (Apache-2.0 once, from the bundled copy), the own notices of the listed MIT and BSD
 * libraries, then the font licences.
 */
internal fun noticeSections(
    files: Map<String, String>,
    list: LibraryList,
    index: List<LibraryNotice>,
    noticeText: (String) -> String,
    librariesHeading: String,
): List<DocumentSection> = buildList {
    fun file(name: String) = DocumentSection(NOTICE_FILES.first { it.first == name }.second, files.getValue(name))
    add(file("NOTICE.txt"))
    add(DocumentSection(librariesHeading, list.summary()))
    add(file("Apache-2.0.txt"))
    list.licences.filter { it.spdxId != "Apache-2.0" }.forEach { add(DocumentSection(it.name, it.document())) }
    index.filter { list.has(it.id) }.forEach { notice ->
        notice.files.forEach { path -> add(DocumentSection("${notice.id} ${notice.version}, ${path.substringAfterLast('/')}", noticeText(path))) }
    }
    add(file("Cairo-OFL.txt"))
    add(file("Quicksand-OFL.txt"))
}

/**
 * The third-party notices sheet, shown once its texts are read. [libraryList] returns the library
 * list the app's build generated (see [LibraryList]).
 */
@Composable
internal fun NoticesSheet(libraryList: suspend () -> String, onDismiss: () -> Unit) {
    val librariesHeading = stringResource(Res.string.settings_notices_libraries)
    val sections by produceState<List<DocumentSection>?>(null, librariesHeading) {
        suspend fun read(path: String) = Res.readBytes("files/notices/$path").decodeToString()
        val files = NOTICE_FILES.associate { (name, _) -> name to read(name) }
        val list = LibraryList.parse(libraryList())
        val index = parseNoticeIndex(read("libraries/index.txt"))
        val texts = index.filter { list.has(it.id) }.flatMap { it.files }.associateWith { read("libraries/$it") }
        value = noticeSections(files, list, index, texts::getValue, librariesHeading)
    }
    DocumentSheet(
        title = stringResource(Res.string.settings_notices),
        intro = stringResource(Res.string.settings_notices_body),
        sections = sections ?: return,
        onDismiss = onDismiss,
    )
}
