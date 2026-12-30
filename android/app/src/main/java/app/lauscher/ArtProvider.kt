package app.lauscher

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Reicht Coverbilder an Android Auto weiter und hält sie im Cache. */
class ArtProvider : ContentProvider() {
    companion object {
        fun uri(c: Context, art: String): Uri? {
            val url = Directory.https(art).replace(Regex("/\\d+x\\d+(bb)?(-\\d+)?\\.(jpg|png|webp)$"), "/400x400bb.$3")
            if (!url.startsWith("https://")) return null
            val id = MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }.take(40)
            val p = c.getSharedPreferences("art", Context.MODE_PRIVATE)
            if (!p.contains(id)) p.edit().putString(id, url).apply()
            return Uri.parse("content://app.lauscher.art/$id")
        }
    }
    override fun onCreate() = true
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val c = context!!; val id = uri.lastPathSegment.orEmpty()
        val url = c.getSharedPreferences("art", Context.MODE_PRIVATE).getString(id, null)
        if (mode != "r" || url == null) throw FileNotFoundException(uri.toString())
        val dir = File(c.cacheDir, "art").apply { mkdirs() }; val file = File(dir, id)
        if (!file.exists()) {
            val tmp = File.createTempFile("art", null, dir)
            try {
                val h = URL(url).openConnection() as HttpURLConnection
                h.connectTimeout = 8000; h.readTimeout = 10000
                if (h.responseCode != 200) throw FileNotFoundException("HTTP ${h.responseCode}")
                h.inputStream.use { i -> tmp.outputStream().use { i.copyTo(it) } }
                tmp.renameTo(file)
            } catch (e: java.io.IOException) { throw FileNotFoundException(e.message) } finally { tmp.delete() }
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun getType(uri: Uri) = "image/*"
    override fun query(u: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) = null
    override fun insert(u: Uri, v: ContentValues?) = null
    override fun delete(u: Uri, s: String?, a: Array<String>?) = 0
    override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
}
