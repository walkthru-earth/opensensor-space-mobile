package space.opensensor.designsystem

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import space.opensensor.designsystem.resources.Res
import space.opensensor.designsystem.resources.info_close
import space.opensensor.designsystem.resources.info_more
import space.opensensor.strings.resources.action_hide
import space.opensensor.strings.resources.action_show
import space.opensensor.strings.resources.state_collapsed
import space.opensensor.strings.resources.state_expanded
import space.opensensor.strings.resources.Res as SharedRes

/**
 * One explanation behind a small "i". The default view of a card shows a title, its value and one
 * action. Anything longer than one short line lives here and opens on demand.
 */
@Immutable
data class InfoContent(val title: String, val body: List<String>) {
    constructor(title: String, vararg body: String) : this(title, body.toList())
}

/** One way on from an [InfoSheet], to the page that says more. */
@Immutable
class InfoLink(val label: String, val onOpen: () -> Unit)

/**
 * An outlined info icon (48 dp touch target) that opens [InfoSheet]. Its content description is
 * "More about <title>", so TalkBack and VoiceOver name the topic before the sheet opens.
 */
@Composable
fun InfoButton(
    info: InfoContent,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    link: InfoLink? = null,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    IconButton(onClick = { open = true }, modifier = modifier.touchTarget()) {
        Icon(AppIcons.Outlined.Info, contentDescription = stringResource(Res.string.info_more, info.title), tint = tint)
    }
    if (open) InfoSheet(info, onDismiss = { open = false }, link = link)
}

/**
 * The bottom sheet behind [InfoButton]: a heading, short paragraphs, and a visible Close button.
 * [lead] goes between the heading and the paragraphs, for a picture the text explains. [link] stands under them and
 * closes the sheet before it opens its page.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InfoSheet(info: InfoContent, onDismiss: () -> Unit, link: InfoLink? = null, lead: (@Composable () -> Unit)? = null) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        InfoSheetContent(info = info, closeLabel = stringResource(Res.string.info_close), onDismiss = onDismiss, lead = lead, link = link)
    }
}

@Composable
internal fun InfoSheetContent(
    info: InfoContent,
    closeLabel: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    lead: (@Composable () -> Unit)? = null,
    link: InfoLink? = null,
) {
    Column(
        modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 24.dp)
            .padding(bottom = 32.dp),
    ) {
        BodyText(info.title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.headingSemantics(), heading = true)
        if (lead != null) {
            Spacer(Modifier.height(10.dp))
            lead()
        }
        info.body.forEach { paragraph ->
            Spacer(Modifier.height(10.dp))
            BodyText(paragraph, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (link != null) {
            Spacer(Modifier.height(4.dp))
            TextButton(
                onClick = {
                    onDismiss()
                    link.onOpen()
                },
                contentPadding = PaddingValues(0.dp),
                modifier = Modifier.heightIn(min = 48.dp),
            ) { BodyText(link.label, color = MaterialTheme.colorScheme.primary) }
        }
        Spacer(Modifier.height(20.dp))
        OutlinePillButton(
            text = closeLabel,
            onClick = onDismiss,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** One part of a [DocumentSheet], a [heading] over a long plain [body]. */
@Immutable
data class DocumentSection(val heading: String, val body: String)

/**
 * A bottom sheet of long plain texts, such as licences, under a [title] and a short [intro], with
 * the Close button of [InfoSheet]. Each section shows its heading and opens on a tap, so a long text
 * is laid out only when asked for, and then one paragraph at a time as it scrolls in. The bodies
 * keep their own line breaks and read left to right, as they are English legal text, and each
 * paragraph can be selected and copied. A heading row says whether its section is expanded or
 * collapsed and offers the expand or collapse action, so a screen reader announces both.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentSheet(title: String, intro: String, sections: List<DocumentSection>, onDismiss: () -> Unit) {
    val close = stringResource(Res.string.info_close)
    val show = stringResource(SharedRes.string.action_show)
    val hide = stringResource(SharedRes.string.action_hide)
    val expandedState = stringResource(SharedRes.string.state_expanded)
    val collapsedState = stringResource(SharedRes.string.state_collapsed)
    val open = remember { mutableStateMapOf<Int, Boolean>() }
    val paragraphs = remember(sections) { sections.map { section -> section.body.split(Regex("\n[ \t]*\n")).filter(String::isNotBlank) } }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        LazyColumn(
            Modifier.fillMaxWidth().navigationBarsPadding(),
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 32.dp),
        ) {
            item(key = "title") {
                Column {
                    BodyText(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.headingSemantics(), heading = true)
                    Spacer(Modifier.height(10.dp))
                    BodyText(intro, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(12.dp))
                }
            }
            sections.forEachIndexed { index, section ->
                val expanded = open[index] == true
                item(key = "heading $index") {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = MinTouchTarget)
                            .clickable(role = Role.Button, onClickLabel = if (expanded) hide else show) { open[index] = !expanded }
                            .semantics(mergeDescendants = true) {
                                heading()
                                stateDescription = if (expanded) expandedState else collapsedState
                                if (expanded) {
                                    collapse(hide) {
                                        open[index] = false
                                        true
                                    }
                                } else {
                                    expand(show) {
                                        open[index] = true
                                        true
                                    }
                                }
                            },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BodyText(section.heading, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f), heading = true)
                        FitText(if (expanded) hide else show, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    }
                }
                if (expanded) {
                    items(paragraphs[index].size, key = { "body $index $it" }) { paragraph ->
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            SelectionContainer {
                                BodyText(
                                    paragraphs[index][paragraph],
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                                )
                            }
                        }
                    }
                }
            }
            item(key = "close") {
                Column {
                    Spacer(Modifier.height(20.dp))
                    OutlinePillButton(text = close, onClick = onDismiss, modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}

/**
 * The header row of a card: the eyebrow title, an optional [InfoButton] right after it, and an
 * optional trailing control (a switch) at the end.
 */
@Composable
fun CardHeader(
    title: String,
    modifier: Modifier = Modifier,
    info: InfoContent? = null,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        // The title and its "i" stay together on the left. The trailing control sits at the end.
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Eyebrow(title, color = color, heading = true, modifier = Modifier.weight(1f, fill = false))
            if (info != null) InfoButton(info, tint = color)
        }
        trailing?.invoke(this)
    }
}
