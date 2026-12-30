package space.opensensor.storage

import kotlinx.coroutines.CoroutineDispatcher

/**
 * Where shared code runs its blocking file work, `Dispatchers.IO` on Android, the JVM and iOS. The
 * browser has one thread and no IO dispatcher, so it is `Dispatchers.Default` there.
 */
expect val ioDispatcher: CoroutineDispatcher

/**
 * Lets the page draw and answer before long work on [ioDispatcher] goes on. In the browser that work runs on
 * the page's own thread, so a step that takes long must call this between its parts. It does nothing on
 * the phones, where the work has a thread of its own.
 */
expect suspend fun letThePageRun()
