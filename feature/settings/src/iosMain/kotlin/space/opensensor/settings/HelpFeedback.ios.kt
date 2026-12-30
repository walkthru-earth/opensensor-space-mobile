package space.opensensor.settings

import androidx.compose.runtime.Composable
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import platform.Foundation.NSURL
import platform.UIKit.UIApplication
import platform.UIKit.UIDevice
import platform.posix.uname
import platform.posix.utsname

// `UIDevice.model` says only "iPhone", so the model is the machine name, such as iPhone17,3.
@OptIn(ExperimentalForeignApi::class)
internal actual fun phoneDetails(): PhoneDetails = memScoped {
    val info = alloc<utsname>()
    uname(info.ptr)
    val device = UIDevice.currentDevice
    PhoneDetails("${device.systemName} ${device.systemVersion}", info.machine.toKString())
}

@Composable
internal actual fun rememberOpenMail(): (url: String, onFailed: () -> Unit) -> Unit = { url, onFailed ->
    val address = NSURL.URLWithString(url)
    if (address == null) {
        onFailed()
    } else {
        // The answer is false when no email app takes the address.
        UIApplication.sharedApplication.openURL(address, options = emptyMap<Any?, Any>()) { opened -> if (!opened) onFailed() }
    }
}
