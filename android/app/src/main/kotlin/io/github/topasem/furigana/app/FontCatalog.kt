package io.github.topasem.furigana.app

import android.content.Context
import android.net.Uri
import io.github.topasem.furigana.core.FaceInfo
import io.github.topasem.furigana.core.Fonts
import java.io.File

/**
 * The fonts the converter can measure: the phone's own (/system/fonts) plus fonts the user
 * imported into the app (for example the font of the PC or TV that will play the video).
 */
class FontCatalog(context: Context) {
    val userDir = File(context.filesDir, "fonts")

    private val systemDirs = listOf(File("/system/fonts"), File("/product/fonts"), File("/system/product/fonts"))

    fun scan(): List<FaceInfo> {
        val dirs = systemDirs.filter { it.isDirectory }.distinctBy { it.canonicalPath } + userDir
        return Fonts.scan(dirs)
    }

    /** Copy a font file into the app; returns the family names it adds. */
    fun import(context: Context, uri: Uri): List<String> {
        val name = displayName(context.contentResolver, uri).replace('/', '_')
        if (!Fonts.isFontFile(name)) error("$name is not a .ttf, .otf, .ttc or .otc font")
        userDir.mkdirs()
        val target = File(userDir, name)
        val tmp = File(userDir, "$name.tmp")
        (context.contentResolver.openInputStream(uri) ?: error("cannot open $name")).use { input ->
            tmp.outputStream().use { input.copyTo(it) }
        }
        val faces = Fonts.readFaces(tmp.path)
        if (faces.isEmpty()) {
            tmp.delete()
            error("$name could not be read as a font")
        }
        target.delete()
        tmp.renameTo(target)
        return faces.map { it.family }.filter { it.isNotEmpty() }.distinct()
    }

    /** Fonts the user imported (file names). */
    fun imported(): List<File> = userDir.listFiles()?.filter { Fonts.isFontFile(it.name) }?.sortedBy { it.name } ?: emptyList()
}
