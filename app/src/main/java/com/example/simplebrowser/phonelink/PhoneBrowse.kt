package com.example.simplebrowser.phonelink

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

/** PC ko phone ke folder aur file dikhana (sirf padhna, badalna / hatana nahi). */
object PhoneBrowse {

    fun allowed(c: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else c.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    /** Raasta hamesha phone storage ke andar hi rahe ("../" se bahar na ja sake). */
    private fun inside(root: File, path: String): File {
        val base = root.canonicalFile
        val f = File(base, path).canonicalFile
        require(f == base || f.path.startsWith(base.path + File.separator)) { "Galat raasta" }
        return f
    }

    fun list(root: File, path: String, res: JSONObject) {
        val all = inside(root, path).listFiles() ?: throw IllegalStateException("Ye folder khul nahi sakta")
        val sorted = all.sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() })
        val items = JSONArray()
        for (f in sorted.take(MAX)) {
            val dir = f.isDirectory
            items.put(
                JSONObject().put("name", f.name).put("dir", dir)
                    .put("size", if (dir) 0L else f.length()).put("time", f.lastModified())
            )
        }
        res.put("items", items).put("more", sorted.size - minOf(sorted.size, MAX))
    }

    fun read(root: File, path: String, offset: Long, res: JSONObject) {
        val f = inside(root, path)
        if (!f.isFile) throw IllegalStateException("File nahi mili")
        RandomAccessFile(f, "r").use {
            it.seek(offset)
            val buf = ByteArray(CHUNK)
            val n = it.read(buf).coerceAtLeast(0)
            res.put("data", Base64.encodeToString(buf, 0, n, Base64.NO_WRAP))
            res.put("size", it.length())
            res.put("last", n == 0 || offset + n >= it.length())
        }
    }

    private const val MAX = 3000
    private const val CHUNK = 512 * 1024
}
