package space.opensensor.map

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource
import space.opensensor.designsystem.FitText
import space.opensensor.designsystem.FloatingControl
import space.opensensor.designsystem.FloatingIconButton
import space.opensensor.designsystem.FloatingSurface
import space.opensensor.designsystem.appLocale
import space.opensensor.map.resources.Res
import space.opensensor.map.resources.map_no_places
import space.opensensor.map.resources.map_search_clear
import space.opensensor.map.resources.map_search_places

/**
 * Place search over the bundled list ([PlaceSearch]), a compact floating search button that opens
 * into a full width field with its matches below, which scroll where they do not all fit. Where not
 * even one fits, the keyboard's search key still picks the first. Picking a place calls [onPlace] and folds the field again.
 * The caller only moves the map with it. Nothing typed leaves the phone.
 */
@Composable
fun PlaceSearchField(onPlace: (Place) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    PlaceSearchField(open = open, onOpenChange = { open = it }, onPlace = onPlace, modifier = modifier)
}

/**
 * [PlaceSearchField] whose caller holds [open], so it can fold its other top controls while the
 * field is open. [noMatches] draws the line shown when nothing matches, plain text by default.
 */
@Composable
fun PlaceSearchField(
    open: Boolean,
    onOpenChange: (Boolean) -> Unit,
    onPlace: (Place) -> Unit,
    modifier: Modifier = Modifier,
    noMatches: @Composable (String) -> Unit = { text -> Text(text, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium) },
) {
    val label = stringResource(Res.string.map_search_places)
    if (!open) {
        FloatingIconButton(onClick = { onOpenChange(true) }, contentDescription = label, modifier = modifier) {
            Icon(MapIcons.Search, contentDescription = null)
        }
        return
    }
    val index = rememberPlaceIndex()
    var query by remember { mutableStateOf("") }
    val results by produceState(emptyList<Place>(), query, index) {
        value = index?.let { withContext(Dispatchers.Default) { it.search(query) } }.orEmpty()
    }
    val focus = LocalFocusManager.current
    val field = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { field.requestFocus() } }
    fun pick(place: Place) {
        query = ""
        onOpenChange(false)
        focus.clearFocus()
        onPlace(place)
    }
    val locale = appLocale()
    val arabic = locale.language == "ar"
    Column(modifier.fillMaxWidth()) {
        FloatingSurface(Modifier.fillMaxWidth()) {
            TextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { FitText(label, maxLines = 1) },
                leadingIcon = { Icon(MapIcons.Search, contentDescription = null) },
                trailingIcon = {
                    IconButton(onClick = {
                        query = ""
                        onOpenChange(false)
                        focus.clearFocus()
                    }) { Icon(MapIcons.Close, contentDescription = stringResource(Res.string.map_search_clear)) }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { results.firstOrNull()?.let(::pick) }),
                shape = FloatingControl.Shape,
                colors = TextFieldDefaults.colors(
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                ),
                modifier = Modifier.fillMaxWidth().heightIn(min = FloatingControl.Size).focusRequester(field),
            )
        }
        if (query.isNotBlank() && index != null) {
            FloatingSurface(Modifier.whereOneFits().padding(top = FloatingControl.Inset).fillMaxWidth()) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = FloatingControl.Inset)) {
                    if (results.isEmpty()) {
                        noMatches(stringResource(Res.string.map_no_places))
                    }
                    results.forEach { place ->
                        Column(
                            Modifier.fillMaxWidth()
                                .heightIn(min = FloatingControl.Size)
                                .clickable(role = Role.Button) { pick(place) }
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            Text(place.label(arabic), style = MaterialTheme.typography.bodyLarge)
                            Text(
                                countryName(place.country, locale.toLanguageTag()),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * How high one match under the open field is, a whole touch target with the gap over the matches and
 * the inset of their list. With less left, [PlaceSearchField] shows no match.
 */
val PlaceMatchHeight: Dp = FloatingControl.Size + FloatingControl.Inset * 2

/** Drops the matches where not even one touch target of them fits under the field. */
private fun Modifier.whereOneFits(): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    if (constraints.maxHeight < PlaceMatchHeight.roundToPx()) layout(0, 0) {} else layout(placeable.width, placeable.height) { placeable.place(0, 0) }
}
