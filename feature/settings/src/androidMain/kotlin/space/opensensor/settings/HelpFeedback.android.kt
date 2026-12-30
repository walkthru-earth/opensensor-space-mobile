package space.opensensor.settings

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

internal actual fun phoneDetails(): PhoneDetails = PhoneDetails("Android ${Build.VERSION.RELEASE}", "${Build.MANUFACTURER} ${Build.MODEL}")

@Composable
internal actual fun rememberOpenMail(): (url: String, onFailed: () -> Unit) -> Unit {
    val context = LocalContext.current
    return remember(context) {
        { url, onFailed ->
            try {
                // SENDTO with a mailto address reaches email apps only.
                context.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: ActivityNotFoundException) {
                onFailed()
            }
        }
    }
}
