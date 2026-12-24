package space.opensensor.designsystem

import androidx.compose.ui.graphics.Color

/** The colour a template or a published scale declares as `RRGGBB` or `#RRGGBB`, or null for any other text. */
fun hintColor(hint: String?): Color? =
    hint?.removePrefix("#")?.takeIf { it.length == 6 }?.toLongOrNull(16)?.takeIf { it >= 0 }?.let { Color(0xFF000000 or it) }
