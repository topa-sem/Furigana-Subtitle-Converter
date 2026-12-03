package io.github.topasem.furigana.app

import android.content.Context
import android.net.Uri
import io.github.topasem.furigana.core.SudachiEngine
import java.io.BufferedInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

// The Japanese dictionary (SudachiDict "core") is too big to ship inside the app, so it is
// downloaded once (or imported from a file) and kept in the app's private storage.
//
// It comes from the sudachidict-core package on PyPI, the very file the desktop version installs
// with pip, so both versions give the same readings. (The .zip files on SudachiDict's own download
// site hold the dictionary in an older format that this Sudachi version no longer reads.)

const val DICT_VERSION = "20261015"
const val DICT_URL = "https://files.pythonhosted.org/packages/3d/6a/9dddc36e33ff7f86e394315a77b90d0f41bfd161e011d77a8397662d53e0/" +
    "sudachidict_core-$DICT_VERSION-py3-none-any.whl"
/** SHA-256 of system.dic inside that package (from its RECORD file). */
private const val DICT_SHA256 = "e815659f6ad6f6118725103d47d317d660276ff3a15f668f8fc123ec3c4e6646"
const val DICT_DOWNLOAD_MB = 77
const val DICT_INSTALLED_MB = 202

class DictionaryStore(context: Context) {
    private val dir = File(context.filesDir, "sudachi")
    val file = File(dir, "system_core.dic")

    val installed: Boolean get() = file.isFile && file.length() > 1_000_000

    /** Version of the installed dictionary ("imported" if it came from a file). */
    val version: String? get() = File(dir, "VERSION").takeIf { it.isFile }?.readText()?.trim()

    /** Download and unpack the dictionary. [progress] gets (bytes done, total bytes or -1). */
    fun download(progress: (Long, Long) -> Unit) {
        val conn = URL(DICT_URL).openConnection() as HttpURLConnection
        conn.connectTimeout = 20_000
        conn.readTimeout = 60_000
        try {
            if (conn.responseCode != 200) error("download failed (HTTP ${conn.responseCode})")
            val total = conn.contentLengthLong
            install(conn.inputStream, total, DICT_VERSION, progress, DICT_SHA256)
        } finally {
            conn.disconnect()
        }
    }

    /** Install from a sudachidict-core package (.whl), a .zip holding a .dic, or a .dic file. */
    fun import(context: Context, uri: Uri, progress: (Long, Long) -> Unit) {
        val size = context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L
        val input = context.contentResolver.openInputStream(uri) ?: error("cannot open file")
        install(input, size, "imported", progress)
    }

    private fun install(raw: InputStream, total: Long, version: String, progress: (Long, Long) -> Unit, sha256: String? = null) {
        dir.mkdirs()
        val tmp = File(dir, "download.tmp")
        val digest = MessageDigest.getInstance("SHA-256")
        val counted = CountingStream(raw) { progress(it, total) }
        BufferedInputStream(counted, 1 shl 16).use { input ->
            input.mark(4)
            val magic = ByteArray(4).also { input.read(it) }
            input.reset()
            if (magic[0] == 'P'.code.toByte() && magic[1] == 'K'.code.toByte()) {
                val zip = ZipInputStream(input)
                var found = false
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (!entry.isDirectory && entry.name.substringAfterLast('/').endsWith(".dic")) {
                        DigestOutputStream(tmp.outputStream(), digest).use { zip.copyTo(it, 1 shl 16) }
                        found = true
                        break
                    }
                }
                if (!found) error("no .dic file in this .zip")
            } else {
                DigestOutputStream(tmp.outputStream(), digest).use { input.copyTo(it, 1 shl 16) }
            }
        }
        if (tmp.length() < 1_000_000) {
            tmp.delete()
            error("this is not a Sudachi dictionary")
        }
        if (sha256 != null && digest.digest().joinToString("") { "%02x".format(it) } != sha256) {
            tmp.delete()
            error("the download was damaged; please try again")
        }
        // Check that it loads before replacing the current one.
        try {
            SudachiEngine(tmp.toPath()).close()
        } catch (e: Throwable) {
            tmp.delete()
            val legacy = e.message?.contains("legacy") == true
            error(if (legacy) "this dictionary is in an old format; use the sudachidict-core package (.whl) from PyPI"
                  else "this is not a Sudachi dictionary (${e.message})")
        }
        file.delete()
        if (!tmp.renameTo(file)) error("cannot save the dictionary")
        File(dir, "VERSION").writeText(version)
    }

    fun delete() {
        file.delete()
        File(dir, "VERSION").delete()
    }

    private class CountingStream(input: InputStream, val report: (Long) -> Unit) : FilterInputStream(input) {
        private var count = 0L
        private var lastReport = 0L

        private fun add(n: Long) {
            if (n <= 0) return
            count += n
            if (count - lastReport >= 256 * 1024) {
                lastReport = count
                report(count)
            }
        }

        override fun read(): Int = super.read().also { if (it >= 0) add(1) }
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { add(it.toLong()) }
        override fun skip(n: Long): Long = super.skip(n).also { add(it) }
        override fun markSupported() = false
    }
}
