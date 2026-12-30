package space.opensensor.designsystem

import androidx.compose.runtime.Composable

/** A browser neither blocks a screen capture nor reports one, so this protects nothing and says so with false. */
internal actual object PlatformCredentialCaptureGuard : CredentialCaptureGuard {
    @Composable
    actual override fun guard(onScreenshot: () -> Unit): Boolean = false
}
