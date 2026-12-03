package io.github.topasem.furigana.app

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import android.provider.OpenableColumns
import io.github.topasem.furigana.core.SubFile
import io.github.topasem.furigana.core.naturalOrder

// Files on Android are content URIs handed out by the system file picker (the Storage Access
// Framework), not paths. A folder the user picks is a "document tree" the app may list and write
// into; a file picked on its own can only be read.

private const val EXTERNAL_STORAGE = "com.android.externalstorage.documents"
const val DOWNLOAD_FOLDER = "Furigana Subtitles"
private const val MAX_SUBTITLE_BYTES = 32L shl 20

/** A subtitle file the user added, or one found next to it. */
data class DocFile(
    val uri: Uri,
    val name: String,
    /** Identifies the file's folder: the same for files in the same folder. */
    val folderKey: String,
    /** The picked folder it was found in (so output can go next to it); null if picked on its own. */
    val tree: Uri? = null,
    val parentDocId: String? = null,
    /** Folder names from the picked folder (first) down to the file's folder. */
    val relDir: List<String> = emptyList(),
) {
    val id: String get() = uri.toString()
    val stem: String get() = name.substringBeforeLast('.').ifEmpty { name }
    fun subFile() = SubFile(id, name, folderKey)
}

fun isSrt(name: String) = name.lowercase().endsWith(".srt")

/** Display name of a document (or the last part of the URI if the provider doesn't say). */
fun displayName(resolver: ContentResolver, uri: Uri): String {
    runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) return c.getString(0)
        }
    }
    return uri.lastPathSegment?.substringAfterLast('/') ?: uri.toString()
}

fun readBytes(resolver: ContentResolver, uri: Uri, limit: Long = MAX_SUBTITLE_BYTES): ByteArray {
    val stream = resolver.openInputStream(uri) ?: error("cannot open file")
    return stream.use { input ->
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > limit) error("file is too large")
            out.write(buf, 0, n)
        }
        out.toByteArray()
    }
}

/** A file picked on its own: its folder is known only from the primary storage's document ids. */
fun pickedFile(resolver: ContentResolver, uri: Uri): DocFile {
    val name = displayName(resolver, uri)
    var folder = "picked"
    if (uri.authority == EXTERNAL_STORAGE) {
        runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()?.let { id ->
            if (':' in id) folder = "ext:" + id.substringBeforeLast('/', id.substringBefore(':'))
        }
    }
    return DocFile(uri, name, folder)
}

/** Every .srt file under a picked folder. */
class TreeScan(val tree: Uri, val rootName: String, val files: List<DocFile>) {
    /** Files directly in the picked folder. */
    val top: List<DocFile> get() = files.filter { it.relDir.size == 1 }
    val deeper: List<DocFile> get() = files.filter { it.relDir.size > 1 }
}

private data class Child(val id: String, val name: String, val mime: String)

private fun children(resolver: ContentResolver, tree: Uri, parentId: String): List<Child> {
    val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
    val out = ArrayList<Child>()
    resolver.query(uri, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE),
        null, null, null)?.use { c ->
        while (c.moveToNext()) out += Child(c.getString(0), c.getString(1) ?: "", c.getString(2) ?: "")
    }
    return out
}

fun treeName(resolver: ContentResolver, tree: Uri): String {
    val rootId = DocumentsContract.getTreeDocumentId(tree)
    val doc = DocumentsContract.buildDocumentUriUsingTree(tree, rootId)
    return runCatching {
        resolver.query(doc, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: rootId.substringAfterLast('/').substringAfterLast(':').ifEmpty { "folder" }
}

/** List the .srt files of a picked folder and its sub-folders (hidden folders skipped). */
fun scanTree(resolver: ContentResolver, tree: Uri, maxFiles: Int = 5000): TreeScan {
    val rootId = DocumentsContract.getTreeDocumentId(tree)
    val rootName = treeName(resolver, tree)
    val found = ArrayList<DocFile>()
    val queue = ArrayDeque(listOf(rootId to listOf(rootName)))
    var visited = 0
    while (queue.isNotEmpty() && found.size < maxFiles && visited < 2000) {
        val (dirId, rel) = queue.removeFirst()
        visited++
        for (c in children(resolver, tree, dirId)) {
            if (c.mime == Document.MIME_TYPE_DIR) {
                if (!c.name.startsWith(".") && rel.size < 12) queue.addLast(c.id to rel + c.name)
            } else if (isSrt(c.name)) {
                found += DocFile(DocumentsContract.buildDocumentUriUsingTree(tree, c.id), c.name,
                    "$tree|$dirId", tree, dirId, rel)
            }
        }
    }
    val sorted = found.sortedWith { a, b ->
        naturalOrder.compare((a.relDir + a.name).joinToString("/"), (b.relDir + b.name).joinToString("/"))
    }
    return TreeScan(tree, rootName, sorted)
}

/** Writes files into a picked folder, creating sub-folders and replacing files of the same name. */
class TreeWriter(private val resolver: ContentResolver, private val tree: Uri) {
    private val listings = HashMap<String, MutableMap<String, Child>>()

    val rootId: String = DocumentsContract.getTreeDocumentId(tree)

    private fun listing(dirId: String) =
        listings.getOrPut(dirId) { children(resolver, tree, dirId).associateBy { it.name }.toMutableMap() }

    private fun dir(parentId: String, name: String): String {
        val existing = listing(parentId)[name]
        if (existing != null && existing.mime == Document.MIME_TYPE_DIR) return existing.id
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, parentId)
        val made = DocumentsContract.createDocument(resolver, parent, Document.MIME_TYPE_DIR, name)
            ?: error("cannot create folder $name")
        val id = DocumentsContract.getDocumentId(made)
        listing(parentId)[name] = Child(id, name, Document.MIME_TYPE_DIR)
        return id
    }

    /** Write [bytes] as [name] in [dirs] below the folder [parentId]; returns the file's URI. */
    fun write(parentId: String, dirs: List<String>, name: String, bytes: ByteArray): Uri {
        var dirId = parentId
        for (d in dirs) dirId = dir(dirId, d)
        val existing = listing(dirId)[name]?.takeIf { it.mime != Document.MIME_TYPE_DIR }
        val uri = if (existing != null) {
            DocumentsContract.buildDocumentUriUsingTree(tree, existing.id)
        } else {
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, dirId)
            val made = DocumentsContract.createDocument(resolver, parent, "application/octet-stream", name)
                ?: error("cannot create $name")
            val made2 = DocumentsContract.getDocumentId(made)
            listing(dirId)[name] = Child(made2, name, "application/octet-stream")
            made
        }
        (resolver.openOutputStream(uri, "wt") ?: error("cannot write $name")).use { it.write(bytes) }
        return uri
    }
}

/** Download/Furigana Subtitles/[dirs]/[name], for files that were picked on their own. */
fun writeToDownloads(context: Context, dirs: List<String>, name: String, bytes: ByteArray): Uri {
    check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) { "choose an output folder (Files tab)" }
    val resolver = context.contentResolver
    val relPath = (listOf(Environment.DIRECTORY_DOWNLOADS, DOWNLOAD_FOLDER) + dirs).joinToString("/") + "/"
    val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
    val existing = resolver.query(collection, arrayOf(MediaStore.MediaColumns._ID),
        "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME}=?",
        arrayOf(relPath, name), null)?.use { c -> if (c.moveToFirst()) c.getLong(0) else null }
    if (existing != null) {
        val uri = android.content.ContentUris.withAppendedId(collection, existing)
        val ok = runCatching { resolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } }.getOrNull()
        if (ok != null) return uri
    }
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
        put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val uri = resolver.insert(collection, values) ?: error("cannot create $name in Download")
    try {
        (resolver.openOutputStream(uri, "wt") ?: error("cannot write $name")).use { it.write(bytes) }
    } catch (e: Exception) {
        resolver.delete(uri, null, null)
        throw e
    }
    values.clear()
    values.put(MediaStore.MediaColumns.IS_PENDING, 0)
    resolver.update(uri, values, null, null)
    return uri
}
