package ai.samvix.rec

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.net.Uri
import android.provider.DocumentsContract
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import kotlin.concurrent.thread
import android.widget.*
import androidx.work.*
import java.util.concurrent.TimeUnit

class MainActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("rec", MODE_PRIVATE) }
    private lateinit var status: TextView

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 120, 48, 48) }
        status = TextView(this).apply { textSize = 16f }
        box.addView(status)
        fun button(label: String, act: () -> Unit) =
            box.addView(Button(this).apply { text = label; setOnClickListener { act() } })
        button("1. Connect SamvixAI account") { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(BuildConfig.SERVER + "/rec/connect"))) }
        button("2. Allow phone permission") { connected { requestPermissions(arrayOf(Manifest.permission.READ_PHONE_STATE), 1) } }
        button("3. Select call recording folder") { connected { pickFolder() } }
        button("Sync now") { connected { SyncWorker.runSoon(this, 0); status.text = "Sync started. Reopen to see the result." } }
        setContentView(box)
        WorkManager.getInstance(this).enqueueUniquePeriodicWork("periodic", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES).build())
        pair(intent)
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); pair(i) }
    override fun onResume() { super.onResume(); show() }

    private fun pair(i: Intent) {
        val token = i.data?.getQueryParameter("token") ?: return
        i.data = null
        thread {
            val name = try {
                val req = Request.Builder().url(BuildConfig.SERVER + "/api/rec/me").header("X-Device-Token", token).build()
                OkHttpClient().newCall(req).execute().use {
                    if (it.isSuccessful) JSONObject(it.body!!.string()).getString("name") else null
                }
            } catch (e: Exception) { null }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (name == null) Toast.makeText(this, "Could not verify the account. Try again.", Toast.LENGTH_LONG).show()
                else AlertDialog.Builder(this).setTitle("Connect to $name?")
                    .setMessage("Calls from this account will sync from this phone.")
                    .setPositiveButton("Connect") { _, _ ->
                        prefs.edit().putString("token", token).putString("account", name).apply(); show()
                    }
                    .setNegativeButton("Cancel", null).show()
            }
        }
    }

    private fun connected(act: () -> Unit) {
        if (prefs.contains("token")) act()
        else Toast.makeText(this, "Connect your SamvixAI account first", Toast.LENGTH_LONG).show()
    }

    private fun pickFolder() {
        val root = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:")
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            .putExtra(DocumentsContract.EXTRA_INITIAL_URI, root)
            .putExtra("android.content.extra.SHOW_ADVANCED", true), 2)
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        val uri = data?.data ?: return
        if (code != 2 || result != RESULT_OK) return
        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        prefs.edit().putString("folder", uri.toString()).apply()
        show()
    }

    private fun show() {
        status.text = "Account: ${if (prefs.contains("token")) prefs.getString("account", "connected") else "not connected"}\n" +
            "Folder: ${prefs.getString("folder", null)?.substringAfterLast("%3A") ?: "not selected"}\n" +
            "Last sync: ${prefs.getString("last", "never")}\n"
    }
}
