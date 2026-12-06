package com.example.simplebrowser.myself

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Bundle
import android.util.AtomicFile
import android.webkit.JavascriptInterface
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.example.simplebrowser.routine.RoutineNet
import org.json.JSONObject
import java.io.File

/**
 * 🧘 Myself — assets/myself/index.html (WebView): quality, kamiya, goals, notes, journal.
 * Phone copy: filesDir/myself.json (AtomicFile). Backup = Export / Import (system file picker).
 * Server: GET dav/app_state/myself.json, save = POST api/local_state_save {kind:'myself'} (File Manager wala login). PIN server par nahi jata.
 */
class MyselfActivity : AppCompatActivity() {

    private lateinit var web: WebView
    private val dataFile by lazy { AtomicFile(File(filesDir, "myself.json")) }
    private var pendingExport = ""
    private var picking = false
    private var wasStopped = false

    private val createDoc = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            val ok = runCatching {
                contentResolver.openOutputStream(uri, "wt")!!.use { it.write(pendingExport.toByteArray()) }
            }.isSuccess
            toast(if (ok) "✅ Backup save ho gaya" else "⚠️ Backup save nahi hua")
        }
        pendingExport = ""
    }

    private val openDoc = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val text = runCatching {
                contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) }
            }.getOrNull()
            if (text == null) toast("⚠️ File padh nahi paya")
            else web.evaluateJavascript("window.onImport(${JSONObject.quote(text)})", null)
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.parseColor("#1A1E29")
        window.navigationBarColor = Color.parseColor("#131722")

        web = WebView(this)
        web.setBackgroundColor(Color.parseColor("#131722"))
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.addJavascriptInterface(Bridge(), "LionMe")
        web.webViewClient = WebViewClient()
        web.webChromeClient = object : WebChromeClient() {
            override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult): Boolean {
                AlertDialog.Builder(this@MyselfActivity)
                    .setMessage(message)
                    .setPositiveButton("OK") { _, _ -> result.confirm() }
                    .setOnCancelListener { result.cancel() }
                    .show()
                return true
            }

            override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult): Boolean {
                AlertDialog.Builder(this@MyselfActivity)
                    .setMessage(message)
                    .setPositiveButton("OK") { _, _ -> result.confirm() }
                    .setNegativeButton("Cancel") { _, _ -> result.cancel() }
                    .setOnCancelListener { result.cancel() }
                    .show()
                return true
            }
        }
        setContentView(web)
        web.fitsSystemWindows = true
        web.loadUrl("file:///android_asset/myself/index.html")

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                web.evaluateJavascript("window.onBack ? window.onBack() : false") { r ->
                    if (r != "true") finish()
                }
            }
        })
    }

    // App se bahar jaakar wapas aane par PIN dobara (file picker ke liye nahi)
    override fun onStop() {
        super.onStop()
        if (!picking) wasStopped = true
    }

    override fun onResume() {
        super.onResume()
        if (wasStopped) web.evaluateJavascript("window.lock && window.lock()", null)
        web.evaluateJavascript("window.sync && window.sync()", null)
        wasStopped = false
        picking = false
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    inner class Bridge {
        @JavascriptInterface
        fun load(): String = synchronized(dataFile) {
            try {
                dataFile.readFully().toString(Charsets.UTF_8)
            } catch (e: java.io.FileNotFoundException) {
                ""
            } catch (e: Exception) {
                "!" // padh nahi paya: page save band rakhega
            }
        }

        @JavascriptInterface
        fun save(json: String): Boolean = synchronized(dataFile) {
            var out: java.io.FileOutputStream? = null
            try {
                out = dataFile.startWrite()
                out.write(json.toByteArray(Charsets.UTF_8))
                dataFile.finishWrite(out)
                true
            } catch (e: Exception) {
                dataFile.failWrite(out)
                false
            }
        }

        @JavascriptInterface
        fun exportData(json: String, name: String) = runOnUiThread {
            pendingExport = json
            picking = true
            createDoc.launch(name)
        }

        /** Async server call. Jawab: window.onNet(id, ok, '{"code":..,"body":".."}') ya error text */
        @JavascriptInterface
        fun http(id: Int, method: String, path: String, body: String) {
            RoutineNet.io.execute {
                var ok = false
                val payload = try {
                    val (code, txt) = RoutineNet.http(applicationContext, method, path, body)
                    ok = true
                    JSONObject().put("code", code).put("body", txt).toString()
                } catch (e: Exception) {
                    e.message ?: "network error"
                }
                runOnUiThread {
                    if (!isDestroyed) web.evaluateJavascript("window.onNet($id,$ok,${JSONObject.quote(payload)})", null)
                }
            }
        }

        @JavascriptInterface
        fun importData() = runOnUiThread {
            picking = true
            openDoc.launch(arrayOf("*/*"))
        }
    }
}
