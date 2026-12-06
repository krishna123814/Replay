package com.example.simplebrowser.shell

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

/** Mini-Shizuku screen: pair -> connect -> freeform ON -> koi bhi app tap karke floating me kholo. */
class ShellFloatActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var etCode: EditText
    private lateinit var etPort: EditText
    private var all: List<ShellCore.AppItem> = emptyList()
    private var shown: List<ShellCore.AppItem> = emptyList()
    private val adapter = AppAdapter()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun btn(text: String, onClick: () -> Unit): Button = Button(this).apply {
        this.text = text
        isAllCaps = false
        textSize = 12f
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(4) }
    }

    private fun bg(block: () -> String) {
        Thread {
            val r = try { block() } catch (e: Throwable) { "Error: ${e.message}" }
            runOnUiThread { setStatus(r) }
        }.start()
    }

    private fun setStatus(s: String) {
        tvStatus.text = s
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(6))
        }
        header.addView(TextView(this).apply {
            text = "🧲  Any App Floating (mini-Shizuku)"
            textSize = 17f
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, dp(6))
        })
        tvStatus = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#FFB300"))
            setPadding(0, 0, 0, dp(6))
            text = "Status: —"
        }
        header.addView(tvStatus)

        header.addView(TextView(this).apply {
            text = "Step 1 · Pairing (ek baar)"
            textSize = 12f
            setTextColor(Color.LTGRAY)
        })
        header.addView(btn("Developer options / Wireless debugging kholo") {
            try { startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
            catch (_: Throwable) { startActivity(Intent(Settings.ACTION_SETTINGS)) }
        })
        header.addView(btn("Pairing shuru (notification me code daalo)") {
            ensureNotifPermission()
            ShellCore.startPairingFlow(applicationContext)
        })
        etCode = EditText(this).apply {
            hint = "ya yahan 6-digit pairing code (split-screen me)"
            inputType = InputType.TYPE_CLASS_NUMBER
            textSize = 13f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }
        etPort = EditText(this).apply {
            hint = "port (khali chhodo = auto)"
            inputType = InputType.TYPE_CLASS_NUMBER
            textSize = 13f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }
        header.addView(etCode)
        header.addView(etPort)
        header.addView(btn("Pair karo") {
            val code = etCode.text.toString()
            val port = etPort.text.toString().toIntOrNull() ?: -1
            if (code.length < 4) { setStatus("Code daalo"); return@btn }
            setStatus("Pairing…")
            bg { ShellCore.pair(applicationContext, code, port) }
        })

        header.addView(TextView(this).apply {
            text = "Step 2 · Connect aur Freeform"
            textSize = 12f
            setTextColor(Color.LTGRAY)
            setPadding(0, dp(6), 0, 0)
        })
        header.addView(btn("Connect (Wireless debugging ON + Wi-Fi)") {
            setStatus("Connect ho raha hai…")
            bg { ShellCore.connectAndServe(applicationContext) }
        })
        header.addView(btn("Freeform windows ON (ek baar)") {
            setStatus("Settings badal raha hoon…")
            bg { ShellCore.enableFreeform(applicationContext) }
        })
        header.addView(btn("Server start (debugging OFF ke baad bhi chalega)") {
            setStatus("Server start ho raha hai…")
            bg { ShellCore.startServer(applicationContext) }
        })
        header.addView(TextView(this).apply {
            text = "Restart ke baad bina Wi-Fi ke (TCP test)"
            textSize = 12f
            setTextColor(Color.LTGRAY)
            setPadding(0, dp(6), 0, 0)
        })
        header.addView(btn("🧪 TCP setup + test (pehle Connect karke)") {
            setStatus("TCP setup + test chal raha hai… (30 sec tak)")
            bg { TcpBoot.enable(applicationContext) }
        })
        header.addView(btn("📋 Pichhla boot result dekho") {
            bg { TcpBoot.lastResult(applicationContext) + "\nTCP mode: " + (if (TcpBoot.enabled(applicationContext)) "ON" else "OFF") }
        })
        header.addView(btn("TCP boot mode band karo") {
            bg { TcpBoot.disable(applicationContext) }
        })
        header.addView(androidx.appcompat.widget.SwitchCompat(this).apply {
            text = "🛡 Theft boost: location/net/airplane khud ON  "
            textSize = 12f
            setTextColor(Color.WHITE)
            isChecked = TheftBoost.enabled(applicationContext)
            setOnCheckedChangeListener { _, on -> TheftBoost.setEnabled(applicationContext, on) }
        })
        header.addView(btn("Theft boost test (abhi location/net check + ON)") {
            setStatus("Test chal raha hai…")
            bg { TheftBoost.ensure(applicationContext) }
        })
        header.addView(btn("🏦 Banking mode: debugging OFF") {
            bg { ShellCore.debuggingOff(applicationContext) }
        })

        header.addView(TextView(this).apply {
            text = "Step 3 · App chuno (tap = floating)"
            textSize = 12f
            setTextColor(Color.LTGRAY)
            setPadding(0, dp(6), 0, 0)
        })
        val et = EditText(this).apply {
            hint = "App search"
            textSize = 13f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            setSingleLine()
        }
        et.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { filter(s?.toString().orEmpty()) }
        })
        header.addView(et)

        val lv = ListView(this).apply {
            addHeaderView(header, null, false)
            adapter = this@ShellFloatActivity.adapter
            setOnItemClickListener { _, _, pos, _ ->
                val item = shown.getOrNull(pos - 1) ?: return@setOnItemClickListener
                setStatus("${item.label} khol raha hoon…")
                bg { ShellCore.launchFloating(this@ShellFloatActivity, item.pkg) }
            }
        }
        setContentView(lv)

        ShellCore.statusListener = { msg -> runOnUiThread { setStatus(msg) } }
        Thread {
            val list = try { ShellCore.listApps(applicationContext) } catch (_: Throwable) { emptyList() }
            runOnUiThread { all = list; filter("") }
        }.start()
        ShellKeepWorker.schedule(applicationContext)
        refreshState()
        // Screen khulte hi khud koshish: server nahi chal raha to connect + server start
        Thread {
            try {
                if (!ShellCore.serverCurrent(applicationContext) && Build.VERSION.SDK_INT >= 30) {
                    val r = ShellCore.connectAndServe(applicationContext)
                    runOnUiThread { setStatus(r) }
                }
            } catch (_: Throwable) { }
        }.start()
    }

    private fun ensureNotifPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 11)
        }
    }

    private fun refreshState() {
        Thread {
            val c = ShellCore.isConnected(applicationContext)
            val sv = ShellCore.serverAlive(applicationContext)
            runOnUiThread { setStatus("Status: adb " + (if (c) "✅" else "✗") + " · server " + (if (sv) "✅" else "✗")) }
        }.start()
    }

    private fun filter(q: String) {
        val s = q.trim().lowercase()
        shown = if (s.isEmpty()) all else all.filter {
            it.label.lowercase().contains(s) || it.pkg.lowercase().contains(s)
        }
        adapter.notifyDataSetChanged()
    }

    override fun onDestroy() {
        ShellCore.statusListener = null
        super.onDestroy()
    }

    private inner class AppAdapter : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int) = shown[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val item = shown[position]
            val row = (convertView as? LinearLayout) ?: LinearLayout(this@ShellFloatActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(6), dp(12), dp(6))
                addView(ImageView(context).apply { layoutParams = LinearLayout.LayoutParams(dp(36), dp(36)) })
                addView(TextView(context).apply {
                    textSize = 14f
                    setTextColor(Color.WHITE)
                    setPadding(dp(12), 0, 0, 0)
                })
            }
            val iv = row.getChildAt(0) as ImageView
            val tv = row.getChildAt(1) as TextView
            tv.text = item.label
            try { iv.setImageDrawable(packageManager.getApplicationIcon(item.pkg)) } catch (_: Throwable) { iv.setImageDrawable(null) }
            return row
        }
    }
}
