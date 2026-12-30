@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package app.lauscher

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** Spielt ab und stellt Android Auto die Bibliothek bereit. Player-Liste = laufende Folge, danach die Warteliste. */
class PlaybackService : MediaLibraryService() {
    companion object {
        const val ROOT = "root"; const val CONTINUE = "tab:continue"; const val NEW = "tab:new"; const val SUBS = "tab:subs"; const val QUEUE = "tab:queue"
        private val SPEEDS = listOf(1f, 1.2f, 1.5f, 1.75f, 2f)
        var instance: PlaybackService? = null; private set
    }
    lateinit var player: ExoPlayer; private set
    private lateinit var session: MediaLibrarySession
    private val main = Handler(Looper.getMainLooper())
    private val io = MoreExecutors.listeningDecorator(Executors.newFixedThreadPool(3))
    @Volatile var sleepAt = 0L; private set
    @Volatile var sleepEnd = false; private set
    private var ticks = 0

    override fun onCreate() {
        super.onCreate(); instance = this
        val http = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true).setUserAgent("Lauscher/1.1 (Android)")
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(this, http)))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
            .setHandleAudioBecomingNoisy(true).setWakeMode(C.WAKE_MODE_NETWORK)
            .setSeekBackIncrementMs(15_000).setSeekForwardIncrementMs(30_000).build()
        player.addListener(listener); player.setPlaybackSpeed(Store.rate())
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        session = MediaLibrarySession.Builder(this, player, callback).setSessionActivity(open).setMediaButtonPreferences(buttons()).build()
        Store.current()?.let { player.setMediaItems(playlist(it), 0, Store.startMs(it)) }
        Store.onEdit = { fields -> main.post { edited(fields) } }
    }
    override fun onGetSession(c: MediaSession.ControllerInfo) = session
    override fun onDestroy() {
        saveProgress(); Store.onEdit = null; instance = null
        main.removeCallbacksAndMessages(null); io.shutdownNow(); session.release(); player.release(); super.onDestroy()
    }

    private fun edited(fields: Set<String>) {
        if ("rate" in fields) player.setPlaybackSpeed(Store.rate())
        if ("queue" in fields) {
            if (player.mediaItemCount > 0) player.replaceMediaItems(player.currentMediaItemIndex + 1, player.mediaItemCount, Store.queue().map(::item))
            session.notifyChildrenChanged(QUEUE, Store.queue().size, null)
        }
        if ("subs" in fields) { session.notifyChildrenChanged(SUBS, Store.subs().size, null); session.notifyChildrenChanged(NEW, 40, null) }
    }

    /* ---------- Knöpfe im Auto und in der Benachrichtigung ---------- */
    private fun cmd(a: String) = SessionCommand(a, Bundle.EMPTY)
    private fun button(icon: Int, name: String, action: String, slot: Int) =
        CommandButton.Builder(icon).setDisplayName(name).setSessionCommand(cmd(action)).setSlots(slot).build()
    private fun buttons() = ImmutableList.of(
        button(CommandButton.ICON_SKIP_BACK_15, "15 Sekunden zurück", "back", CommandButton.SLOT_BACK),
        button(CommandButton.ICON_SKIP_FORWARD_30, "30 Sekunden vor", "forward", CommandButton.SLOT_FORWARD),
        button(CommandButton.ICON_NEXT, "Nächste Folge", "next", CommandButton.SLOT_OVERFLOW),
        button(CommandButton.ICON_PLAYBACK_SPEED, "Tempo", "speed", CommandButton.SLOT_OVERFLOW),
    )

    fun setSleep(seconds: Int) {
        sleepEnd = seconds < 0; sleepAt = if (seconds > 0) System.currentTimeMillis() + seconds * 1000L else 0
        player.pauseAtEndOfMediaItems = sleepEnd
    }

    /* ---------- Hörstand ---------- */
    private val tick = object : Runnable {
        override fun run() {
            if (sleepAt in 1..System.currentTimeMillis()) { setSleep(0); player.pause(); return }
            if (++ticks % 5 == 0) saveProgress()
            if (player.isPlaying) main.postDelayed(this, 1000)
        }
    }
    private fun key(i: MediaItem?) = i?.mediaId?.removePrefix("ep:")
    private fun saveProgress() {
        val k = key(player.currentMediaItem) ?: return
        if (player.playbackState == Player.STATE_IDLE || player.duration <= 0) return
        val d = player.duration / 1000.0; val t = player.currentPosition / 1000.0
        Store.setProgress(k, t, d, player.playbackState == Player.STATE_ENDED || t >= d - 1)
    }
    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(on: Boolean) {
            if (on && sleepAt in 1..System.currentTimeMillis()) setSleep(0) // während der Pause abgelaufen
            main.removeCallbacks(tick); if (on) main.postDelayed(tick, 1000) else saveProgress()
        }
        override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) { saveProgress(); setSleep(0) } }
        override fun onPlayWhenReadyChanged(on: Boolean, reason: Int) {
            if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) { saveProgress(); setSleep(0) }
        }
        override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
            val k = key(old.mediaItem) ?: return
            if (k == key(new.mediaItem) || old.positionMs <= 0) return
            Store.setProgress(k, old.positionMs / 1000.0, 0.0, reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION)
        }
        override fun onMediaItemTransition(i: MediaItem?, reason: Int) {
            val ep = key(i)?.let(Store::find) ?: return
            Store.setCurrent(ep)
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) return
            // Nach dem Weiterspringen: gehörte Folge entfernen und an der gemerkten Stelle einsteigen.
            main.post {
                if (key(player.currentMediaItem) != ep.key) return@post
                if (player.currentMediaItemIndex > 0) player.removeMediaItems(0, player.currentMediaItemIndex)
                val start = Store.startMs(ep); if (start > 0 && player.currentPosition < 2000) player.seekTo(start)
                session.notifyChildrenChanged(QUEUE, Store.queue().size, null)
            }
        }
    }

    /* ---------- Einträge ---------- */
    fun playlist(ep: Ep) = listOf(item(ep)) + Store.queue().filter { it.key != ep.key }.map(::item)
    private fun item(ep: Ep): MediaItem {
        val p = Store.progress(ep.key); val d = if (p.d > 0) p.d else ep.dur
        val x = Bundle()
        val status = when {
            p.t > 3 && d > 0 -> { x.putDouble(MediaConstants.EXTRAS_KEY_COMPLETION_PERCENTAGE, (p.t / d).coerceIn(0.0, 1.0)); MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_PARTIALLY_PLAYED }
            p.done -> MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_FULLY_PLAYED
            else -> MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_NOT_PLAYED
        }
        x.putInt(MediaConstants.EXTRAS_KEY_COMPLETION_STATUS, status)
        val m = MediaMetadata.Builder().setTitle(ep.title).setArtist(ep.podTitle).setSubtitle(ep.podTitle).setArtworkUri(ArtProvider.uri(this, ep.art))
            .setMediaType(MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE).setIsBrowsable(false).setIsPlayable(true).setExtras(x).build()
        return MediaItem.Builder().setMediaId("ep:" + ep.key).setUri(ep.url).setMediaMetadata(m).build()
    }
    private fun folder(id: String, title: String, sub: String? = null, art: String? = null, type: Int = MediaMetadata.MEDIA_TYPE_FOLDER_PODCASTS, extras: Bundle = Bundle()) =
        MediaItem.Builder().setMediaId(id).setMediaMetadata(
            MediaMetadata.Builder().setTitle(title).setSubtitle(sub).setArtworkUri(art?.let { ArtProvider.uri(this, it) })
                .setMediaType(type).setIsBrowsable(true).setIsPlayable(false).setExtras(extras).build()
        ).build()

    /** Netzzugriffe möglich, daher nur im Hintergrund. */
    fun children(id: String): List<MediaItem> = when {
        id == ROOT -> listOf(
            folder(CONTINUE, "Weiterhören"), folder(NEW, "Neue Folgen"),
            folder(SUBS, "Abos", extras = Bundle().apply { putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM) }),
            folder(QUEUE, "Warteliste"),
        )
        id == CONTINUE -> Store.recent().filter { val p = Store.progress(it.key); !p.done || p.t > 0 }.map(::item)
        id == NEW -> Store.subs().let { if (it.isEmpty()) emptyList() else Directory.latest(it) }.map(::item)
        id == SUBS -> Store.subs().map { folder("pod:" + it.id, it.title, it.author, it.art, MediaMetadata.MEDIA_TYPE_PODCAST) }
        id == QUEUE -> Store.queue().map(::item)
        id.startsWith("pod:") -> Store.subs().find { "pod:" + it.id == id }?.let(Directory::episodes).orEmpty().map(::item)
        else -> emptyList()
    }

    val callback = object : MediaLibrarySession.Callback {
        override fun onConnect(s: MediaSession, c: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val cmds = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
            listOf("back", "forward", "next", "speed").forEach { cmds.add(cmd(it)) }
            return MediaSession.ConnectionResult.AcceptedResultBuilder(s).setAvailableSessionCommands(cmds.build()).build()
        }
        override fun onCustomCommand(s: MediaSession, c: MediaSession.ControllerInfo, command: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
            when (command.customAction) {
                "back" -> player.seekBack()
                "forward" -> player.seekForward()
                "next" -> player.seekToNextMediaItem()
                "speed" -> Store.edit(org.json.JSONObject().put("rate", (SPEEDS.firstOrNull { it > Store.rate() + 0.01f } ?: SPEEDS[0]).toString().toDouble()))
                else -> return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
        override fun onGetLibraryRoot(s: MediaLibrarySession, b: MediaSession.ControllerInfo, p: LibraryParams?) =
            Futures.immediateFuture(LibraryResult.ofItem(folder(ROOT, "Lauscher", type = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED), p))
        override fun onGetItem(s: MediaLibrarySession, b: MediaSession.ControllerInfo, id: String): ListenableFuture<LibraryResult<MediaItem>> {
            val i = Store.find(id.removePrefix("ep:"))?.let(::item) ?: Store.subs().find { "pod:" + it.id == id }?.let { folder(id, it.title, it.author, it.art, MediaMetadata.MEDIA_TYPE_PODCAST) }
                ?: (listOf(folder(ROOT, "Lauscher")) + children(ROOT)).find { it.mediaId == id }
            return Futures.immediateFuture(if (i != null) LibraryResult.ofItem(i, null) else LibraryResult.ofError(SessionError.ERROR_BAD_VALUE))
        }
        override fun onGetChildren(s: MediaLibrarySession, b: MediaSession.ControllerInfo, id: String, page: Int, size: Int, p: LibraryParams?) = paged(page, size, p) { children(id) }
        override fun onSearch(s: MediaLibrarySession, b: MediaSession.ControllerInfo, q: String, p: LibraryParams?): ListenableFuture<LibraryResult<Void>> {
            io.execute { val n = runCatching { Directory.search(q).size }.getOrDefault(0); main.post { if (instance != null) session.notifySearchResultChanged(b, q, n, p) } }
            return Futures.immediateFuture(LibraryResult.ofVoid(p))
        }
        override fun onGetSearchResult(s: MediaLibrarySession, b: MediaSession.ControllerInfo, q: String, page: Int, size: Int, p: LibraryParams?) = paged(page, size, p) { Directory.search(q).map(::item) }

        /** Android Auto schickt nur die Kennung (oder einen gesprochenen Suchbegriff); Adresse und Hörstand kommen von hier. */
        override fun onSetMediaItems(s: MediaSession, c: MediaSession.ControllerInfo, items: List<MediaItem>, index: Int, pos: Long): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val pick = items.getOrNull(index.coerceAtLeast(0))
            return io.submit(Callable {
                val q = pick?.requestMetadata?.searchQuery
                val ep = when {
                    !q.isNullOrBlank() -> Store.subs().find { it.title.contains(q, true) }?.let { Directory.episodes(it).firstOrNull() } ?: Directory.search(q).firstOrNull()
                    pick?.mediaId?.startsWith("ep:") == true -> Store.find(pick.mediaId.drop(3))
                    q != null -> Store.current() ?: Store.queue().firstOrNull()
                    else -> null
                } ?: throw UnsupportedOperationException("Folge nicht gefunden")
                Store.remember(listOf(ep))
                MediaSession.MediaItemsWithStartPosition(playlist(ep), 0, Store.startMs(ep))
            })
        }
        override fun onPlaybackResumption(s: MediaSession, c: MediaSession.ControllerInfo): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val ep = Store.current() ?: return Futures.immediateFailedFuture(UnsupportedOperationException())
            return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(playlist(ep), 0, Store.startMs(ep)))
        }
    }
    private fun paged(page: Int, size: Int, p: LibraryParams?, load: () -> List<MediaItem>): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = io.submit(Callable {
        try {
            val all = load(); val from = (page.toLong() * size).coerceIn(0, all.size.toLong()).toInt()
            LibraryResult.ofItemList(ImmutableList.copyOf(all.subList(from, (from.toLong() + size).coerceAtMost(all.size.toLong()).toInt())), p)
        } catch (e: Exception) { LibraryResult.ofError(SessionError.ERROR_IO) }
    })
}
