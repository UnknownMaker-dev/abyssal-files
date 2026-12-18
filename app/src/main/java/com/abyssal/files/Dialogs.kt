@file:OptIn(ExperimentalLayoutApi::class)

package com.abyssal.files

import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

sealed interface Dlg {
    data class Rename(val item: FileItem) : Dlg
    data object NewFolder : Dlg
    data object NewFile : Dlg
    data object ZipName : Dlg
    data object CompileName : Dlg
    data object Delete : Dlg
    data class Props(val paths: List<String>) : Dlg
    data class ExtractTo(val zip: String, val entry: String? = null) : Dlg
}

@Composable
fun NameDialog(title: String, initial: String, onOk: (String) -> Unit, onDismiss: () -> Unit) {
    // Pre-select the name (without extension) so typing replaces it
    val end = initial.lastIndexOf('.').takeIf { it > 0 } ?: initial.length
    var text by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, end))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Panel2,
        title = { Text(title, fontSize = 16.sp) },
        text = { OutlinedTextField(text, { text = it }, singleLine = true, modifier = Modifier.focusRequester(focus)) },
        confirmButton = { TextButton({ onOk(text.text) }) { Text("OK") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel", color = Dim) } },
    )
}

/** Paste/extract: something with this name is already there. */
@Composable
fun ConflictDialog(c: FmViewModel.ConflictAsk, onAnswer: (Conflict, Boolean) -> Unit, onCancel: () -> Unit) {
    var forAll by remember(c) { mutableStateOf(true) }
    val what = if (c.isDir) "folder" else "file"
    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = Panel2,
        title = { Text("\"${c.name}\" already exists", fontSize = 16.sp) },
        text = {
            Column {
                Text("There's already a $what with this name in ${c.folder}.", color = Dim, fontSize = 14.sp)
                Spacer(Modifier.height(12.dp))
                ConflictChoice(
                    "Overwrite",
                    if (c.isDir) "Merge the folders; files with the same name are replaced" else "Replace the $what that's there",
                    Danger,
                ) { onAnswer(Conflict.OVERWRITE, forAll) }
                ConflictChoice("Rename", "Keep both: the new one is saved as \"${renamed(c.name, c.isDir)}\"", Accent) {
                    onAnswer(Conflict.RENAME, forAll)
                }
                ConflictChoice("Skip", "Leave the existing $what and don't copy this one", Ink) { onAnswer(Conflict.SKIP, forAll) }
                if (c.others > 0) {
                    Row(
                        Modifier.fillMaxWidth().clickable { forAll = !forAll }.padding(top = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(forAll, { forAll = it })
                        Text("Do the same for the other ${c.others} with the same name", color = Ink, fontSize = 13.sp)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onCancel) { Text("Cancel", color = Dim) } },
    )
}

private fun renamed(name: String, isDir: Boolean): String {
    val dot = name.lastIndexOf('.')
    return if (!isDir && dot > 0) name.substring(0, dot) + " (1)" + name.substring(dot) else "$name (1)"
}

@Composable
private fun ConflictChoice(title: String, detail: String, color: androidx.compose.ui.graphics.Color, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 8.dp),
    ) {
        Text(title, color = color, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Text(detail, color = Dim, fontSize = 12.sp)
    }
}

private val RENAME_EXTS = listOf("mcpack", "mcaddon", "zip", "txt", "json", "js")

/** Rename; for files, one tap swaps the extension (".zip" → ".mcpack" and so on). */
@Composable
fun RenameDialog(initial: String, isDir: Boolean, onOk: (String) -> Unit, onDismiss: () -> Unit) {
    val end = initial.lastIndexOf('.').takeIf { it > 0 && !isDir } ?: initial.length
    var text by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, end))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Panel2,
        title = { Text("Rename", fontSize = 16.sp) },
        text = {
            Column {
                OutlinedTextField(text, { text = it }, singleLine = true, modifier = Modifier.focusRequester(focus))
                if (!isDir) {
                    Spacer(Modifier.height(10.dp))
                    Text("Change the extension", color = Dim, fontSize = 12.sp)
                    Spacer(Modifier.height(4.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        RENAME_EXTS.forEach { ext ->
                            FilterChip(
                                selected = text.text.endsWith(".$ext", ignoreCase = true),
                                onClick = {
                                    val t = text.text
                                    val dot = t.lastIndexOf('.')
                                    val base = if (dot > 0) t.substring(0, dot) else t
                                    val n = "$base.$ext"
                                    text = TextFieldValue(n, TextRange(base.length))
                                },
                                label = { Text(".$ext") },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton({ onOk(text.text) }) { Text("OK") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel", color = Dim) } },
    )
}

private val QUICK_EXTS = listOf("txt", "json", "md", "html", "css", "js", "py", "xml", "csv", "sh", "kt", "log")

@Composable
fun NewFileDialog(onOk: (String) -> Unit, onDismiss: () -> Unit) {
    var tf by remember { mutableStateOf(TextFieldValue("new.txt", TextRange(0, 3))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Panel2,
        title = { Text("New file", fontSize = 16.sp) },
        text = {
            Column {
                OutlinedTextField(
                    tf, { tf = it }, singleLine = true,
                    label = { Text("Name.extension") },
                    modifier = Modifier.focusRequester(focus),
                )
                Spacer(Modifier.height(10.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    QUICK_EXTS.forEach { ext ->
                        FilterChip(
                            selected = tf.text.endsWith(".$ext", ignoreCase = true),
                            onClick = {
                                val base = tf.text.substringBeforeLast('.', tf.text).ifBlank { "new" }
                                tf = TextFieldValue("$base.$ext", TextRange(0, base.length))
                            },
                            label = { Text(".$ext", fontSize = 12.sp) },
                        )
                    }
                }
                Text("Any extension works — just type it.", color = Dim, fontSize = 12.sp)
            }
        },
        confirmButton = { TextButton({ onOk(tf.text) }) { Text("Create") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel", color = Dim) } },
    )
}

@Composable
fun DeleteDialog(count: Int, onOk: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Panel2,
        title = { Text("Delete $count item(s)?", fontSize = 16.sp) },
        text = { Text("This can't be undone.", color = Dim, fontSize = 13.sp) },
        confirmButton = { TextButton(onOk) { Text("Delete", color = Danger) } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun PropertiesDialog(paths: List<String>, displayPath: (String) -> String, onDismiss: () -> Unit) {
    val files = remember(paths) { paths.map(::File) }
    val single = files.singleOrNull()
    val needsStats = single == null || single.isDirectory
    val stats by produceState<FileOps.Stats?>(null, paths) {
        if (needsStats) value = withContext(Dispatchers.IO) { FileOps.stats(files) }
    }
    val extra by produceState(emptyList<Pair<String, String>>(), paths) {
        if (single != null && single.isFile) value = withContext(Dispatchers.IO) { FileOps.mediaInfo(single) }
    }

    fun sizeText(b: Long) = "${FileOps.fmtSize(b)}  (${"%,d".format(b)} bytes)"
    val rows = buildList {
        if (single != null) {
            add("Name" to single.name)
            add("Location" to displayPath(single.parent ?: "/"))
            add("Full path" to single.path)
            if (single.isDirectory) {
                add("Type" to "Folder")
                add("Size" to (stats?.let { sizeText(it.size) } ?: "Calculating…"))
                add("Contains" to (stats?.let { "${it.files} files, ${it.dirs} folders" } ?: "Calculating…"))
            } else {
                add("Type" to "${single.extension.uppercase().ifEmpty { "Unknown" }} file · ${FileOps.mime(single)}")
                add("Size" to sizeText(single.length()))
            }
            add("Modified" to FileOps.fmtDateFull(single.lastModified()))
            add("Access" to when {
                single.canRead() && single.canWrite() -> "Read & write"
                single.canRead() -> "Read only"
                else -> "No access"
            })
            add("Hidden" to if (single.isHidden) "Yes" else "No")
            addAll(extra)
        } else {
            val parents = files.mapNotNull { it.parent }.distinct()
            add("Selected" to "${files.size} items (${files.count { it.isDirectory }} folders)")
            add("Location" to (parents.singleOrNull()?.let(displayPath) ?: "Multiple folders"))
            add("Total size" to (stats?.let { sizeText(it.size) } ?: "Calculating…"))
            add("Contains" to (stats?.let { "${it.files} files, ${it.dirs} folders inside" } ?: "Calculating…"))
            add("Last modified" to FileOps.fmtDateFull(files.maxOf { it.lastModified() }))
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Panel2,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (single != null) FileIcon(FileItem.of(single), 32.dp) else KindIcon(Kind.FILE)
                Spacer(Modifier.width(10.dp))
                Text(
                    "Properties", fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        },
        text = {
            SelectionContainer {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    rows.forEach { (k, v) ->
                        Column {
                            Text(k, color = Dim, fontSize = 11.sp)
                            Text(v, color = Ink, fontSize = 14.sp)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("Close") } },
    )
}

/** Simple folder browser: storage volumes at the top level, then subfolders. */
@Composable
fun FolderPickerDialog(vm: FmViewModel, start: File?, title: String, confirm: String, onPick: (File) -> Unit, onDismiss: () -> Unit) {
    var dir by remember { mutableStateOf(start) }
    val subdirs by produceState(emptyList<File>(), dir) {
        value = withContext(Dispatchers.IO) {
            dir?.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }?.sortedBy { it.name.lowercase() }.orEmpty()
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Panel2,
        title = {
            Column {
                Text(title, fontSize = 16.sp)
                Text(dir?.let { vm.displayPath(it.path) } ?: "Storage", fontSize = 12.sp, color = Dim, maxLines = 2)
            }
        },
        text = {
            androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 360.dp)) {
                val d = dir
                if (d == null) {
                    items(vm.volumes.size) { i ->
                        val v = vm.volumes[i]
                        PickerRow(if (v.removable) "sdcard" else "storage", v.label) { dir = v.root }
                    }
                } else {
                    item {
                        PickerRow("folder", "..") {
                            val root = vm.volumeOf(d)?.root
                            dir = if (root == null || d.path == root.path) null else d.parentFile
                        }
                    }
                    items(subdirs.size) { i -> val f = subdirs[i]; PickerRow(IconMap.forFolder(f.name), f.name) { dir = f } }
                }
            }
        },
        confirmButton = { TextButton({ dir?.let(onPick) }, enabled = dir != null) { Text(confirm) } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel", color = Dim) } },
    )
}

@Composable
private fun PickerRow(icon: String, name: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PixIcon(icon, 26.dp)
        Spacer(Modifier.width(10.dp))
        Text(name, color = Ink, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Randomizing file names: how far along, how long is left, and a way to stop. */
@Composable
fun RandomizeDialog(p: FmViewModel.RandomizeProgress, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        containerColor = Panel2,
        title = { Text("Randomizing names", fontSize = 17.sp) },
        text = {
            Column {
                Text(p.name, color = Ink, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(14.dp))
                val f = if (p.total > 0) p.done / p.total.toFloat() else 0f
                if (p.total == 0) {
                    LinearProgressIndicator(Modifier.fillMaxWidth(), color = Accent, trackColor = Panel)
                } else {
                    LinearProgressIndicator(
                        progress = { f }, modifier = Modifier.fillMaxWidth(), color = Accent, trackColor = Panel,
                        drawStopIndicator = {},
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (p.total == 0) "Reading the files…" else "${(f * 100).toInt()}%",
                        color = Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f),
                    )
                    if (p.total > 0) {
                        val elapsed = System.currentTimeMillis() - p.started
                        Text(
                            when {
                                p.done >= p.total -> "Finishing…"
                                p.done * 50 < p.total || elapsed < 1500 -> "Calculating time left…"
                                else -> "About ${fmtLeft(elapsed * (p.total - p.done) / p.done)} left"
                            },
                            color = Dim, fontSize = 13.sp,
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onCancel) { Text("Cancel", color = Danger) } },
    )
}

private fun fmtLeft(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(1)
    return if (s < 60) "$s s" else "${s / 60} min ${s % 60} s"
}
