package com.example.simplebrowser.launcher

import android.app.Activity
import android.app.AlertDialog
import android.app.role.RoleManager
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/** Lion Launcher ki settings: default banao, gesture fix, grid/icon, secret word, PIN. */
@Suppress("DEPRECATION")
class LauncherSettingsActivity : Activity() {

    private lateinit var prefs: LauncherPrefs
    private lateinit var status: TextView
    private lateinit var gestureStatus: TextView

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = LauncherPrefs(this)
        val sv = ScrollView(this)
        sv.setBackgroundColor(Color.parseColor("#0E0E12"))
        sv.fitsSystemWindows = true
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(14), dp(14), dp(14), dp(24))
        sv.addView(col)
        setContentView(sv)

        fun title(t: String) = TextView(this).apply {
            text = t; setTextColor(Color.WHITE); textSize = 18f; setPadding(0, 0, 0, dp(8))
        }
        fun note(t: String) = TextView(this).apply {
            text = t; setTextColor(Color.parseColor("#B0FFFFFF")); textSize = 12f; setPadding(0, dp(4), 0, dp(10))
        }
        fun btn(t: String, a: () -> Unit) = Button(this).apply {
            text = t; isAllCaps = false; textSize = 13f
            setOnClickListener { a() }
            col.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.bottomMargin = dp(6) })
        }

        col.addView(title("🏠 Lion Launcher"))
        status = TextView(this).apply { setTextColor(Color.WHITE); textSize = 13f; setPadding(0, 0, 0, dp(8)) }
        col.addView(status)

        btn("🏠  Default launcher banao") { askDefault() }
        btn("▶  Launcher abhi kholo") { startActivity(Intent(this, LauncherActivity::class.java)) }
        col.addView(note("Default hatana ho to: Settings → Apps → Default apps → Home app."))

        col.addView(title("👆 Gesture navigation"))
        col.addView(note("Third-party launcher lagte hi Xiaomi/HyperOS neeche 3 buttons wapas laa deta hai. Ye option launcher khulte hi swipe gestures dobara lagata hai (mini-Shizuku server chahiye)."))
        val sw = Switch(this).apply {
            text = "Launcher chalte hi gesture fix lagao  "
            setTextColor(Color.WHITE)
            isChecked = prefs.gestureFix
            setOnCheckedChangeListener { _, on -> prefs.gestureFix = on }
        }
        col.addView(sw)
        gestureStatus = TextView(this).apply { setTextColor(Color.parseColor("#FFB300")); textSize = 12f; setPadding(0, dp(6), 0, dp(6)) }
        col.addView(gestureStatus)
        btn("👆  Gesture fix abhi lagao") {
            gestureStatus.text = "lagaa raha hun…"
            GestureFix.apply(this) { r -> runOnUiThread { gestureStatus.text = r } }
        }
        btn("⚙  Shell server (Shizuku) kholo") {
            startActivity(Intent(this, com.example.simplebrowser.shell.ShellFloatActivity::class.java))
        }

        col.addView(title("⚙ Launcher settings"))
        btn("Grid columns: ${prefs.columns}") { pick("Grid columns", intArrayOf(3, 4, 5, 6), prefs.columns) { prefs.columns = it; recreate() } }
        btn("Icon size: ${prefs.iconDp}") { pick("Icon size", intArrayOf(40, 48, 56, 64), prefs.iconDp) { prefs.iconDp = it; recreate() } }
        btn("Secret word (hidden apps)") {
            requirePin { askText("New secret word", false) { w -> if (w.isEmpty()) toast("Khali nahi ho sakta") else { prefs.secret = w; toast("Secret word save ho gaya") } } }
        }
        btn(if (prefs.hasPin()) "Change / remove PIN" else "Set PIN") {
            if (prefs.hasPin()) requirePin {
                askText("New PIN (min 4 digits)", true, neutralLabel = "Remove PIN", onNeutral = { prefs.setPin(null); toast("PIN hat gaya"); recreate() }) { savePin(it) }
            } else askText("Set PIN (min 4 digits)", true) { savePin(it) }
        }
        refreshStatus()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun isDefault(): Boolean = try {
        if (Build.VERSION.SDK_INT >= 29) getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_HOME)
        else {
            val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            packageManager.resolveActivity(i, 0)?.activityInfo?.packageName == packageName
        }
    } catch (_: Throwable) { false }

    private fun refreshStatus() {
        status.text = (if (isDefault()) "✅ Lion Launcher abhi default hai" else "❌ Lion Launcher default nahi hai") +
            "\nGesture value (force_fsg_nav_bar): ${GestureFix.currentValue(this)}"
    }

    private fun askDefault() {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                val rm = getSystemService(RoleManager::class.java)
                if (rm.isRoleAvailable(RoleManager.ROLE_HOME)) {
                    startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_HOME), 1)
                    return
                }
            }
            startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
        } catch (_: Exception) {
            try { startActivity(Intent(Settings.ACTION_SETTINGS)) } catch (_: Exception) { }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        refreshStatus()
        if (prefs.gestureFix) GestureFix.apply(this)
    }

    private fun savePin(p: String) {
        if (p.length < 4) toast("PIN kam se kam 4 digit ka ho")
        else { prefs.setPin(p); toast("PIN save ho gaya"); recreate() }
    }

    private fun requirePin(onOk: () -> Unit) {
        if (!prefs.hasPin()) { onOk(); return }
        askText("Enter PIN", true) { pin -> if (prefs.checkPin(pin)) onOk() else toast("Galat PIN") }
    }

    private fun dlg() = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)

    private fun pick(title: String, values: IntArray, current: Int, onPick: (Int) -> Unit) {
        dlg().setTitle(title)
            .setSingleChoiceItems(values.map { it.toString() }.toTypedArray(), values.indexOf(current)) { d, i -> onPick(values[i]); d.dismiss() }
            .show()
    }

    private fun askText(title: String, numeric: Boolean, neutralLabel: String? = null, onNeutral: (() -> Unit)? = null, onOk: (String) -> Unit) {
        val et = EditText(this)
        et.inputType = if (numeric) InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        et.maxLines = 1
        val box = FrameLayout(this)
        box.setPadding(dp(20), dp(8), dp(20), 0)
        box.addView(et)
        val b = dlg().setTitle(title).setView(box)
            .setPositiveButton("OK") { _, _ -> onOk(et.text.toString().trim()) }
            .setNegativeButton("Cancel", null)
        if (neutralLabel != null) b.setNeutralButton(neutralLabel) { _, _ -> onNeutral?.invoke() }
        val d = b.create()
        d.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        d.show()
        et.requestFocus()
    }
}
