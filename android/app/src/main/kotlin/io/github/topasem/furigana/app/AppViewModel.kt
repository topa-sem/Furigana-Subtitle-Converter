package io.github.topasem.furigana.app

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.topasem.furigana.core.Converter
import io.github.topasem.furigana.core.FaceInfo
import io.github.topasem.furigana.core.FontMetrics
import io.github.topasem.furigana.core.Fonts
import io.github.topasem.furigana.core.Furiganizer
import io.github.topasem.furigana.core.Layouter
import io.github.topasem.furigana.core.Pairing
import io.github.topasem.furigana.core.Segment
import io.github.topasem.furigana.core.SudachiEngine
import io.github.topasem.furigana.core.assSafe
import io.github.topasem.furigana.core.decodeSubtitle
import io.github.topasem.furigana.core.parseSrt
import io.github.topasem.furigana.core.parseUserDict
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.min

sealed interface DictState {
    data object Missing : DictState
    data class Working(val label: String, val done: Long, val total: Long) : DictState
    data object Loading : DictState
    data object Ready : DictState
    data class Failed(val message: String) : DictState
}

/** A folder with .srt files in sub-folders too: ask whether to add those. */
class FolderQuestion(val scan: TreeScan, val japanese: Set<String>, val subFolders: Int)

class PreviewResult(
    val bitmap: Bitmap?,
    val message: String?, // shown instead of a picture
    val status: String,
    val pixelScale: Float = 1f, // bitmap pixels per script pixel
    val closeUp: Boolean = true,
)

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val context get() = getApplication<Application>()
    private val resolver get() = context.contentResolver

    val dictionary = DictionaryStore(app)
    val fontCatalog = FontCatalog(app)

    private val _notices = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val notices: SharedFlow<String> = _notices
    private fun notice(text: String) {
        _notices.tryEmit(text)
    }

    // --- settings ------------------------------------------------------------------------

    var settings by mutableStateOf(AppSettings.load(app))
        private set

    fun update(change: (AppSettings) -> AppSettings) {
        val old = settings
        val new = change(old)
        if (new == old) return
        settings = new
        AppSettings.save(context, new)
        if (new.enMode != old.enMode || new.enUri != old.enUri || new.enIsFolder != old.enIsFolder) refreshChosenEnglish()
        else if (new.enOn != old.enOn) schedulePairing()
        if (new.bgImage != old.bgImage) backgroundCache = null
        schedulePreview()
    }

    // --- fonts ---------------------------------------------------------------------------

    /** All font faces, or null while they are being read. */
    var faces by mutableStateOf<List<FaceInfo>?>(null)
        private set
    var japaneseFamilies by mutableStateOf<List<String>>(emptyList())
        private set
    var allFamilies by mutableStateOf<List<String>>(emptyList())
        private set
    var defaultFont by mutableStateOf("")
        private set

    fun loadFonts() {
        viewModelScope.launch(Dispatchers.IO) {
            val found = runCatching { fontCatalog.scan() }.getOrElse { emptyList() }
            withContext(Dispatchers.Main) {
                faces = found
                japaneseFamilies = Fonts.japaneseFamilies(found)
                allFamilies = Fonts.allFamilies(found)
                defaultFont = Fonts.defaultFontName(found)
                val current = settings.font.trim()
                if (current.isNotEmpty() && Fonts.findFace(found, current) == null) {
                    log("Font '$current' is not installed here; using '$defaultFont'.")
                    update { it.copy(font = "") }
                }
                schedulePreview()
            }
        }
    }

    fun importFont(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val families = fontCatalog.import(context, uri)
                withContext(Dispatchers.Main) { notice("Added ${families.joinToString(", ")}") }
                loadFonts()
            } catch (e: Exception) {
                notice("Could not add the font: ${e.message}")
            }
        }
    }

    /** The font name used: the chosen one or the default. */
    val fontName: String get() = settings.font.trim().ifEmpty { defaultFont }

    // --- dictionary and readings -----------------------------------------------------------

    var dictState by mutableStateOf<DictState>(if (dictionary.installed) DictState.Loading else DictState.Missing)
        private set
    @Volatile
    private var engine: SudachiEngine? = null
    private var dictJob: Job? = null
    private val furiganizers = HashMap<Pair<Boolean, String>, Furiganizer>()

    private fun loadEngine() {
        dictState = DictState.Loading
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching { SudachiEngine(dictionary.file.toPath()) }
            withContext(Dispatchers.Main) {
                result.onSuccess {
                    synchronized(furiganizers) { furiganizers.clear() }
                    engine = it
                    dictState = DictState.Ready
                }.onFailure {
                    dictState = DictState.Failed("The dictionary could not be loaded: ${it.message}")
                }
                schedulePreview()
            }
        }
    }

    fun downloadDictionary() = installDictionary("Downloading") { p -> dictionary.download(p) }

    fun importDictionary(uri: Uri) = installDictionary("Importing") { p -> dictionary.import(context, uri, p) }

    private fun installDictionary(label: String, work: ((Long, Long) -> Unit) -> Unit) {
        if (dictJob?.isActive == true || running) return
        dictState = DictState.Working(label, 0, -1)
        dictJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                work { done, total -> viewModelScope.launch(Dispatchers.Main) {
                    if (dictState is DictState.Working) dictState = DictState.Working(label, done, total)
                } }
                withContext(Dispatchers.Main) { loadEngine() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    val message = "$label failed: ${e.message ?: e.javaClass.simpleName}"
                    if (engine != null) {
                        dictState = DictState.Ready // the dictionary already installed still works
                        notice(message)
                    } else {
                        dictState = DictState.Failed(message)
                    }
                }
            }
        }
    }

    fun deleteDictionary() {
        if (running) return
        engine?.close()
        engine = null
        synchronized(furiganizers) { furiganizers.clear() }
        dictionary.delete()
        dictState = DictState.Missing
        schedulePreview()
    }

    private fun furiganizer(s: AppSettings): Furiganizer? {
        val e = engine ?: return null
        val key = s.katakana to s.userDict
        return synchronized(furiganizers) {
            furiganizers.getOrPut(key) {
                if (furiganizers.size > 4) furiganizers.clear()
                Furiganizer(e, parseUserDict(s.userDict), builtinFixes = true, katakana = s.katakana)
            }
        }
    }

    fun loadUserDictionary(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val text = decodeSubtitle(readBytes(resolver, uri, 8L shl 20))
                val n = parseUserDict(text).size
                withContext(Dispatchers.Main) {
                    update { it.copy(userDict = text.trimEnd()) }
                    notice("Loaded $n word(s)")
                }
            } catch (e: Exception) {
                notice("Could not read the file: ${e.message}")
            }
        }
    }

    // --- files ---------------------------------------------------------------------------

    val files = mutableStateListOf<DocFile>()
    /** Non-Japanese subtitles found while adding files: candidates for "find automatically". */
    private val englishNear = ArrayList<DocFile>()
    /** English subtitles from the file or folder chosen on the English tab. */
    private var englishChosen: List<DocFile> = emptyList()
    var pairs by mutableStateOf<Map<String, DocFile?>>(emptyMap())
        private set
    var folderQuestion by mutableStateOf<FolderQuestion?>(null)
        private set
    var busy by mutableStateOf<String?>(null)
        private set

    private fun isJapanese(f: DocFile): Boolean =
        runCatching { Pairing.isJapaneseText(decodeSubtitle(readBytes(resolver, f.uri))) }.getOrDefault(false)

    /** Files picked one by one (or shared with the app). */
    fun addFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) { busy = "Reading files…" }
            val skipped = ArrayList<String>()
            val checked = uris.mapNotNull { uri ->
                val f = pickedFile(resolver, uri)
                val text = runCatching { decodeSubtitle(readBytes(resolver, uri)) }.getOrNull()
                if (text == null || (!isSrt(f.name) && parseSrt(text).isEmpty())) {
                    skipped += f.name
                    null
                } else {
                    f to Pairing.isJapaneseText(text)
                }
            }
            withContext(Dispatchers.Main) {
                busy = null
                if (skipped.isNotEmpty()) notice("Not a subtitle file: ${skipped.joinToString(", ")}")
                val added = addJapanese(checked.filter { it.second }.map { it.first })
                val other = checked.filter { !it.second }.map { it.first }
                addEnglishNear(other)
                if (other.isNotEmpty()) {
                    val names = other.joinToString(", ") { it.name }
                    log("Not Japanese (kept for the English track): $names")
                    notice(if (added == 0) "No Japanese subtitles: $names" else "$names: not Japanese, kept for the English track")
                }
                schedulePairing()
            }
        }
    }

    fun addFolder(tree: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) { busy = "Reading folder…" }
            try {
                val scan = scanTree(resolver, tree)
                val japanese = HashSet<String>()
                for ((i, f) in scan.files.withIndex()) {
                    withContext(Dispatchers.Main) { busy = "Checking subtitles… ${i + 1}/${scan.files.size}" }
                    if (isJapanese(f)) japanese += f.id
                }
                withContext(Dispatchers.Main) {
                    busy = null
                    addEnglishNear(scan.files.filter { it.id !in japanese })
                    val deeper = scan.deeper
                    if (deeper.isNotEmpty()) {
                        folderQuestion = FolderQuestion(scan, japanese, deeper.map { it.relDir }.distinct().size)
                    } else {
                        addFromScan(scan, japanese, includeSubFolders = false)
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    busy = null
                    notice("Could not read the folder: ${e.message}")
                }
            }
        }
    }

    fun answerFolderQuestion(includeSubFolders: Boolean?) {
        val q = folderQuestion ?: return
        folderQuestion = null
        if (includeSubFolders != null) addFromScan(q.scan, q.japanese, includeSubFolders)
    }

    private fun addFromScan(scan: TreeScan, japaneseIds: Set<String>, includeSubFolders: Boolean) {
        val chosen = if (includeSubFolders) scan.files else scan.top
        val japanese = chosen.filter { it.id in japaneseIds }
        val skipped = chosen.size - japanese.size
        if (japanese.isEmpty()) {
            notice("No ${if (chosen.isEmpty()) ".srt files" else "Japanese .srt files"} found in ${scan.rootName}")
            return
        }
        addJapanese(japanese)
        log("Added ${japanese.size} file(s) from ${scan.rootName}" +
            if (skipped > 0) "; skipped $skipped non-Japanese .srt (usable for the English track)" else "")
        schedulePairing()
    }

    private fun addJapanese(list: List<DocFile>): Int {
        val known = files.map { it.id }.toHashSet()
        val new = list.filter { known.add(it.id) }
        files += new
        return new.size
    }

    private fun addEnglishNear(list: List<DocFile>) {
        val known = englishNear.map { it.id }.toHashSet()
        englishNear += list.filter { known.add(it.id) }
    }

    fun remove(file: DocFile) {
        files.remove(file)
        schedulePairing()
    }

    fun clearFiles() {
        files.clear()
        englishNear.clear()
        pairs = emptyMap()
    }

    /** Non-Japanese subtitles next to [ja], or in an en/English/Subs sub-folder of its folder. */
    private fun nearby(ja: DocFile): List<DocFile> = englishNear.filter { c ->
        c.folderKey == ja.folderKey || (ja.tree != null && c.tree == ja.tree && c.relDir.size > ja.relDir.size &&
            c.relDir.subList(0, ja.relDir.size) == ja.relDir && c.relDir[ja.relDir.size].lowercase() in Pairing.SECOND_DIRS)
    }

    private var pairJob: Job? = null

    fun schedulePairing() {
        pairJob?.cancel()
        pairJob = viewModelScope.launch {
            delay(150)
            val s = settings
            val japanese = files.toList()
            val near = japanese.associate { it.id to nearby(it) }
            val chosen = englishChosen
            val result = withContext(Dispatchers.Default) { computePairs(s, japanese, near, chosen) }
            pairs = result
        }
    }

    private fun computePairs(
        s: AppSettings,
        japanese: List<DocFile>,
        near: Map<String, List<DocFile>>,
        englishChosen: List<DocFile>,
    ): Map<String, DocFile?> {
        if (!s.enOn || japanese.isEmpty()) return emptyMap()
        val byId = HashMap<String, DocFile>()
        val subs = japanese.map { it.subFile() }
        val paired = if (s.enMode == "auto") {
            near.values.flatten().forEach { byId[it.id] = it }
            Pairing.pair(subs, emptyList()) { ja -> near.getValue(ja.id).map { it.subFile() } }
        } else {
            englishChosen.forEach { byId[it.id] = it }
            Pairing.pair(subs, englishChosen.map { it.subFile() })
        }
        return paired.entries.associate { (ja, en) -> ja.id to en?.let { byId[it.id] } }
    }

    /** English subtitles chosen on the English tab: one file, or the non-Japanese ones of a folder. */
    fun chooseEnglish(uri: Uri, folder: Boolean) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        viewModelScope.launch(Dispatchers.IO) {
            val name = if (folder) treeName(resolver, uri) else displayName(resolver, uri)
            withContext(Dispatchers.Main) {
                val old = settings.enUri
                update { it.copy(enOn = true, enMode = "chosen", enUri = uri.toString(), enIsFolder = folder, enName = name) }
                if (old.isNotEmpty() && old != uri.toString()) releasePermission(old)
            }
        }
    }

    private fun refreshChosenEnglish() {
        val s = settings
        if (s.enMode == "auto" || s.enUri.isEmpty()) {
            englishChosen = emptyList()
            return
        }
        val uri = Uri.parse(s.enUri)
        viewModelScope.launch(Dispatchers.IO) {
            val list = try {
                if (!s.enIsFolder) {
                    listOf(DocFile(uri, s.enName.ifEmpty { displayName(resolver, uri) }, "english"))
                } else {
                    withContext(Dispatchers.Main) { busy = "Reading the English folder…" }
                    scanTree(resolver, uri).files.filter { !isJapanese(it) }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { notice("Cannot read ${s.enName}: ${e.message}") }
                emptyList()
            }
            withContext(Dispatchers.Main) {
                busy = null
                englishChosen = list
                schedulePairing()
            }
        }
    }

    // --- output --------------------------------------------------------------------------

    fun chooseOutputFolder(tree: Uri) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        viewModelScope.launch(Dispatchers.IO) {
            val name = runCatching { treeName(resolver, tree) }.getOrDefault("folder")
            withContext(Dispatchers.Main) {
                val old = settings.outTree
                update { it.copy(outMode = "folder", outTree = tree.toString(), outName = name) }
                if (old.isNotEmpty() && old != tree.toString()) releasePermission(old)
            }
        }
    }

    fun chooseBackgroundPicture(uri: Uri) {
        runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val old = settings.bgImage
        update { it.copy(previewBg = "picture", bgImage = uri.toString()) }
        if (old.isNotEmpty() && old != uri.toString()) releasePermission(old)
    }

    private fun releasePermission(uri: String) {
        val s = settings
        if (uri == s.enUri || uri == s.outTree || uri == s.bgImage) return
        runCatching {
            context.contentResolver.releasePersistableUriPermission(Uri.parse(uri),
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
    }

    // --- conversion ----------------------------------------------------------------------

    var running by mutableStateOf(false)
        private set
    var progress by mutableStateOf(0f)
        private set
    val log = mutableStateListOf<String>()
    val outputs = mutableStateListOf<Uri>()

    private fun log(line: String) {
        log += line
        if (log.size > 500) log.removeRange(0, log.size - 500)
    }

    /** Where one input's .ass goes. */
    private sealed interface Target {
        val name: String
        data class InTree(val tree: Uri, val parentId: String, val dirs: List<String>, override val name: String) : Target
        data class InDownloads(val dirs: List<String>, override val name: String) : Target
    }

    private fun targets(inputs: List<DocFile>, s: AppSettings): List<Target> {
        val used = HashSet<String>()
        fun unique(key: String, stem: String, make: (String) -> Target): Target {
            var name = "$stem.ass"
            var n = 2
            while (!used.add("$key/$name".lowercase())) name = "$stem (${n++}).ass"
            return make(name)
        }
        if (s.outMode == "folder") {
            val tree = Uri.parse(s.outTree)
            val rootId = android.provider.DocumentsContract.getTreeDocumentId(tree)
            // Keep each file's sub-folder below the folder all inputs share (Season 1/ep01, Season 2/ep01).
            val dirs = inputs.map { it.relDir }
            var common = dirs.firstOrNull() ?: emptyList()
            for (d in dirs) {
                var i = 0
                while (i < common.size && i < d.size && common[i] == d[i]) i++
                common = common.subList(0, i)
            }
            return inputs.map { f ->
                val rel = f.relDir.drop(common.size)
                unique(rel.joinToString("/"), f.stem) { Target.InTree(tree, rootId, rel, it) }
            }
        }
        return inputs.map { f ->
            if (f.tree != null && f.parentDocId != null) {
                unique("${f.tree}|${f.parentDocId}", f.stem) { Target.InTree(f.tree, f.parentDocId, emptyList(), it) }
            } else {
                unique("downloads", f.stem) { Target.InDownloads(emptyList(), it) }
            }
        }
    }

    fun convert() {
        if (running) return
        val s = settings
        val inputs = files.toList()
        when {
            inputs.isEmpty() -> return notice("Add one or more .srt files first.")
            s.resolutionSize() == null -> return notice("Check the resolution (for example 1920x1080).")
            s.outMode == "folder" && s.outTree.isEmpty() -> return notice("Choose an output folder.")
            s.enOn && s.enMode != "auto" && s.enUri.isEmpty() ->
                return notice("Choose the English subtitle file or folder on the English tab, or select “Find automatically”.")
            !dictionary.installed -> return notice("Download the Japanese dictionary first (Readings tab).")
            faces == null -> return notice("Still reading the fonts; try again in a moment.")
            dictState is DictState.Working -> return notice("Wait for the dictionary to finish.")
        }
        val pairsNow = pairs
        running = true
        progress = 0f
        outputs.clear()
        viewModelScope.launch(Dispatchers.Default) {
            val ui: (suspend () -> Unit) -> Unit = { block -> viewModelScope.launch(Dispatchers.Main) { block() } }
            try {
                ui { log("Loading Japanese dictionary…") }
                var e = engine
                if (e == null) {
                    e = SudachiEngine(dictionary.file.toPath())
                    engine = e
                    ui { dictState = DictState.Ready }
                }
                val name = s.font.trim().ifEmpty { defaultFont }
                val opts = s.renderOptions(name)!!
                val allFaces = faces!!
                val metrics = Fonts.metricsFor(allFaces, opts.fontName, opts.bold)
                val warnings = ArrayList<String>()
                if (metrics.approximate) warnings += "Font '${opts.fontName}' is not installed; furigana positions are " +
                    "estimated and may be slightly off. Pick an installed Japanese font."
                var second: FontMetrics = metrics
                val enName = opts.secondFont.trim()
                if (enName.isNotEmpty() && !enName.equals(opts.fontName, ignoreCase = true)) {
                    second = Fonts.metricsFor(allFaces, enName, opts.bold)
                    if (second.approximate) warnings += "English font '$enName' is not installed; the player will substitute another."
                }
                val converter = Converter(opts, furiganizer(s)!!, metrics, second)
                ui {
                    log("Readings: ${converter.furiganizer.engineName}; font: ${opts.fontName}")
                    warnings.forEach { log("Warning: $it") }
                    if (s.enOn) log("English subtitles found for ${inputs.count { pairsNow[it.id] != null }} of ${inputs.size} file(s)")
                }
                val writers = HashMap<Uri, TreeWriter>()
                var failed = 0
                for ((n, pair) in inputs.zip(targets(inputs, s)).withIndex()) {
                    val (f, target) = pair
                    val label = "[${n + 1}/${inputs.size}] ${f.name}"
                    try {
                        val text = decodeSubtitle(readBytes(resolver, f.uri))
                        val en = if (s.enOn) pairsNow[f.id] else null
                        val enText = en?.let { decodeSubtitle(readBytes(resolver, it.uri)) }
                        val res = converter.convertText(text, f.stem, enText)
                        val bytes = Converter.encodeAss(res.ass)
                        val (uri, where) = when (target) {
                            is Target.InTree -> {
                                val w = writers.getOrPut(target.tree) { TreeWriter(resolver, target.tree) }
                                val place = if (s.outMode == "folder") listOf(s.outName) + target.dirs else f.relDir
                                w.write(target.parentId, target.dirs, target.name, bytes) to (place + target.name).joinToString("/")
                            }
                            is Target.InDownloads -> writeToDownloads(context, target.dirs, target.name, bytes) to
                                "Download/$DOWNLOAD_FOLDER/${target.name}"
                        }
                        var note = if (res.cues == 0) "  ⚠ no subtitles found in this file" else ""
                        if (en != null) note += "  + EN: ${en.name}" else if (s.enOn) note += "  (no English found)"
                        ui {
                            outputs += uri
                            log("✔ $label → $where  (${res.cues} subtitles, ${res.furigana} furigana)$note")
                        }
                    } catch (ex: Exception) {
                        failed++
                        ui { log("✘ $label: ${ex.message ?: ex.javaClass.simpleName}") }
                    }
                    ui { progress = (n + 1f) / inputs.size }
                }
                ui {
                    log("Converted ${inputs.size - failed} of ${inputs.size} file(s)" +
                        if (failed > 0) "; $failed failed (see ✘ above)." else ".")
                }
            } catch (ex: Throwable) {
                ui { log("Error: ${ex.message ?: ex.javaClass.simpleName}") }
            } finally {
                ui {
                    running = false
                    log("Done.")
                }
            }
        }
    }

    // --- preview -------------------------------------------------------------------------

    var preview by mutableStateOf<PreviewResult?>(null)
        private set
    private var previewJob: Job? = null
    @Volatile
    private var backgroundCache: Pair<String, Bitmap>? = null

    fun schedulePreview() {
        previewJob?.cancel()
        previewJob = viewModelScope.launch {
            delay(120)
            val input = PreviewInput(settings, faces, defaultFont, dictState)
            val result = withContext(Dispatchers.Default) {
                runCatching { buildPreview(input) }.getOrElse {
                    if (it is CancellationException) throw it
                    PreviewResult(null, "Preview failed: ${it.message}", "")
                }
            }
            preview = result
        }
    }

    private class PreviewInput(val s: AppSettings, val faces: List<FaceInfo>?, val defaultFont: String, val dict: DictState)

    private fun background(w: Int, h: Int, s: AppSettings): Bitmap {
        val mode = if (s.previewBg == "picture" && s.bgImage.isNotEmpty()) "picture" else if (s.previewBg == "light") "light" else "dark"
        val key = "$mode|${if (mode == "picture") s.bgImage else ""}|$w|$h"
        backgroundCache?.let { if (it.first == key) return it.second }
        val picture = if (mode == "picture") runCatching { decodePicture(Uri.parse(s.bgImage), w, h) }.getOrNull() else null
        val bg = makeBackground(w, h, if (picture != null) "picture" else if (mode == "picture") "dark" else mode, picture)
        backgroundCache = key to bg
        return bg
    }

    private fun decodePicture(uri: Uri, w: Int, h: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= w && bounds.outHeight / (sample * 2) >= h) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
    }

    private fun buildPreview(input: PreviewInput): PreviewResult {
        val s = input.s
        val faces = input.faces ?: return PreviewResult(null, "Loading fonts…", "")
        val fontName = s.font.trim().ifEmpty { input.defaultFont }
        val opts = s.renderOptions(fontName)
            ?: return PreviewResult(null, "Check the resolution (for example 1920x1080).", "")
        val face = Fonts.findFace(faces, fontName, bold = opts.bold)
            ?: return PreviewResult(null, "Font “$fontName” is not installed.\nChoose one from the Font list.", "")
        val metrics = Fonts.loadMetrics(face.path, face.index)
        val mainFont = drawFont(metrics, face.weight, opts.bold)
            ?: return PreviewResult(null, "Font “$fontName” could not be loaded.", "")

        val lines = s.sample.split("\n").map { assSafe(it.trim()) }.filter { it.isNotEmpty() }
            .ifEmpty { listOf("今日は一人で東京へ行った。") }
        val fz = furiganizer(s)
        var note = ""
        val segs = if (fz != null) {
            lines.map { fz.annotate(it) }
        } else {
            note = when (val d = input.dict) {
                DictState.Missing -> "No furigana yet: download the dictionary on the Readings tab."
                is DictState.Failed -> d.message
                else -> "Loading dictionary…"
            }
            lines.map { listOf(Segment(it)) }
        }
        var secondFont = mainFont
        val enName = opts.secondFont.trim()
        if (enName.isNotEmpty() && !enName.equals(fontName, ignoreCase = true)) {
            val enFace = Fonts.findFace(faces, enName, bold = opts.bold)
            val f = enFace?.let { drawFont(Fonts.loadMetrics(it.path, it.index), it.weight, opts.bold) }
            if (f != null) secondFont = f else if (note.isEmpty()) note = "English font “$enName” is not installed; showing the Japanese font."
        }
        val layouter = Layouter(opts, metrics, metrics, secondFont.metrics)
        val groups = mutableListOf(layouter.layoutCue(segs, 2).placements.toList())
        val enText = assSafe(s.enSample.trim())
        if (s.enOn && enText.isNotEmpty()) groups.add(0, layouter.layoutSecond(listOf(enText)).placements.toList())
        val bg = background(opts.playResX, opts.playResY, s)
        val weight = if (opts.bold) " Bold" else ""
        val status = note.ifEmpty { "$fontName$weight · ${opts.playResX}×${opts.playResY}" }
        return if (s.previewView == "screen") {
            val scale = min(1f, 1920f / opts.playResX)
            PreviewResult(renderFrame(opts, mainFont, secondFont, groups.flatten(), bg, scale), null, status, scale, closeUp = false)
        } else {
            PreviewResult(renderCloseUps(opts, mainFont, secondFont, groups, bg), null, status)
        }
    }

    init {
        loadFonts()
        if (dictionary.installed) loadEngine()
        refreshChosenEnglish()
    }

    override fun onCleared() {
        engine?.close()
    }
}
