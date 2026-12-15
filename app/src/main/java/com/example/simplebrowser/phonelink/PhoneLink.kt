package com.example.simplebrowser.phonelink

import android.content.Context
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** PC (Lion Windows) se judne ki settings, encryption aur queue. */
object PhoneLink {
    const val PORT = 8765
    const val KEY_ON = "on"
    const val KEY_NOTIF = "notif"
    const val KEY_CLIP = "clip"
    const val KEY_FILES = "files"
    const val KEY_STATUS = "status"
    const val KEY_BROWSE = "browse"

    class Note(val seq: Long, val app: String, val title: String, val text: String)
    class Offer(val id: String, val name: String, val file: File)

    /** Nayi notification / file aane par long-poll ko jagane ke liye. */
    val lock = Object()
    val session: String = UUID.randomUUID().toString()
    private var seq = 0L
    private val notes = ArrayList<Note>()
    private val offers = ArrayList<Offer>()
    private val texts = ArrayList<Note>()

    @Volatile
    var running = false

    @Volatile
    var lastSeen = 0L

    fun prefs(c: Context) = c.getSharedPreferences("phone_link", Context.MODE_PRIVATE)

    fun flag(c: Context, k: String) = prefs(c).getBoolean(k, k != KEY_ON && k != KEY_BROWSE)

    fun setFlag(c: Context, k: String, v: Boolean) = prefs(c).edit().putBoolean(k, v).apply()

    fun code(c: Context): String {
        val p = prefs(c)
        p.getString("code", null)?.let { return it }
        return newCode(c)
    }

    fun newCode(c: Context): String {
        val abc = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val r = SecureRandom()
        val s = String(CharArray(10) { abc[r.nextInt(abc.length)] })
        prefs(c).edit().putString("code", s).apply()
        return s
    }

    fun addNote(app: String, title: String, text: String) = synchronized(lock) {
        seq++
        notes.add(Note(seq, app, title, text))
        while (notes.size > 50) notes.removeAt(0)
        lock.notifyAll()
    }

    fun notesAfter(after: Long): List<Note> = synchronized(lock) { notes.filter { it.seq > after } }

    fun clearNotes() = synchronized(lock) { notes.clear() }

    fun addOffer(o: Offer) = synchronized(lock) {
        offers.add(o)
        lock.notifyAll()
    }

    fun offers(): List<Offer> = synchronized(lock) { ArrayList(offers) }

    fun removeOffer(id: String) = synchronized(lock) {
        offers.filter { it.id == id }.forEach { it.file.delete() }
        offers.removeAll { it.id == id }
        Unit
    }

    /** Phone se PC ko bheja text / link; PC ke "textdone" tak rakha jata hai. */
    fun addText(value: String) = synchronized(lock) {
        seq++
        texts.add(Note(seq, "", "", value.take(100000)))
        while (texts.size > 20) texts.removeAt(0)
        lock.notifyAll()
    }

    fun texts(): List<Note> = synchronized(lock) { ArrayList(texts) }

    fun removeText(id: Long) = synchronized(lock) {
        texts.removeAll { it.seq == id }
        Unit
    }

    // ── encryption (Windows wale PhoneLink.cs jaisa hi) ───────────────
    private var cachedCode = ""
    private var cachedKey: SecretKeySpec? = null

    @Synchronized
    private fun key(code: String): SecretKeySpec {
        val old = cachedKey
        if (old != null && code == cachedCode) return old
        val md = MessageDigest.getInstance("SHA-256")
        val cb = code.toByteArray()
        var k = md.digest("LionPhoneLink1".toByteArray() + cb)
        repeat(100000) {
            md.update(k)
            k = md.digest(cb)
        }
        val spec = SecretKeySpec(k, "AES")
        cachedCode = code
        cachedKey = spec
        return spec
    }

    fun encrypt(code: String, plain: ByteArray): ByteArray {
        val nonce = ByteArray(12)
        SecureRandom().nextBytes(nonce)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key(code), GCMParameterSpec(128, nonce))
        c.updateAAD("s2c".toByteArray())
        return nonce + c.doFinal(plain)
    }

    fun decrypt(code: String, data: ByteArray): ByteArray {
        require(data.size > 28)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(code), GCMParameterSpec(128, data, 0, 12))
        c.updateAAD("c2s".toByteArray())
        return c.doFinal(data, 12, data.size - 12)
    }
}
