@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package app.lauscher

import android.content.ComponentName
import android.content.Context
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import androidx.test.core.app.ApplicationProvider
import com.google.common.util.concurrent.ListenableFuture
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private var service: ServiceController<PlaybackService>? = null
    private var browser: MediaBrowser? = null
    private fun ep(k: String, dur: Double = 100.0) = Ep(k, "Folge $k", "https://audio.test/$k.mp3", "2026-12-28T10:00:00Z", dur, "Text", "it:1", "Podcast", "https://img.test/a/600x600bb.jpg")
    private fun queue(vararg k: String) = JSONObject().put("queue", JSONArray(k.map { ep(it).json() }))

    @Before fun reset() { app.getSharedPreferences("lauscher", 0).edit().clear().commit(); Store.init(app) }
    @After fun close() { browser?.release(); service?.destroy(); shadowOf(Looper.getMainLooper()).idle() }

    private fun <T> await(f: ListenableFuture<T>): T {
        repeat(500) { shadowOf(Looper.getMainLooper()).idle(); if (f.isDone) return f.get(); Thread.sleep(10) }
        throw AssertionError("Zeitüberschreitung")
    }
    private fun until(what: String, c: () -> Boolean) { repeat(300) { shadowOf(Looper.getMainLooper()).idle(); if (c()) return; Thread.sleep(10) }; fail(what) }
    /** Verbindet sich so wie Android Auto: als fremder MediaBrowser am Dienst. */
    private fun connect(): MediaBrowser {
        val s = Robolectric.buildService(PlaybackService::class.java).create(); service = s
        val intent = android.content.Intent("androidx.media3.session.MediaLibraryService")
        val name = ComponentName(app, PlaybackService::class.java)
        shadowOf(app as android.app.Application).setComponentNameAndServiceForBindService(name, s.get().onBind(intent))
        return await(MediaBrowser.Builder(app, SessionToken(app, name)).buildAsync()).also { browser = it }
    }

    @Test fun lookupParsen() {
        val j = JSONObject("""{"results":[{"kind":"podcast","collectionId":7,"feedUrl":"x"},
            {"episodeUrl":"http://a.test/1.mp3","episodeGuid":"g1","trackName":"Alt","collectionId":7,"collectionName":"P","releaseDate":"2026-01-01T00:00:00Z","trackTimeMillis":60000},
            {"episodeUrl":"https://a.test/2.mp3","trackId":22,"trackName":"Neu","collectionId":7,"collectionName":"P","releaseDate":"2026-02-01T00:00:00Z"}]}""")
        val e = Directory.parseLookup(j)
        assertEquals(listOf("22", "g1"), e.map { it.key }); assertEquals("https://a.test/1.mp3", e[1].url); assertEquals(60.0, e[1].dur, 0.0); assertEquals("it:7", e[0].podId)
    }
    @Test fun rssParsen() {
        val x = """<?xml version="1.0"?><rss xmlns:itunes="i"><channel><title>K</title><itunes:image href="https://k.test/k.jpg"/>
            <item><title>Eins &amp; mehr</title><guid>g</guid><pubDate>Mon, 28 Dec 2026 10:00:00 GMT</pubDate><itunes:duration>1:02:03</itunes:duration>
            <description><![CDATA[<p>Hallo <b>Welt</b></p>]]></description><enclosure url="http://a.test/a.mp3"/></item><item><title>ohne Audio</title></item></channel></rss>"""
        val e = Directory.parseRss(x.byteInputStream(), Pod("rss:u", "K", "", "https://k.test/c.jpg", "u")).single()
        assertEquals("Eins & mehr", e.title); assertEquals(3723.0, e.dur, 0.0); assertEquals("Hallo Welt", e.desc); assertEquals("2026-12-28T10:00:00Z", e.date); assertEquals("https://k.test/c.jpg", e.art)
    }
    @Test fun hoerstandUeberlebtNeustart() {
        Store.edit(queue("a", "b")); Store.setCurrent(ep("a")); Store.setProgress("a", 42.0, 100.0, false); Store.setProgress("b", 99.0, 100.0, false)
        Store.init(app)
        assertEquals("a", Store.current()!!.key); assertEquals(listOf("b"), Store.queue().map { it.key })
        assertEquals(42_000L, Store.startMs(ep("a"))); assertEquals(0L, Store.startMs(ep("b")))
        Store.setProgress("a", 100.0, 100.0, true); assertTrue(Store.progress("a").done); assertEquals(0L, Store.startMs(ep("a")))
    }
    @Test fun autoZeigtBibliothek() {
        Store.edit(queue("q1").put("subs", JSONArray().put(JSONObject().put("id", "it:1").put("title", "Mein Abo"))))
        Store.setCurrent(ep("a")); Store.setProgress("a", 50.0, 100.0, false)
        val b = connect(); val root = await(b.getLibraryRoot(null)).value!!
        fun kids(id: String) = await(b.getChildren(id, 0, 100, null)).value!!.toList()
        val tabs = kids(root.mediaId)
        assertEquals(listOf("Weiterhören", "Neue Folgen", "Abos", "Warteliste"), tabs.map { it.mediaMetadata.title.toString() })
        assertEquals(listOf("ep:a"), kids(PlaybackService.CONTINUE).map { it.mediaId }); assertEquals(listOf("ep:q1"), kids(PlaybackService.QUEUE).map { it.mediaId })
        val pod = kids(PlaybackService.SUBS).single(); assertEquals("pod:it:1", pod.mediaId); assertEquals(true, pod.mediaMetadata.isBrowsable)
        assertEquals("content", kids(PlaybackService.QUEUE)[0].mediaMetadata.artworkUri!!.scheme)
        listOf("back", "forward", "next", "speed").forEach { assertTrue(it, b.isSessionCommandAvailable(SessionCommand(it, android.os.Bundle.EMPTY))) }
    }
    @Test fun autoStartetFolgeNurMitKennung() {
        Store.edit(queue("q1", "q2")); Store.setProgress("q1", 30.0, 100.0, false)
        val b = connect(); val p = service!!.get().player
        b.setMediaItem(MediaItem.Builder().setMediaId("ep:q1").build())
        until("Folge geladen") { p.currentMediaItem?.mediaId == "ep:q1" }
        assertEquals("https://audio.test/q1.mp3", p.currentMediaItem!!.localConfiguration!!.uri.toString())
        assertEquals(30_000L, p.currentPosition); assertEquals(2, p.mediaItemCount)
        until("aktuelle Folge gemerkt") { Store.current()?.key == "q1" }; assertEquals(listOf("q2"), Store.queue().map { it.key })
        // Warteliste am Handy ändern wirkt sofort im Player, ohne die laufende Folge zu stören
        Store.edit(queue("x", "y", "z")); until("Warteliste übernommen") { p.mediaItemCount == 4 }; assertEquals("ep:q1", p.currentMediaItem!!.mediaId)
        // Nächste Folge
        b.sendCustomCommand(SessionCommand("next", android.os.Bundle.EMPTY), android.os.Bundle.EMPTY)
        until("weitergesprungen") { p.currentMediaItem?.mediaId == "ep:x" && p.currentMediaItemIndex == 0 }
        assertEquals(listOf("y", "z"), Store.queue().map { it.key }); assertEquals(30.0, Store.progress("q1").t, 0.1); assertFalse(Store.progress("q1").done)
        b.sendCustomCommand(SessionCommand("speed", android.os.Bundle.EMPTY), android.os.Bundle.EMPTY)
        until("Tempo") { p.playbackParameters.speed == 1.2f }; assertEquals(1.2f, Store.rate())
    }
    @Test fun dienstStelltLetzteFolgeWiederHer() {
        Store.edit(queue("b")); Store.setCurrent(ep("a")); Store.setProgress("a", 12.0, 100.0, false)
        connect(); val p = service!!.get().player
        assertEquals("ep:a", p.currentMediaItem!!.mediaId); assertEquals(12_000L, p.currentPosition); assertEquals(2, p.mediaItemCount); assertEquals(Player.STATE_IDLE, p.playbackState)
    }
    @Test fun appBildschirmStartet() {
        connect(); val a = Robolectric.buildActivity(MainActivity::class.java).setup()
        val root = a.get().findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as android.view.ViewGroup
        val web = shadowOf(root.getChildAt(0) as android.webkit.WebView)
        assertEquals("https://appassets.androidplatform.net/web/index.html", web.lastLoadedUrl); assertNotNull(web.getJavascriptInterface("LauscherNative"))
        assertNotNull(app.assets.open("web/app.js")); a.pause().stop().destroy()
    }
    @Test fun coverNurAngemeldete() {
        Robolectric.setupContentProvider(ArtProvider::class.java, "app.lauscher.art")
        assertNull(ArtProvider.uri(app, "file:///data/x")); assertNotNull(ArtProvider.uri(app, "https://img.test/600x600bb.jpg"))
        assertThrows(java.io.FileNotFoundException::class.java) { app.contentResolver.openFileDescriptor(android.net.Uri.parse("content://app.lauscher.art/unbekannt"), "r") }
    }
}
