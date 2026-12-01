package dev.hermeshome.app.device

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import dev.hermeshome.app.core.Hub
import dev.hermeshome.app.core.Notice
import dev.hermeshome.app.core.NowPlaying

/** Notifications for the dashboard, and control over whatever app is playing media. */
class NotificationHub : NotificationListenerService() {
    private var sessions: List<MediaController> = emptyList()
    private val callbacks = HashMap<MediaController, MediaController.Callback>()

    override fun onListenerConnected() {
        instance = this
        refresh()
        val msm = getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
        val me = ComponentName(this, NotificationHub::class.java)
        runCatching {
            msm.addOnActiveSessionsChangedListener({ attach(it ?: emptyList()) }, me)
            attach(msm.getActiveSessions(me))
        }.onFailure { Hub.note("Medien: $it") }
    }

    override fun onListenerDisconnected() { instance = null }
    override fun onNotificationPosted(s: StatusBarNotification) = refresh()
    override fun onNotificationRemoved(s: StatusBarNotification) = refresh()

    private fun refresh() {
        val list = runCatching { activeNotifications }.getOrNull() ?: return
        Hub.notices.value = list.filter { it.packageName != packageName && !it.isOngoing && it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0 && it.packageName != "android" && it.packageName != "com.android.systemui" }
            .mapNotNull { s ->
                val e = s.notification.extras
                val title = e.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
                val text = (e.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: e.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
                if (title.isBlank() && text.isBlank()) null else Notice(s.key, label(s.packageName), title, text.take(300), s.postTime)
            }.sortedByDescending { it.time }.take(20)
    }

    private fun label(pkg: String) = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)

    private fun attach(list: List<MediaController>) {
        callbacks.forEach { (c, cb) -> c.unregisterCallback(cb) }
        callbacks.clear()
        sessions = list
        list.forEach { c ->
            val cb = object : MediaController.Callback() {
                override fun onMetadataChanged(m: MediaMetadata?) = publish()
                override fun onPlaybackStateChanged(s: PlaybackState?) = publish()
            }
            callbacks[c] = cb
            c.registerCallback(cb)
        }
        publish()
    }

    private fun current(): MediaController? = sessions.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING || it.playbackState?.state == PlaybackState.STATE_BUFFERING } ?: sessions.firstOrNull { it.metadata != null }

    private fun publish() {
        val c = current()
        val m = c?.metadata
        val title = m?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
        Hub.nowPlaying.value = if (c == null || title.isEmpty()) null else NowPlaying(c.packageName, title,
            m?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: m?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST).orEmpty(),
            c.playbackState?.state.let { it == PlaybackState.STATE_PLAYING || it == PlaybackState.STATE_BUFFERING },
            m?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: m?.getBitmap(MediaMetadata.METADATA_KEY_ART))
    }

    /** Position now and length, in milliseconds. */
    fun position(): Pair<Long, Long> {
        val c = current() ?: return 0L to 0L
        val s = c.playbackState
        val moved = if (s?.state == PlaybackState.STATE_PLAYING) ((android.os.SystemClock.elapsedRealtime() - s.lastPositionUpdateTime) * s.playbackSpeed).toLong() else 0L
        return maxOf(0L, (s?.position ?: 0L) + moved) to (c.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L)
    }

    fun session(pkg: String): MediaController? = sessions.firstOrNull { it.packageName == pkg }

    fun seek(ms: Long): Boolean { val c = current() ?: return false; c.transportControls.seekTo(ms); return true }

    fun media(action: String, query: String = "", pkg: String = ""): Boolean {
        val c = (if (pkg.isNotEmpty()) sessions.firstOrNull { it.packageName == pkg } else null) ?: current() ?: return false
        val t = c.transportControls
        when (action) {
            "play" -> t.play()
            "pause" -> t.pause()
            "toggle" -> if (c.playbackState?.state == PlaybackState.STATE_PLAYING) t.pause() else t.play()
            "next" -> t.skipToNext()
            "previous" -> t.skipToPrevious()
            "stop" -> t.stop()
            "search" -> t.playFromSearch(query, null)
            else -> return false
        }
        return true
    }

    fun dismiss(key: String) = runCatching { cancelNotification(key) }

    companion object { @Volatile var instance: NotificationHub? = null; private set }
}
