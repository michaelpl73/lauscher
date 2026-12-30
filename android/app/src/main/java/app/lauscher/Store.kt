package app.lauscher

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

class App : Application() {
    override fun onCreate() { super.onCreate(); Store.init(this) }
}

data class Pod(val id: String, val title: String, val author: String, val art: String, val feed: String) {
    constructor(j: JSONObject) : this(j.optString("id"), j.optString("title"), j.optString("author"), j.optString("art"), j.optString("feed"))
}

data class Ep(
    val key: String, val title: String, val url: String, val date: String, val dur: Double,
    val desc: String, val podId: String, val podTitle: String, val art: String,
) {
    constructor(j: JSONObject) : this(
        j.optString("key"), j.optString("title"), j.optString("url"), j.optString("date"), j.optDouble("dur", 0.0),
        j.optString("desc"), j.optString("podId"), j.optString("podTitle"), j.optString("art"),
    )
    fun json(): JSONObject = JSONObject().put("key", key).put("title", title).put("url", url).put("date", date).put("dur", dur)
        .put("desc", desc.take(1500)).put("podId", podId).put("podTitle", podTitle).put("art", art)
}

data class Progress(val t: Double = 0.0, val d: Double = 0.0, val done: Boolean = false)

/** Einzige Quelle für Abos, Warteliste und Hörstand. Oberfläche und Android Auto lesen beide hier. Format wie in app.js. */
object Store {
    private lateinit var prefs: SharedPreferences
    private var s = JSONObject()
    private val known = object : LinkedHashMap<String, Ep>() {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Ep>) = size > 3000
    }
    /** Steigt bei jeder Änderung, damit die Oberfläche weiß, wann sie neu lesen muss. */
    @Volatile var rev = 0; private set
    /** Wird nach Änderungen durch die Oberfläche gerufen, mit den Namen der geänderten Felder. */
    @Volatile var onEdit: ((Set<String>) -> Unit)? = null

    @Synchronized fun init(c: Context) {
        prefs = c.getSharedPreferences("lauscher", Context.MODE_PRIVATE)
        s = runCatching { JSONObject(prefs.getString("state", "{}")!!) }.getOrDefault(JSONObject())
        for (k in listOf("subs", "queue", "recent")) if (s.optJSONArray(k) == null) s.put(k, JSONArray())
        if (s.optJSONObject("progress") == null) s.put("progress", JSONObject())
        known.clear()
    }
    private fun save() { rev++; prefs.edit().putString("state", s.toString()).apply() }

    @Synchronized fun json() = s.toString()
    @Synchronized private fun eps(k: String) = s.getJSONArray(k).objects().map(::Ep)
    fun queue() = eps("queue")
    fun recent() = eps("recent")
    @Synchronized fun subs() = s.getJSONArray("subs").objects().map(::Pod)
    @Synchronized fun current() = s.optJSONObject("current")?.let(::Ep)
    @Synchronized fun rate() = s.optDouble("rate", 1.0).coerceIn(0.5, 3.0).toFloat()
    @Synchronized fun country(): String = s.optString("country", "de").takeIf { it in listOf("de", "at", "ch") } ?: "de"
    @Synchronized fun progress(key: String) = s.getJSONObject("progress").optJSONObject(key)
        ?.let { Progress(it.optDouble("t", 0.0), it.optDouble("d", 0.0), it.optBoolean("done")) } ?: Progress()

    @Synchronized fun remember(list: List<Ep>) = list.forEach { known[it.key] = it }
    fun find(key: String): Ep? = synchronized(this) { known[key] } ?: (queue() + recent() + listOfNotNull(current())).find { it.key == key }

    /** Startstelle in Millisekunden; fast fertige Folgen beginnen von vorn. */
    fun startMs(ep: Ep): Long {
        val p = progress(ep.key); val d = if (p.d > 0) p.d else ep.dur
        return if (p.t > 3 && (d <= 0 || p.t < d - 5)) (p.t * 1000).toLong() else 0
    }

    fun edit(patch: JSONObject) {
        val changed = synchronized(this) {
            val c = listOf("subs", "queue", "rate", "country").filter { patch.has(it) }.toSet()
            c.forEach { s.put(it, patch.get(it)) }
            if (c.isNotEmpty()) save()
            c
        }
        if (changed.isNotEmpty()) onEdit?.invoke(changed)
    }

    @Synchronized fun setCurrent(ep: Ep) {
        if (current()?.key == ep.key && recent().firstOrNull()?.key == ep.key && queue().none { it.key == ep.key }) return
        s.put("current", ep.json())
        s.put("queue", arr(queue().filter { it.key != ep.key }))
        s.put("recent", arr((listOf(ep) + recent().filter { it.key != ep.key }).take(30)))
        save()
    }

    @Synchronized fun setProgress(key: String, t: Double, d: Double, done: Boolean) {
        val all = s.getJSONObject("progress"); val old = progress(key)
        all.put(key, JSONObject().put("t", if (done) 0.0 else t).put("d", if (d > 0) d else old.d)
            .put("done", done || (old.done && t < 5)).put("at", System.currentTimeMillis()))
        if (all.length() > 800) all.keys().asSequence().toList().sortedBy { all.getJSONObject(it).optLong("at") }.take(200).forEach { all.remove(it) }
        save()
    }
    private fun arr(l: List<Ep>) = JSONArray().apply { l.forEach { put(it.json()) } }
}

fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }
