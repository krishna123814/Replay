package com.example.simplebrowser.phonelink

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

/** Transfer history: progress, pause, resume, cancel, delete. */
class LinkHistoryActivity : AppCompatActivity() {

    private class Row(
        val view: LinearLayout, val title: TextView, val bar: ProgressBar,
        val info: TextView, val pause: Button, val cancel: Button, val delete: Button
    )

    private lateinit var box: LinearLayout
    private lateinit var empty: TextView
    private val rows = HashMap<String, Row>()
    private var shown = emptyList<String>()
    private val h = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            refresh()
            h.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LinkHist.init(this)
        val pad = (16 * resources.displayMetrics.density).toInt()
        box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(pad, pad, pad, pad)
        empty = TextView(this)
        empty.text = "Abhi koi transfer nahi"
        val scroll = ScrollView(this)
        scroll.fitsSystemWindows = true
        scroll.addView(box)
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        h.post(tick)
    }

    override fun onPause() {
        h.removeCallbacks(tick)
        super.onPause()
    }

    private fun row(id: String): Row {
        val pad = (10 * resources.displayMetrics.density).toInt()
        val v = LinearLayout(this)
        v.orientation = LinearLayout.VERTICAL
        v.setPadding(0, pad, 0, pad)
        val title = TextView(this)
        title.textSize = 16f
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        bar.max = 100
        val info = TextView(this)
        info.textSize = 13f
        val buttons = LinearLayout(this)
        fun button(t: String, action: () -> Unit): Button {
            val b = Button(this)
            b.text = t
            b.setOnClickListener {
                action()
                refresh()
            }
            buttons.addView(b, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            return b
        }
        val pause = button("Pause") {
            val r = LinkHist.get(id)
            if (r != null) LinkHist.act(id, if (r.state == "run") "pause" else "resume")
        }
        val cancel = button("Cancel") { askCancel(id) }
        val delete = button("Delete") { askDelete(id) }
        v.addView(title)
        v.addView(bar)
        v.addView(info)
        v.addView(buttons)
        return Row(v, title, bar, info, pause, cancel, delete)
    }

    private fun askCancel(id: String) {
        AlertDialog.Builder(this)
            .setMessage("Ye transfer cancel karein? Dobara shuru se bhejna padega.")
            .setPositiveButton("Haan, cancel") { _, _ -> LinkHist.act(id, "cancel") }
            .setNegativeButton("Nahi", null)
            .show()
    }

    private fun askDelete(id: String) {
        val r = LinkHist.get(id) ?: return
        val d = AlertDialog.Builder(this)
            .setMessage(if (r.finished) "History se hatayein?" else "Transfer cancel karke history se hatayein?")
            .setPositiveButton("Hatao") { _, _ -> LinkHist.delete(this, id, false) }
            .setNegativeButton("Nahi", null)
        if (!r.toPc && r.state == "done" && r.uri.isNotEmpty()) {
            d.setNeutralButton("File bhi delete") { _, _ -> LinkHist.delete(this, id, true) }
        }
        d.show()
    }

    private fun refresh() {
        val list = LinkHist.visible()
        val ids = list.map { it.id }
        if (ids != shown || box.childCount == 0) {
            shown = ids
            box.removeAllViews()
            val head = TextView(this)
            head.text = "📜 Transfer history"
            head.textSize = 20f
            box.addView(head)
            if (ids.isEmpty()) box.addView(empty)
            for (id in ids) box.addView(rows.getOrPut(id) { row(id) }.view)
        }
        for (r in list) {
            val v = rows[r.id] ?: continue
            v.title.text = (if (r.toPc) "📤 PC ko: " else "📥 PC se: ") + r.name
            v.bar.progress = LinkHist.percent(r)
            v.info.text = "${LinkHist.percent(r)}%  ${LinkHist.human(r.done)} / ${LinkHist.human(r.size)}  •  ${LinkHist.status(r)}"
            v.pause.text = if (r.state == "run") "Pause" else "Resume"
            v.pause.isEnabled = r.state == "run" || r.state == "pause" || r.state == "fail"
            v.cancel.isEnabled = !r.finished && r.state != "save"
            v.delete.isEnabled = r.state != "save"
        }
    }
}
