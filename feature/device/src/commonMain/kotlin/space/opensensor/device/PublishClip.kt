package space.opensensor.device

import androidx.compose.ui.platform.ClipEntry

/** [text] as a plain text clipboard entry, for Copy in the publish preview. Built per platform. */
internal expect fun plainTextClip(text: String): ClipEntry
