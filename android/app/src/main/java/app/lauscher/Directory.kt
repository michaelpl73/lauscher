package app.lauscher

import android.util.Xml
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap

/** Podcast-Verzeichnis für Android Auto. Nur im Hintergrund aufrufen. */
object Directory {
    private const val API = "https://itunes.apple.com"
    private val cache = ConcurrentHashMap<String, Pair<Long, List<Ep>>>()

    private fun <T> open(url: String, read: (InputStream) -> T): T {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 15_000
        try {
            if (c.responseCode != 200) throw java.io.IOException("HTTP ${c.responseCode}")
            return c.inputStream.use(read)
        } finally { c.disconnect() }
    }
    private fun json(path: String) = JSONObject(open(API + path) { it.readBytes().decodeToString() })
    private fun cached(key: String, load: () -> List<Ep>): List<Ep> {
        cache[key]?.let { if (System.currentTimeMillis() - it.first < 600_000) { Store.remember(it.second); return it.second } }
        return load().also { cache[key] = System.currentTimeMillis() to it; Store.remember(it) }
    }

    fun episodes(pod: Pod): List<Ep> = cached("pod/${pod.id}") {
        if (pod.id.startsWith("rss:")) feed(pod)
        else parseLookup(json("/lookup?id=${enc(pod.id.drop(3))}&country=${Store.country()}&media=podcast&entity=podcastEpisode&limit=50"))
            .ifEmpty { if (pod.feed.isNotEmpty()) feed(pod) else emptyList() }
    }

    /** Neue Folgen aller Abos; Verzeichnis-Abos gebündelt in einer Anfrage. */
    fun latest(subs: List<Pod>): List<Ep> = cached("new/" + subs.joinToString { it.id }) {
        val (it, rss) = subs.partition { p -> p.id.startsWith("it:") }
        val parts = it.chunked(20).map { part -> runCatching {
            parseLookup(json("/lookup?id=${part.joinToString(",") { p -> enc(p.id.drop(3)) }}&country=${Store.country()}&media=podcast&entity=podcastEpisode&limit=8"))
        } } + rss.map { p -> runCatching { feed(p).take(8) } }
        if (parts.isNotEmpty() && parts.all { r -> r.isFailure }) throw parts.first().exceptionOrNull()!!
        parts.flatMap { r -> r.getOrDefault(emptyList()) }.sortedByDescending { e -> e.date }.take(40)
    }

    /** Für die Sprachsuche: passende Podcasts, davon die neuesten Folgen. */
    fun search(q: String): List<Ep> = cached("q/" + q.lowercase()) {
        val ids = json("/search?media=podcast&entity=podcast&country=${Store.country()}&limit=5&term=${enc(q)}")
            .getJSONArray("results").objects().map { it.optLong("collectionId") }.filter { it > 0 }
        if (ids.isEmpty()) return@cached emptyList()
        val all = parseLookup(json("/lookup?id=${ids.joinToString(",")}&country=${Store.country()}&media=podcast&entity=podcastEpisode&limit=6")).groupBy { it.podId }
        ids.flatMap { all["it:$it"].orEmpty() }
    }

    fun parseLookup(j: JSONObject): List<Ep> {
        val all = j.getJSONArray("results").objects()
        return all.filter { it.optString("episodeUrl").isNotEmpty() }.map {
            Ep(
                key = it.optString("episodeGuid").ifEmpty { it.optLong("trackId").toString() }, title = it.optString("trackName"),
                url = https(it.optString("episodeUrl")), date = it.optString("releaseDate"), dur = it.optDouble("trackTimeMillis", 0.0) / 1000,
                desc = it.optString("description"), podId = "it:" + it.optLong("collectionId"), podTitle = it.optString("collectionName"),
                art = it.optString("artworkUrl600").ifEmpty { it.optString("artworkUrl160") },
            )
        }.sortedByDescending { it.date }
    }

    private fun feed(pod: Pod) = open(https(pod.feed.ifEmpty { pod.id.removePrefix("rss:") })) { parseRss(it, pod) }

    fun parseRss(input: InputStream, pod: Pod): List<Ep> {
        val x = Xml.newPullParser().apply { setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false); setInput(input, null) }
        val out = ArrayList<Ep>(); var f: HashMap<String, String>? = null
        while (x.next() != XmlPullParser.END_DOCUMENT && out.size < 300) {
            val name = x.name?.lowercase()
            if (x.eventType == XmlPullParser.START_TAG) {
                if (name == "item") { f = HashMap(); continue }
                val m = f ?: continue
                when (name) {
                    "title", "guid", "pubdate", "itunes:duration", "description" -> if (x.depth > 0) m.putIfAbsent(name, text(x))
                    "enclosure" -> m.putIfAbsent("url", x.getAttributeValue(null, "url").orEmpty())
                    "itunes:image" -> m.putIfAbsent("art", x.getAttributeValue(null, "href").orEmpty())
                }
            } else if (x.eventType == XmlPullParser.END_TAG && name == "item") {
                val m = f ?: continue; f = null
                val url = https(m["url"].orEmpty()); if (!url.startsWith("http")) continue
                out += Ep(
                    key = m["guid"].orEmpty().ifEmpty { url }, title = m["title"].orEmpty().ifEmpty { "Ohne Titel" }, url = url, date = iso(m["pubdate"].orEmpty()),
                    dur = m["itunes:duration"].orEmpty().split(":").fold(0.0) { a, v -> a * 60 + (v.trim().toDoubleOrNull() ?: 0.0) },
                    desc = android.text.Html.fromHtml(m["description"].orEmpty(), 0).toString().trim(), podId = pod.id, podTitle = pod.title,
                    art = m["art"].orEmpty().ifEmpty { pod.art },
                )
            }
        }
        return out.sortedByDescending { it.date }
    }
    private fun text(x: XmlPullParser): String {
        val b = StringBuilder(); val depth = x.depth
        while (true) when (x.next()) {
            XmlPullParser.TEXT -> b.append(x.text)
            XmlPullParser.END_TAG -> if (x.depth == depth) return b.toString().trim()
            XmlPullParser.END_DOCUMENT -> return b.toString().trim()
        }
    }
    private fun iso(d: String) = runCatching { ZonedDateTime.parse(d, DateTimeFormatter.RFC_1123_DATE_TIME) }
        .recoverCatching { java.text.SimpleDateFormat("EEE, d MMM yyyy HH:mm:ss z", java.util.Locale.US).parse(d)!!.toInstant().atZone(java.time.ZoneOffset.UTC) }
        .map { DateTimeFormatter.ISO_INSTANT.format(it.toInstant()) }.getOrDefault("")
    fun https(u: String) = if (u.startsWith("http://") && !Regex("^http://[^/]*:\\d").containsMatchIn(u)) "https://" + u.drop(7) else u
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}
