@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package io.github.topasem.furigana.app

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

private val TABS = listOf("Files", "Style", "English", "Readings")
private const val SAME_FONT = "(same as Japanese)"

@Composable
fun MainScreen(vm: AppViewModel) {
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { vm.notices.collect { snackbar.showSnackbar(it) } }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Scaffold(
        topBar = { TopAppBar(title = { Text("Furigana Subtitles") }) },
        bottomBar = { ConvertBar(vm) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            PrimaryTabRow(selectedTabIndex = tab) {
                TABS.forEachIndexed { i, title ->
                    Tab(selected = tab == i, onClick = { tab = i }, text = { Text(title) })
                }
            }
            if (tab != 0) PreviewPane(vm)
            Box(Modifier.weight(1f).imePadding()) {
                when (tab) {
                    0 -> FilesTab(vm)
                    1 -> StyleTab(vm)
                    2 -> EnglishTab(vm)
                    else -> ReadingsTab(vm)
                }
            }
        }
    }
    vm.folderQuestion?.let { q ->
        AlertDialog(
            onDismissRequest = { vm.answerFolderQuestion(null) },
            title = { Text("Include sub-folders?") },
            text = {
                Text("${q.scan.rootName} has ${q.scan.top.size} .srt file(s), and its sub-folders (${q.subFolders}) " +
                    "have ${q.scan.deeper.size} more.\n\nAdd the ones in sub-folders too?")
            },
            confirmButton = { TextButton(onClick = { vm.answerFolderQuestion(true) }) { Text("Yes") } },
            dismissButton = { TextButton(onClick = { vm.answerFolderQuestion(false) }) { Text("No") } },
        )
    }
}

// --- bottom bar ----------------------------------------------------------------------------

@Composable
private fun ConvertBar(vm: AppViewModel) {
    val context = LocalContext.current
    Surface(tonalElevation = 3.dp, shadowElevation = 3.dp) {
        Column(Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp)) {
            if (vm.running || vm.progress > 0f) {
                LinearProgressIndicator(progress = { vm.progress }, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                val n = vm.files.size
                Text(
                    when {
                        vm.running -> "Converting…"
                        n == 0 -> "No files added"
                        else -> "$n file${if (n == 1) "" else "s"}"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (vm.outputs.isNotEmpty() && !vm.running) {
                    OutlinedButton(onClick = { share(context, vm.outputs.toList()) }) { Text("Share") }
                    Spacer(Modifier.width(8.dp))
                }
                Button(onClick = { vm.convert() }, enabled = !vm.running && n > 0) { Text("Convert") }
            }
        }
    }
}

private fun share(context: android.content.Context, uris: List<Uri>) {
    val intent = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
    }
    intent.type = "application/octet-stream"
    intent.clipData = ClipData.newRawUri("subtitles", uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(intent, "Share subtitles"))
}

// --- preview -------------------------------------------------------------------------------

@Composable
private fun PreviewPane(vm: AppViewModel) {
    val p = vm.preview
    val bmp = p?.bitmap
    BoxWithConstraints(Modifier.fillMaxWidth().background(Color(0xFF1E1E1E))) {
        val pad = 6.dp
        val boxHeight = 180.dp
        // How large the picture is shown, relative to the video frame.
        val density = LocalDensity.current
        val zoom = if (p != null && bmp != null) {
            val w = with(density) { (maxWidth - pad * 2).toPx() } / bmp.width
            val h = with(density) { (boxHeight - pad * 2).toPx() } / bmp.height
            (if (p.closeUp) min(min(w, h), 1f) else min(w, h)) * p.pixelScale
        } else null
        Column {
            Box(Modifier.fillMaxWidth().height(boxHeight).padding(pad), contentAlignment = Alignment.Center) {
                when {
                    p == null -> CircularProgressIndicator(Modifier.size(32.dp))
                    bmp != null -> {
                        val image = remember(bmp) { bmp.asImageBitmap() }
                        Image(
                            image, contentDescription = "Preview of the subtitles",
                            contentScale = if (p.closeUp) ContentScale.Inside else ContentScale.Fit,
                            filterQuality = FilterQuality.High,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    else -> Text(p.message ?: "", color = Color(0xFFBBBBBB), textAlign = TextAlign.Center)
                }
            }
            val status = p?.status.orEmpty()
            Text(
                if (zoom != null && " · " in status) "$status · shown at ${(zoom * 100).roundToInt()}%" else status,
                color = Color(0xFFAAAAAA), style = MaterialTheme.typography.bodySmall, maxLines = 2,
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 6.dp),
            )
        }
    }
}

// --- Files tab -----------------------------------------------------------------------------

@Composable
private fun FilesTab(vm: AppViewModel) {
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { vm.addFiles(it) }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { it?.let(vm::addFolder) }
    val pickOutput = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { it?.let(vm::chooseOutputFolder) }
    val s = vm.settings
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (vm.dictState !is DictState.Ready && vm.dictState !is DictState.Loading) {
            item { DictionaryCard(vm, compact = true) }
        }
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = { pickFiles.launch(arrayOf("*/*")) }) { Text("Add files") }
                FilledTonalButton(onClick = { pickFolder.launch(null) }) { Text("Add folder") }
                if (vm.files.isNotEmpty()) TextButton(onClick = { vm.clearFiles() }) { Text("Clear") }
            }
        }
        vm.busy?.let { b ->
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(b, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        if (vm.files.isEmpty()) {
            item {
                Hint("Add Japanese .srt subtitles: pick files, or a folder (for a whole season). You can also " +
                    "share .srt files to this app from a file manager.")
            }
        }
        items(vm.files, key = { it.id }) { f -> FileRow(f, if (s.enOn) vm.pairs else null, s.enOn) { vm.remove(f) } }
        item {
            Section("Save the .ass files")
            RadioRow("Next to each .srt file", s.outMode == "same") { vm.update { it.copy(outMode = "same") } }
            Hint("Files added one by one (not from a folder) go to Download/$DOWNLOAD_FOLDER.", Modifier.padding(start = 48.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    RadioRow(if (s.outTree.isEmpty()) "In a folder…" else "In: ${s.outName}", s.outMode == "folder") {
                        if (s.outTree.isEmpty()) pickOutput.launch(null) else vm.update { it.copy(outMode = "folder") }
                    }
                }
                TextButton(onClick = { pickOutput.launch(null) }) { Text("Choose…") }
            }
        }
        if (vm.log.isNotEmpty()) {
            item { Section("Log") }
            items(vm.log.takeLast(200)) { line ->
                Text(line, fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 16.sp,
                    color = when {
                        line.startsWith("✘") || line.startsWith("Error") -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    })
            }
        }
    }
}

@Composable
private fun FileRow(f: DocFile, pairs: Map<String, DocFile?>?, enOn: Boolean, onRemove: () -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 12.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(f.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                val where = if (f.relDir.isNotEmpty()) f.relDir.joinToString(" / ") else "added on its own"
                Text(where, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (enOn && pairs != null) {
                    val en = pairs[f.id]
                    Text(if (en != null) "＋ EN: ${en.name}" else "＋ EN: (none found)",
                        style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (en != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                }
            }
            TextButton(onClick = onRemove) { Text("✕", fontSize = 18.sp) }
        }
    }
}

// --- Style tab -----------------------------------------------------------------------------

@Composable
private fun StyleTab(vm: AppViewModel) {
    val s = vm.settings
    val importFont = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::importFont) }
    val pickPicture = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::chooseBackgroundPicture) }
    var choosingFont by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PickerField("Font", if (vm.faces == null) "Loading…" else vm.fontName, Modifier.weight(1f)) { choosingFont = true }
            Spacer(Modifier.width(12.dp))
            Text("Bold")
            Spacer(Modifier.width(6.dp))
            Switch(checked = s.bold, onCheckedChange = { b -> vm.update { it.copy(bold = b) } })
        }
        TextButton(onClick = { importFont.launch(arrayOf("*/*")) }) { Text("Add a font file…") }
        Hint("Pick the font the video will be played with: the player needs it to place the furigana correctly. " +
            "To use a font from your PC or TV (for example Yu Gothic), add its .ttf/.otf/.ttc file here.")
        SliderRow("Text size", s.size, 16.0..240.0, 2.0, { "${it.roundToInt()}" }) { v -> vm.update { it.copy(size = v) } }
        SliderRow("Furigana", s.rubyPercent.toDouble(), 25.0..90.0, 5.0, { "${it.roundToInt()}%" }) { v ->
            vm.update { it.copy(rubyPercent = v.roundToInt()) }
        }
        SliderRow("Outline", s.outline, 0.0..12.0, 0.5, ::decimal) { v -> vm.update { it.copy(outline = v) } }
        SliderRow("Shadow", s.shadow, 0.0..12.0, 0.5, ::decimal) { v -> vm.update { it.copy(shadow = v) } }
        ResolutionField(s.resolution) { v -> vm.update { it.copy(resolution = v) } }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            ColorButton("Text", s.color) { c -> vm.update { it.copy(color = c) } }
            ColorButton("Furigana", s.rubyColor) { c -> vm.update { it.copy(rubyColor = c) } }
            ColorButton("Outline", s.outlineColor) { c -> vm.update { it.copy(outlineColor = c) } }
        }
        Hint("Sizes are pixels at 1080p and scale with the resolution, which only needs to match the video's aspect ratio.")
        HorizontalDivider(Modifier.padding(vertical = 6.dp))
        PreviewOptions(vm) { pickPicture.launch(arrayOf("image/*")) }
    }
    if (choosingFont) {
        ChoiceDialog("Font", vm.japaneseFamilies, vm.fontName, onDismiss = { choosingFont = false }) { name ->
            choosingFont = false
            vm.update { it.copy(font = name) }
        }
    }
}

@Composable
private fun PreviewOptions(vm: AppViewModel, pickPicture: () -> Unit) {
    val s = vm.settings
    Section("Preview")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(s.previewView == "closeup", { vm.update { it.copy(previewView = "closeup") } }, { Text("Close-up") })
        FilterChip(s.previewView == "screen", { vm.update { it.copy(previewView = "screen") } }, { Text("Whole screen") })
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(s.previewBg == "dark", { vm.update { it.copy(previewBg = "dark") } }, { Text("Dark") })
        FilterChip(s.previewBg == "light", { vm.update { it.copy(previewBg = "light") } }, { Text("Light") })
        FilterChip(s.previewBg == "picture", {
            if (s.bgImage.isEmpty() || s.previewBg == "picture") pickPicture() else vm.update { it.copy(previewBg = "picture") }
        }, { Text("Picture…") })
    }
    OutlinedTextField(
        value = s.sample, onValueChange = { t -> vm.update { it.copy(sample = t) } },
        label = { Text("Sample text") }, minLines = 2, modifier = Modifier.fillMaxWidth(),
    )
}

// --- English tab ---------------------------------------------------------------------------

@Composable
private fun EnglishTab(vm: AppViewModel) {
    val s = vm.settings
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let { u -> vm.chooseEnglish(u, folder = false) } }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { it?.let { u -> vm.chooseEnglish(u, folder = true) } }
    var choosingFont by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Add English subtitles at the top of the screen", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Switch(checked = s.enOn, onCheckedChange = { on -> vm.update { it.copy(enOn = on) } })
        }
        RadioRow("Find automatically next to each Japanese file", s.enMode == "auto") { vm.update { it.copy(enMode = "auto") } }
        RadioRow(if (s.enUri.isEmpty()) "From a file or folder you choose" else "From: ${s.enName}" + if (s.enIsFolder) " (folder)" else "",
            s.enMode == "chosen") {
            if (s.enUri.isEmpty()) pickFile.launch(arrayOf("*/*")) else vm.update { it.copy(enMode = "chosen") }
        }
        Row(Modifier.padding(start = 40.dp)) {
            TextButton(onClick = { pickFile.launch(arrayOf("*/*")) }) { Text("File…") }
            TextButton(onClick = { pickFolder.launch(null) }) { Text("Folder…") }
        }
        Hint("Files are matched by name (ep01.ja.srt ↔ ep01.en.srt) or episode number; the Files tab shows each match. " +
            "Any language works. Subtitles in an en, English or Subs sub-folder are found too.")
        HorizontalDivider(Modifier.padding(vertical = 6.dp))
        PickerField("Font", s.enFont.ifEmpty { SAME_FONT }, Modifier.fillMaxWidth()) { choosingFont = true }
        SliderRow("Size", s.enSize, 16.0..200.0, 2.0, { "${it.roundToInt()}" }) { v -> vm.update { it.copy(enSize = v) } }
        ColorButton("Colour", s.enColor) { c -> vm.update { it.copy(enColor = c) } }
        OutlinedTextField(
            value = s.enSample, onValueChange = { t -> vm.update { it.copy(enSample = t) } },
            label = { Text("English sample") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
    }
    if (choosingFont) {
        ChoiceDialog("English font", listOf(SAME_FONT) + vm.allFamilies, s.enFont.ifEmpty { SAME_FONT },
            onDismiss = { choosingFont = false }) { name ->
            choosingFont = false
            vm.update { it.copy(enFont = if (name == SAME_FONT) "" else name) }
        }
    }
}

// --- Readings tab --------------------------------------------------------------------------

@Composable
private fun ReadingsTab(vm: AppViewModel) {
    val s = vm.settings
    val loadDict = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::loadUserDictionary) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        DictionaryCard(vm, compact = false)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Katakana furigana", style = MaterialTheme.typography.bodyLarge)
                Hint("Write the readings in katakana instead of hiragana.")
            }
            Switch(checked = s.katakana, onCheckedChange = { k -> vm.update { it.copy(katakana = k) } })
        }
        Section("Your readings")
        Hint("One word per line: the word, then a tab, comma or space, then its reading, e.g. 炭治郎 たんじろう. " +
            "These readings are always used — handy for names.")
        OutlinedTextField(
            value = s.userDict, onValueChange = { t -> vm.update { it.copy(userDict = t) } },
            placeholder = { Text("炭治郎\tたんじろう") }, minLines = 4,
            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
            modifier = Modifier.fillMaxWidth(),
        )
        TextButton(onClick = { loadDict.launch(arrayOf("text/*", "application/octet-stream")) }) { Text("Load from a file…") }
    }
}

@Composable
private fun DictionaryCard(vm: AppViewModel, compact: Boolean) {
    val importDict = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::importDictionary) }
    var confirmDelete by remember { mutableStateOf(false) }
    val state = vm.dictState
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Japanese dictionary", style = MaterialTheme.typography.titleSmall)
            when (state) {
                DictState.Ready -> {
                    val v = vm.dictionary.version
                    Text("Installed" + if (v != null && v != "imported") " (SudachiDict $v)" else "",
                        style = MaterialTheme.typography.bodyMedium)
                    if (!compact) TextButton(onClick = { confirmDelete = true }) { Text("Delete") }
                }
                DictState.Loading -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("Loading…")
                }
                is DictState.Working -> {
                    val mb = { b: Long -> "${(b / 1_000_000.0).roundToInt()} MB" }
                    Text("${state.label}… ${mb(state.done)}" + if (state.total > 0) " of ${mb(state.total)}" else "")
                    if (state.total > 0) {
                        LinearProgressIndicator(progress = { state.done.toFloat() / state.total }, modifier = Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
                DictState.Missing, is DictState.Failed -> {
                    if (state is DictState.Failed) Text(state.message, color = MaterialTheme.colorScheme.error)
                    Text("Furigana come from Sudachi's Japanese dictionary, the same one the desktop version uses. " +
                        "Download it once: $DICT_DOWNLOAD_MB MB ($DICT_INSTALLED_MB MB on the phone).",
                        style = MaterialTheme.typography.bodyMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { vm.downloadDictionary() }) { Text("Download") }
                        TextButton(onClick = { importDict.launch(arrayOf("*/*")) }) { Text("Import a file…") }
                    }
                }
            }
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete the dictionary?") },
            text = { Text("This frees $DICT_INSTALLED_MB MB. You will need to download it again to convert subtitles.") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; vm.deleteDictionary() }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

// --- widgets -------------------------------------------------------------------------------

private fun decimal(v: Double) = String.format(Locale.ROOT, "%.1f", v)

@Composable
private fun Section(title: String) {
    Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
}

@Composable
private fun Hint(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)
}

@Composable
private fun RadioRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected, onClick = onClick, role = Role.RadioButton).padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, modifier = Modifier.padding(horizontal = 12.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun PickerField(label: String, value: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    OutlinedCard(onClick = onClick, modifier = modifier) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(value, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text("▾", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SliderRow(
    label: String,
    value: Double,
    range: ClosedFloatingPointRange<Double>,
    step: Double,
    format: (Double) -> String,
    onChange: (Double) -> Unit,
) {
    // Continuous, snapped to [step] here: a tick mark per step would crowd the track.
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(86.dp), style = MaterialTheme.typography.bodyMedium)
        Slider(
            value = value.toFloat().coerceIn(range.start.toFloat(), range.endInclusive.toFloat()),
            onValueChange = { v -> onChange(range.start + ((v - range.start) / step).roundToInt() * step) },
            valueRange = range.start.toFloat()..range.endInclusive.toFloat(),
            modifier = Modifier.weight(1f),
        )
        Text(format(value), Modifier.width(48.dp), textAlign = TextAlign.End, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun ResolutionField(value: String, onChange: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedTextField(
            value = value, onValueChange = onChange, label = { Text("Resolution") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
            trailingIcon = { TextButton(onClick = { open = true }) { Text("▾") } },
            modifier = Modifier.fillMaxWidth(),
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            RESOLUTIONS.forEach { r ->
                DropdownMenuItem(text = { Text(r.replace("x", " × ")) }, onClick = { open = false; onChange(r) })
            }
        }
    }
}

@Composable
private fun ChoiceDialog(title: String, options: List<String>, selected: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            if (options.isEmpty()) {
                Text("No fonts found.")
            } else {
                LazyColumn(Modifier.heightIn(max = 440.dp)) {
                    items(options) { o ->
                        Row(
                            Modifier.fillMaxWidth().selectable(o == selected, onClick = { onPick(o) }, role = Role.RadioButton)
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = o == selected, onClick = null)
                            Spacer(Modifier.width(12.dp))
                            Text(o)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

private val SWATCHES = listOf(
    "#FFFFFF", "#000000", "#FFFF00", "#FCD34A", "#FFA500", "#FF6B6B", "#FF0000", "#FF69B4",
    "#C084FC", "#7DD3FC", "#00FFFF", "#00FF7F", "#90EE90", "#C0C0C0", "#808080", "#2B3A4A",
)

@Composable
private fun ColorButton(label: String, color: String, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }) {
        Box(Modifier.size(18.dp).background(Color(parseColor(color)), CircleShape)
            .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape))
        Spacer(Modifier.width(8.dp))
        Text(label)
    }
    if (open) ColorDialog(label, color, onDismiss = { open = false }) { c -> open = false; onPick(c) }
}

@Composable
private fun ColorDialog(title: String, initial: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    var hex by remember { mutableStateOf(initial.uppercase(Locale.ROOT)) }
    val valid = Regex("#?[0-9A-Fa-f]{6}").matches(hex.trim())
    fun normal(h: String) = "#" + h.trim().removePrefix("#").uppercase(Locale.ROOT)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("$title colour") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SWATCHES.forEach { c ->
                        val chosen = valid && normal(hex) == c
                        Box(
                            Modifier.size(40.dp).background(Color(parseColor(c)), RoundedCornerShape(8.dp))
                                .border(
                                    BorderStroke(if (chosen) 3.dp else 1.dp,
                                        if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline),
                                    RoundedCornerShape(8.dp),
                                )
                                .clickable { hex = c },
                        )
                    }
                }
                OutlinedTextField(
                    value = hex, onValueChange = { hex = it.take(7) }, label = { Text("Hex (#RRGGBB)") }, singleLine = true,
                    isError = !valid, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                    leadingIcon = {
                        Box(Modifier.size(22.dp).background(if (valid) Color(parseColor(normal(hex))) else Color.Transparent, CircleShape)
                            .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape))
                    },
                )
            }
        },
        confirmButton = { TextButton(onClick = { onPick(normal(hex)) }, enabled = valid) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
