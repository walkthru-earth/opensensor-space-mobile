package space.opensensor.settings

import androidx.compose.runtime.Composable

/**
 * The public contact address. *Help and feedback* writes to it, and this is its one place in code.
 * The privacy policy names the same one (BundledPrivacyPolicyTest). Empty hides the row.
 */
internal const val SUPPORT_EMAIL: String = "hi@walkthru.earth"

/** The system version and phone model the draft names. The web app names the browser as [model]. */
internal data class PhoneDetails(val system: String, val model: String, val modelLabel: String = "Phone")

internal expect fun phoneDetails(): PhoneDetails

/** Opens the person's email app on a `mailto:` address. [onFailed] runs when no app takes it, in a browser every time. */
@Composable
internal expect fun rememberOpenMail(): (url: String, onFailed: () -> Unit) -> Unit

/**
 * The draft of *Help and feedback*. It holds the app version, system version and phone model and
 * nothing else, no log, sensor id, name, place or reading. The person reads it and sends it, the app
 * sends nothing.
 */
internal fun feedbackMailto(address: String, appVersion: String, phone: PhoneDetails): String {
    val body = "\r\n\r\nApp $appVersion\r\nSystem ${phone.system}\r\n${phone.modelLabel} ${phone.model}"
    return "mailto:$address?subject=${percentEncode("opensensor.space feedback")}&body=${percentEncode(body)}"
}

/** RFC 3986 percent encoding of UTF-8. A space is `%20`, since mail apps keep a `+` as written. */
private fun percentEncode(text: String): String = buildString {
    for (byte in text.encodeToByteArray()) {
        val c = byte.toInt().toChar()
        if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "-._~") {
            append(c)
        } else {
            append('%').append((byte.toInt() and 0xFF).toString(16).uppercase().padStart(2, '0'))
        }
    }
}
