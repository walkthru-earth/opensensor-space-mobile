package space.opensensor.storage

import kotlinx.coroutines.CoroutineDispatcher

/**
 * Where shared code runs its blocking file work, `Dispatchers.IO` on Android, the JVM and iOS. The
 * browser has one thread and no IO dispatcher, so it is `Dispatchers.Default` there.
 */
expect val ioDispatcher: CoroutineDispatcher
