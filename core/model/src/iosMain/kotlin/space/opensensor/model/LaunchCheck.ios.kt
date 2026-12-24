package space.opensensor.model

import kotlin.experimental.ExperimentalNativeApi

@OptIn(ExperimentalNativeApi::class)
internal actual val strictByDefault: Boolean = Platform.isDebugBinary
