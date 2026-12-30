package space.opensensor.data.background

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.os.Build
import androidx.compose.ui.graphics.toArgb
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import space.opensensor.app.R
import space.opensensor.data.ReconnectState
import space.opensensor.data.SyncProgress
import space.opensensor.data.coroutines.ApplicationScope
import space.opensensor.data.coroutines.IoDispatcher
import space.opensensor.data.coroutines.suspendRunCatching
import space.opensensor.designsystem.BrandTokens
import space.opensensor.designsystem.PeacockExpression
import space.opensensor.designsystem.peacockResourceUri
import space.opensensor.ui.MainActivity
import space.opensensor.ui.components.formatBytes
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Builds the two notifications the app ever posts, so the foreground service and the WorkManager
 * worker show the same thing:
 *
 * - the **ongoing progress** notification while files are being pulled ("OS-6b40 · 12/776 files ·
 *   1.8 MiB", current file, a Stop action), and
 * - the **summary** after a background sync that actually brought new files ("Synced 23 new files
 *   from OS-6b40 · 1.1 MiB"), which opens the app on tap. Nothing is posted when nothing was new.
 *
 * Channels are created lazily and idempotently. Posting requires `POST_NOTIFICATIONS` on API 33+;
 * when it was denied the foreground service still runs (Android just hides its notification) and
 * the summary is skipped.
 */
@Singleton
class SyncNotifications @Inject constructor(
    @ApplicationContext private val context: Context,
    @ApplicationScope applicationScope: CoroutineScope,
    @IoDispatcher ioDispatcher: CoroutineDispatcher,
) {

    private val manager: NotificationManager get() = context.getSystemService(NotificationManager::class.java)
    private val peacockIcons = PeacockNotificationIcons(context, applicationScope, ioDispatcher)

    /** Renames the channels this app already made, after the language changed. */
    fun refreshChannels() {
        if (manager.getNotificationChannel(CHANNEL_PROGRESS) != null) ensureChannels()
    }

    fun ensureChannels() {
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_PROGRESS, context.getString(R.string.notif_channel_progress), NotificationManager.IMPORTANCE_LOW).apply {
                description = context.getString(R.string.notif_channel_progress_desc)
                setShowBadge(false)
            }
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_SUMMARY, context.getString(R.string.notif_channel_summary), NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = context.getString(R.string.notif_channel_summary_desc)
            }
        )
    }

    /** Whether we may post at all (always true below API 33, where the permission does not exist). */
    val canPost: Boolean
        get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /**
     * Ongoing progress. [stopIntent] is what the Stop action fires (a service action or a
     * WorkManager cancel intent); null hides the action.
     */
    fun progress(deviceName: String?, progress: SyncProgress, stopIntent: PendingIntent?, reconnecting: ReconnectState? = null): Notification {
        ensureChannels()
        val name = deviceName ?: context.getString(R.string.notif_device)
        val title = when {
            reconnecting != null -> context.getString(R.string.notif_reconnecting, name, reconnecting.attempt.toString(), reconnecting.maxAttempts.toString())
            progress.filesTotal > 0 -> context.resources.getQuantityString(R.plurals.notif_progress, progress.filesTotal, name, progress.filesDone.toString(), progress.filesTotal.toString(), formatBytes(progress.bytesDone, context.resources))
            else -> context.getString(R.string.notif_preparing, name)
        }
        val current = progress.current
        val text = when {
            reconnecting != null -> context.getString(R.string.notif_link_lost)
            current != null -> current.name.substringAfterLast('/') + " · ${formatBytes(current.bytesDone, context.resources)} / ${formatBytes(current.bytesTotal, context.resources)}"
            progress.bytesTotal > 0 -> context.getString(R.string.files_bytes_of, formatBytes(progress.bytesDone, context.resources), formatBytes(progress.bytesTotal, context.resources))
            else -> context.getString(R.string.notif_listing)
        }
        val builder = NotificationCompat.Builder(context, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_stat_peacock)
            .setLargeIcon(peacockIcons.icon(if (reconnecting != null) PeacockExpression.CONCERNED else PeacockExpression.WORKING))
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openAppIntent())
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        if (progress.bytesTotal > 0 && reconnecting == null) {
            builder.setProgress(PROGRESS_MAX, (progress.fraction * PROGRESS_MAX).toInt(), false)
        } else {
            builder.setProgress(0, 0, true)
        }
        if (stopIntent != null) {
            builder.addAction(NotificationCompat.Action.Builder(0, context.getString(R.string.files_stop), stopIntent).build())
        }
        return builder.build()
    }

    /** Post the end-of-background-sync summary. Silent no-op when nothing was new or we may not post. */
    fun postSummary(deviceName: String?, newFiles: Int, newBytes: Long, failures: Int) {
        if (newFiles <= 0 && failures <= 0) return
        if (!canPost) return
        ensureChannels()
        val name = deviceName ?: context.getString(R.string.notif_device)
        val res = context.resources
        val title = if (newFiles > 0) res.getQuantityString(R.plurals.notif_synced, newFiles, newFiles.toString(), name, formatBytes(newBytes, context.resources)) else context.getString(R.string.notif_problems, name)
        val text = if (failures > 0) res.getQuantityString(R.plurals.notif_failures, failures, failures.toString()) else context.getString(R.string.notif_verified)
        val n = NotificationCompat.Builder(context, CHANNEL_SUMMARY)
            .setSmallIcon(R.drawable.ic_stat_peacock)
            .setLargeIcon(peacockIcons.icon(if (failures > 0) PeacockExpression.CONCERNED else PeacockExpression.HAPPY))
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setContentIntent(openAppIntent())
            .build()
        try {
            manager.notify(SUMMARY_ID, n)
        } catch (e: SecurityException) {
            // Permission revoked between the check and the post; the summary is optional.
        }
    }

    private fun openAppIntent(): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        return PendingIntent.getActivity(context, REQ_OPEN, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    companion object {
        const val CHANNEL_PROGRESS = "sync_progress"
        const val CHANNEL_SUMMARY = "sync_summary"

        /** Notification id of the foreground service (user-started sync). */
        const val FOREGROUND_ID = 1001

        const val SUMMARY_ID = 1003
        private const val REQ_OPEN = 10
        private const val PROGRESS_MAX = 1000
    }
}

/**
 * Decode bundled character art once on the I/O dispatcher, never for each progress update or
 * while a service is starting. The immediate fallback is the same peacock's monochrome icon.
 * Only three bounded thumbnails are retained, and an unavailable optional image cannot stop sync.
 */
private class PeacockNotificationIcons(
    private val context: Context,
    applicationScope: CoroutineScope,
    ioDispatcher: CoroutineDispatcher,
) {
    private val targetPixels = (LARGE_ICON_DP * context.resources.displayMetrics.density).toInt().coerceIn(LARGE_ICON_DP, MAX_ICON_PIXELS)

    @Volatile
    private var images: Map<PeacockExpression, Bitmap> = emptyMap()

    private val fallback: Bitmap by lazy {
        checkNotNull(ContextCompat.getDrawable(context, R.drawable.ic_stat_peacock)).mutate().apply {
            setTint(BrandTokens.Light.deep.toArgb())
        }.toBitmap(targetPixels, targetPixels)
    }

    init {
        applicationScope.launch(ioDispatcher) {
            images = listOf(PeacockExpression.WORKING, PeacockExpression.CONCERNED, PeacockExpression.HAPPY)
                .mapNotNull { expression -> suspendRunCatching { decode(expression) }.getOrNull()?.let { expression to it } }
                .toMap()
        }
    }

    fun icon(expression: PeacockExpression): Bitmap = images[expression] ?: fallback

    private fun decode(expression: PeacockExpression): Bitmap? {
        val uri = peacockResourceUri(expression)
        // Compose packages its resources as Android assets. Keep this adapter local-only.
        if (!uri.startsWith(ASSET_PREFIX)) return null
        val source = ImageDecoder.createSource(context.assets, uri.removePrefix(ASSET_PREFIX))
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val scale = targetPixels.toFloat() / maxOf(info.size.width, info.size.height)
            decoder.setTargetSize(
                (info.size.width * scale).toInt().coerceAtLeast(1),
                (info.size.height * scale).toInt().coerceAtLeast(1),
            )
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }

    companion object {
        private const val ASSET_PREFIX = "file:///android_asset/"
        private const val LARGE_ICON_DP = 64
        private const val MAX_ICON_PIXELS = 256
    }
}
