package dev.hermeshome.app.device

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.Bundle
import android.provider.MediaStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * Music apps with the account signed in there, through Android's own interfaces: the ones a car or a watch uses.
 * The app plays itself, in the background; nothing is copied or unlocked.
 */
class MediaApps(private val ctx: Context) {
    private var browser: MediaBrowser? = null
    private val one = kotlinx.coroutines.sync.Mutex()
    private var owner = ""

    private fun service(pkg: String): ComponentName? = ctx.packageManager.queryIntentServices(Intent("android.media.browse.MediaBrowserService").setPackage(pkg), 0)
        .firstOrNull()?.serviceInfo?.let { ComponentName(it.packageName, it.name) }

    /** Connected browser of an app; wakes it without showing it. */
    private suspend fun connect(pkg: String): MediaBrowser? = one.withLock { open(pkg) }

    private suspend fun open(pkg: String): MediaBrowser? = withContext(Dispatchers.Main) {
        browser?.let { if (owner == pkg && it.isConnected) return@withContext it else runCatching { it.disconnect() } }
        browser = null
        val s = service(pkg) ?: return@withContext null
        val done = CompletableDeferred<Boolean>()
        val b = MediaBrowser(ctx, s, object : MediaBrowser.ConnectionCallback() {
            override fun onConnected() { done.complete(true) }
            override fun onConnectionFailed() { done.complete(false) }
            override fun onConnectionSuspended() { done.complete(false) }
        }, null)
        runCatching { b.connect() }.onFailure { return@withContext null }
        if (withTimeoutOrNull(8000) { done.await() } == true) { browser = b; owner = pkg; b } else { runCatching { b.disconnect() }; null }
    }

    private suspend fun controller(pkg: String): MediaController? =
        NotificationHub.instance?.session(pkg) ?: connect(pkg)?.let { runCatching { MediaController(ctx, it.sessionToken) }.getOrNull() }

    private fun able(c: MediaController, action: Long) = ((c.playbackState?.actions ?: 0L) and action) != 0L

    /**
     * Amazon Music lets others start only its own radio, so its search is opened and the best hit tapped, as a person would.
     * Takes a few seconds and shows the app meanwhile.
     */
    suspend fun amazon(query: String, kind: String): JSONObject? {
        val control = ControlService.instance ?: return null
        val i = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://music.amazon.com/search/" + android.net.Uri.encode(query))).setPackage(AMAZON).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!runCatching { ctx.startActivity(i) }.isSuccess) return null
        val words = KINDS[kind.lowercase()].orEmpty()
        val row = Regex("^(.+), ([^,·]+?)( · .+)?$")
        var hit: Pair<Int, String>? = null
        val start = System.currentTimeMillis()
        while (hit == null && System.currentTimeMillis() - start < 12_000) {
            delay(400)
            if (control.frontPackage != AMAZON) continue
            val rows = control.described().mapNotNull { (n, d) -> row.find(d)?.let { Triple(n, d, it.groupValues[2].lowercase()) } }.filter { r -> TYPES.any { it in r.third } }
            hit = (rows.firstOrNull { r -> words.isEmpty() || words.any { it in r.third } } ?: rows.firstOrNull()?.takeIf { System.currentTimeMillis() - start > 5000 })?.let { it.first to it.second }
        }
        if (hit == null) return JSONObject().put("error", "Amazon Music shows no results. Is somebody signed in?")
        NotificationHub.instance?.session(AMAZON)?.transportControls?.pause()
        delay(300)
        if (!control.tap(hit.first, null, null, false)) return JSONObject().put("error", "The result could not be tapped.")
        control.settle()
        for (round in 0..1) {
            NotificationHub.instance?.session(AMAZON)?.let { s -> started(s, if (round == 0) 3500 else 8000)?.let { return it.put("chosen", hit.second) } }
            if (round == 0) {
                // An album, artist or playlist opens its page first.
                val seen = control.described().filter { !it.second.lowercase().startsWith("player") }
                // The page comes before the small player at the bottom.
                val play = seen.firstOrNull { (_, d) -> PLAY.any { d.lowercase() == it || d.lowercase().startsWith("$it ") } } ?: seen.firstOrNull { (_, d) -> SHUFFLE.any { d.lowercase().startsWith(it) } } ?: continue
                control.tap(play.first, null, null, false)
            }
        }
        return JSONObject().put("error", "Found ${hit.second}, but it did not start. The plan of the account may not allow it.")
    }

    private suspend fun started(c: MediaController, ms: Long): JSONObject? {
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < ms) {
            delay(250)
            val title = c.metadata?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE)
            // It was paused before the tap, so playing again is the answer to it.
            if (c.playbackState?.state == PlaybackState.STATE_PLAYING && title != null)
                return JSONObject().put("ok", true).put("playing", listOfNotNull(title, c.metadata?.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST)).joinToString(" – "))
        }
        return null
    }

    companion object {
        const val AMAZON = "com.amazon.mp3"
        private val TYPES = listOf("song", "titel", "album", "künstler", "artist", "playlist", "station", "sender", "podcast", "ep")
        private val KINDS = mapOf("song" to listOf("song", "titel"), "album" to listOf("album"), "artist" to listOf("künstler", "artist"), "playlist" to listOf("playlist"), "station" to listOf("station", "sender"))
        private val PLAY = listOf("abspielen", "spielen", "wiedergabe", "play")
        private val SHUFFLE = listOf("zufall", "im shuffle", "shuffle")
    }

    /** Null when the app cannot do this; then its screen is the only way. */
    suspend fun search(pkg: String, query: String): JSONObject? {
        val c = controller(pkg) ?: return null
        if (!able(c, PlaybackState.ACTION_PLAY_FROM_SEARCH)) return null
        c.transportControls.playFromSearch(query, Bundle().apply { putString(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*") })
        return result(c)
    }

    suspend fun play(pkg: String, id: String): JSONObject {
        val c = controller(pkg) ?: return JSONObject().put("error", "The app does not let others play.")
        c.transportControls.playFromMediaId(id, null)
        return result(c) ?: JSONObject().put("error", "The app did not start to play.")
    }

    /** Library, playlists, recommendations: whatever the app offers to a car. */
    suspend fun browse(pkg: String, id: String): JSONObject {
        val b = connect(pkg) ?: return JSONObject().put("error", "The app does not let others browse. Use media_search or operate it with ui_do.")
        val got = CompletableDeferred<List<MediaBrowser.MediaItem>?>()
        val parent = id.ifEmpty { b.root }
        withContext(Dispatchers.Main) {
            b.subscribe(parent, object : MediaBrowser.SubscriptionCallback() {
                override fun onChildrenLoaded(p: String, children: MutableList<MediaBrowser.MediaItem>) { got.complete(children) }
                override fun onError(p: String) { got.complete(null) }
            })
        }
        val list = withTimeoutOrNull(12_000) { got.await() }
        withContext(Dispatchers.Main) { runCatching { b.unsubscribe(parent) } }
        if (list == null) return JSONObject().put("error", "Nothing came back. Is somebody signed in to the app?")
        return JSONObject().put("ok", true).put("items", JSONArray(list.take(60).map { i ->
            JSONObject().put("id", i.mediaId).put("title", i.description.title?.toString().orEmpty()).put("subtitle", i.description.subtitle?.toString().orEmpty())
                .put("can", listOfNotNull("browse".takeIf { i.isBrowsable }, "play".takeIf { i.isPlayable }).joinToString(","))
        }))
    }

    private suspend fun result(c: MediaController): JSONObject? {
        val before = c.metadata?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE)
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < 12_000) {
            delay(300)
            val s = c.playbackState
            if (s?.state == PlaybackState.STATE_ERROR) return JSONObject().put("error", "The app says: ${s.errorMessage ?: "error"}")
            val title = c.metadata?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE)
            // The same song may be asked for again; after a while playing is enough.
            if (s?.state == PlaybackState.STATE_PLAYING && (title != before || System.currentTimeMillis() - start > 5000))
                return JSONObject().put("ok", true).put("playing", listOfNotNull(title, c.metadata?.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST)).joinToString(" – "))
        }
        return null
    }
}
