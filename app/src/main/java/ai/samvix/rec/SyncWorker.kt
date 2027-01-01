package ai.samvix.rec

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.work.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.asRequestBody
import org.json.JSONObject
import java.io.File
import java.util.Date
import java.util.concurrent.TimeUnit
import kotlin.math.abs

private data class Call(val id: String, val phone: String, val at: Long)

class SyncWorker(c: Context, p: WorkerParameters) : Worker(c, p) {
    private val http = OkHttpClient.Builder().writeTimeout(3, TimeUnit.MINUTES).build()
    private val phoneInName = Regex("(?<!\\d)(?:\\+?91[ -]?)?([6-9]\\d{4}[ -]?\\d{5})(?!\\d)")

    override fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences("rec", Context.MODE_PRIVATE)
        val token = prefs.getString("token", null) ?: return Result.success()
        val folder = prefs.getString("folder", null) ?: return Result.success()
        fun req(path: String) = Request.Builder().url(BuildConfig.SERVER + path).header("X-Device-Token", token)
        fun done(msg: String, r: Result): Result {
            prefs.edit().putString("last", "${Date()}: $msg").apply(); return r
        }
        return try {
            val pending = http.newCall(req("/api/rec/pending").build()).execute().use { r ->
                if (!r.isSuccessful) return done("server said ${r.code}", Result.success())
                val a = JSONObject(r.body!!.string()).getJSONArray("calls")
                (0 until a.length()).map { a.getJSONObject(it) }
                    .map { Call(it.getString("id"), it.getString("phone"), it.getLong("at")) }.toMutableList()
            }
            if (pending.isEmpty()) return done("no calls waiting", Result.success())
            val sent = prefs.getStringSet("sent", emptySet())!!.toMutableSet()
            val earliest = pending.minOf { it.at }
            val root = DocumentFile.fromTreeUri(applicationContext, Uri.parse(folder))!!
            var count = 0
            var stillWriting = false
            for (f in root.listFiles()) {
                val name = f.name ?: continue
                if (!f.isFile || f.lastModified() < earliest || f.uri.toString() in sent) continue
                if (System.currentTimeMillis() - f.lastModified() < 10_000) { stillWriting = true; continue }
                val secs = duration(f.uri) ?: continue
                val start = f.lastModified() - secs * 1000
                val inName = phoneInName.find(name)?.groupValues?.get(1)?.filter(Char::isDigit)
                // recording must begin shortly after the click, and any number in the filename must agree
                val fits = pending.filter {
                    start - it.at in -60_000L..180_000L &&
                        (inName == null || it.phone.filter(Char::isDigit).endsWith(inName))
                }
                if (inName == null && fits.map { it.phone }.distinct().size > 1) continue   // unclear: never guess
                val call = fits.minByOrNull { abs(start - it.at) } ?: continue
                if (upload(req("/api/rec/upload/${call.id}"), f.uri, name, secs)) {
                    sent.add(f.uri.toString()); pending.remove(call); count++
                }
            }
            prefs.edit().putStringSet("sent", sent).apply()
            done("uploaded $count, waiting ${pending.size}", if (stillWriting) Result.retry() else Result.success())
        } catch (e: Exception) {
            done("error ${e.message}", Result.retry())
        }
    }

    private fun duration(uri: Uri): Long? {
        val m = MediaMetadataRetriever()
        return try {
            m.setDataSource(applicationContext, uri)
            m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong()?.div(1000)
        } catch (e: Exception) { null } finally { m.release() }
    }

    private fun upload(req: Request.Builder, uri: Uri, name: String, secs: Long): Boolean {
        val tmp = File(applicationContext.cacheDir, "upload.tmp")
        applicationContext.contentResolver.openInputStream(uri)!!.use { i -> tmp.outputStream().use { i.copyTo(it) } }
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("duration", "$secs")
            .addFormDataPart("file", name, tmp.asRequestBody("application/octet-stream".toMediaType())).build()
        return try { http.newCall(req.post(body).build()).execute().use { it.isSuccessful } } finally { tmp.delete() }
    }

    companion object {
        fun runSoon(c: Context, delaySecs: Long) {
            WorkManager.getInstance(c).enqueueUniqueWork("sync", ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<SyncWorker>()
                    .setInitialDelay(delaySecs, TimeUnit.SECONDS)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .build())
        }
    }
}
