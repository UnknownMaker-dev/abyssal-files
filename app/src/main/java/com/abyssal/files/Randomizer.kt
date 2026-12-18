package com.abyssal.files

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.random.Random

/**
 * Makes a copy of a pack (folder or .zip/.mcpack/.mcaddon) with scrambled file names, and rewrites the paths that
 * point to them inside the pack's JSON, so the pack keeps working.
 *
 * A file keeps its name when the game finds it by name: essential files (manifest.json, blocks.json…), .txt, .lang,
 * scripts, functions, structures, texture sets, and textures/sounds the pack's own files don't point to
 * (those replace vanilla ones). Folders keep their names.
 */
object Randomizer {

    /** Files the game looks up by name. */
    val ESSENTIAL = setOf(
        "manifest.json", "pack_icon.png", "pack_icon.jpg", "pack_icon.jpeg", "bug_pack_icon.png", "world_icon.jpeg",
        "blocks.json", "sounds.json", "biomes_client.json", "loading_messages.json", "splashes.json", "contents.json",
        "textures_list.json", "terrain_texture.json", "item_texture.json", "flipbook_textures.json",
        "sound_definitions.json", "music_definitions.json", "_ui_defs.json", "_global_variables.json",
        "languages.json", "language_names.json", "world_behavior_packs.json", "world_resource_packs.json",
        "world_behavior_pack_history.json", "world_resource_pack_history.json", "level.dat", "level.dat_old",
        "levelname.txt", "signatures.json", "tick.json", "camera_presets.json", "mobile_blocks.json",
        "fog_definitions.json", "biomes.json", "item_catalog.json", "crafting_item_catalog.json",
        "glyph_e0.png", "glyph_e1.png", "glyph_e2.png", "default8.png", "pack_manifest.json",
    )

    /** Kinds of file found by name (or by path from code we don't rewrite). */
    private val KEEP_EXT = setOf(
        "txt", "lang", "mcfunction", "js", "mjs", "ts", "mcstructure", "material", "fragment", "vertex",
        "bin", "dat", "ldb", "log", "md", "texture_set",
    )

    /** Folders whose JSON is loaded by scanning, so those files can take any name. */
    private val SCANNED = setOf(
        "entity", "entities", "attachables", "models", "animations", "animation_controllers", "render_controllers",
        "particles", "items", "blocks", "recipes", "spawn_rules", "feature_rules", "features", "fogs", "cameras",
        "dimensions", "aim_assist", "volumes", "item_catalog",
    )

    /** Folders left exactly as they are. */
    private val KEEP_DIRS = setOf("texts", "functions", "scripts", "structures", "db", "subpacks", "font", "materials", "shaders")

    /** Files whose text may hold paths to other files of the pack. */
    private val TEXT_EXT = setOf("json", "jsonc", "material")

    /** Archives inside an add-on that get randomized too. */
    private val NESTED = setOf("mcpack", "zip")

    class Result(val renamed: Int, val kept: Int)

    private class Entry(val path: String, val isDir: Boolean, val size: Long, val open: () -> InputStream)

    // ---- names ----

    private val LEET = mapOf('a' to '4', 'e' to '3', 'i' to '1', 'o' to '0', 's' to '5', 't' to '7', 'b' to '8', 'g' to '9', 'z' to '2')
    private const val FILL = "abcdefghijklmnopqrstuvwxyz0123456789"

    /** "zombie_head" → e.g. "3dhz0mb1ek4". Letters shuffled, some turned into numbers, a few extra characters. */
    fun scramble(stem: String, rnd: Random = Random.Default): String {
        val chars = stem.lowercase().filter { it in 'a'..'z' || it in '0'..'9' }.toMutableList()
        while (chars.size < 6) chars += FILL[rnd.nextInt(FILL.length)]
        repeat(2 + rnd.nextInt(3)) { chars.add(rnd.nextInt(chars.size + 1), FILL[rnd.nextInt(FILL.length)]) }
        chars.shuffle(rnd)
        return chars.map { c -> LEET[c]?.takeIf { rnd.nextInt(100) < 45 } ?: c }.joinToString("")
    }

    // ---- planning ----

    private fun ext(name: String) = name.substringAfterLast('.', "").lowercase()

    /** Folder of each pack inside the archive ("" for the root): where its manifest.json is. */
    private fun packRoots(paths: Collection<String>): List<String> =
        paths.filter { it == "manifest.json" || it.endsWith("/manifest.json") }
            .map { it.removeSuffix("manifest.json") }
            .ifEmpty { listOf("") }
            .sortedByDescending { it.length }

    private fun rootOf(path: String, roots: List<String>) = roots.firstOrNull { path.startsWith(it) } ?: ""

    /** Every JSON string in [text] (keys too), with where it starts and ends, comments skipped. */
    private fun strings(text: String): Sequence<IntRange> = sequence {
        var i = 0
        val n = text.length
        while (i < n) {
            val c = text[i]
            when {
                c == '"' -> {
                    val start = i + 1
                    i++
                    while (i < n && text[i] != '"') { if (text[i] == '\\') i++; i++ }
                    yield(start until minOf(i, n))
                    i++
                }
                c == '/' && i + 1 < n && text[i + 1] == '/' -> { while (i < n && text[i] != '\n') i++ }
                c == '/' && i + 1 < n && text[i + 1] == '*' -> {
                    i += 2
                    while (i + 1 < n && !(text[i] == '*' && text[i + 1] == '/')) i++
                    i += 2
                }
                else -> i++
            }
        }
    }

    private fun normalize(s: String) = s.replace("\\/", "/").replace("\\\\", "/").replace('\\', '/').removePrefix("./")

    /**
     * Decides the new names. [texts] gives the text of a JSON file by path (read lazily).
     * Returns old path → new path, only for files that change.
     */
    private fun plan(
        entries: List<Entry>, texts: (String) -> String?, rnd: Random, vanilla: Set<String>, step: () -> Unit,
    ): Map<String, String> {
        val files = entries.filter { !it.isDir }.map { it.path }
        val roots = packRoots(files)
        val fileSet = files.toHashSet()
        val byDir = files.groupBy { it.substringBeforeLast('/', "") }

        // Texture sets: the set and every image it names keep their names
        val keep = HashSet<String>()
        files.filter { it.endsWith(".texture_set.json", true) }.forEach { set ->
            keep += set
            val stem = set.substringAfterLast('/').dropLast(".texture_set.json".length)
            val names = HashSet<String>().apply { add(stem) }
            texts(set)?.let { t -> strings(t).forEach { r -> names += normalize(t.substring(r)) } }
            byDir[set.substringBeforeLast('/', "")].orEmpty()
                .filter { it.substringAfterLast('/').substringBeforeLast('.') in names }
                .forEach { keep += it }
        }

        // Which files could be renamed, by "pack root → path inside the pack without extension"
        fun candidate(p: String): Boolean {
            val name = p.substringAfterLast('/')
            val inPack = p.removePrefix(rootOf(p, roots))
            val top = inPack.substringBefore('/')
            return '/' in inPack && p !in keep && name.lowercase() !in ESSENTIAL && !name.startsWith(".") &&
                ext(name) !in KEEP_EXT && ext(name) !in NESTED && name.contains('.') &&
                top !in KEEP_DIRS && !name.endsWith(".texture_set.json", true) &&
                inPack.substringBeforeLast('.') !in vanilla
        }

        // Pack-relative path (with and without extension) → files it can mean
        val byRef = HashMap<String, MutableList<String>>()
        files.filter(::candidate).forEach { p ->
            val root = rootOf(p, roots)
            val rel = p.removePrefix(root)
            byRef.getOrPut(root + "\u0000" + rel) { ArrayList() } += p
            byRef.getOrPut(root + "\u0000" + rel.substringBeforeLast('.')) { ArrayList() } += p
        }

        // Files some JSON of the same pack points to
        val referenced = HashSet<String>()
        files.filter { ext(it) in TEXT_EXT }.forEach { j ->
            val t = texts(j) ?: return@forEach
            val root = rootOf(j, roots)
            strings(t).forEach { r ->
                if (r.last - r.first in 2..400) byRef[root + "\u0000" + normalize(t.substring(r))]?.let { referenced += it }
            }
            step()
        }

        val toRename = files.filter(::candidate).filter { p ->
            val top = p.removePrefix(rootOf(p, roots)).substringBefore('/')
            p in referenced || (top in SCANNED && ext(p) == "json")
        }

        // Files that share a path without extension (x.png + x.tga) get the same new name
        val taken = fileSet.toHashSet()
        // "folder/stem" already used, so a new name never shares a stem with another file there
        val takenStems = files.mapTo(HashSet()) { it.substringBeforeLast('/', "") + "/" + it.substringAfterLast('/').substringBefore('.') }
        val stems = HashMap<String, String>()
        val out = LinkedHashMap<String, String>()
        toRename.sorted().forEach { p ->
            val dir = p.substringBeforeLast('/') + "/"
            val name = p.substringAfterLast('/')
            val stem = name.substringBefore('.')
            val e = name.substringAfterLast('.')
            val key = dir + name.substringBeforeLast('.')
            val newStem = stems.getOrPut(key) {
                var s: String
                var tries = 0
                do { s = scramble(stem, rnd); tries++ } while (
                    "$dir$s" in takenStems && tries < 50
                )
                takenStems += "$dir$s"
                s
            }
            val np = "$dir$newStem.$e"
            if (np in taken && np != p) return@forEach
            taken += np
            out[p] = np
        }
        return out
    }

    /** Points every path in [text] that belongs to a renamed file to its new name. */
    private fun rewrite(text: String, root: String, roots: List<String>, renames: Map<String, String>): String? {
        // Pack-relative old path (with and without extension) → new one
        val map = HashMap<String, String>()
        renames.forEach { (old, new) ->
            if (rootOf(old, roots) != root) return@forEach
            val o = old.removePrefix(root); val n = new.removePrefix(root)
            map[o] = n
            map[o.substringBeforeLast('.')] = n.substringBeforeLast('.')
        }
        if (map.isEmpty()) return null
        val sb = StringBuilder()
        var last = 0
        var changed = false
        for (r in strings(text)) {
            val raw = text.substring(r)
            val s = normalize(raw)
            val dot = raw.startsWith("./")
            val n = map[s] ?: continue
            val escaped = if ("\\/" in raw) n.replace("/", "\\/") else n
            sb.append(text, last, r.first).append(if (dot) "./$escaped" else escaped)
            last = r.last + 1
            changed = true
        }
        if (!changed) return null
        sb.append(text, last, text.length)
        return sb.toString()
    }

    // ---- running ----

    /** Files done / total. Return false to cancel. */
    fun interface Progress { fun update(done: Int, total: Int): Boolean }

    class Cancelled : Exception("Cancelled")

    /**
     * Writes the randomized copy of [src] (a folder or a zip-like archive) to [out] as a zip.
     * [vanilla]: paths inside a pack, without extension, of files that replace vanilla ones (kept as they are).
     */
    fun run(
        src: File, out: OutputStream, vanilla: Set<String> = emptySet(),
        rnd: Random = Random.Default, progress: Progress = Progress { _, _ -> true },
    ): Result {
        val zo = ZipOutputStream(out)
        val r = if (src.isDirectory) {
            val entries = src.walkTopDown().filter { it != src }.map { f ->
                Entry(f.relativeTo(src).path.replace('\\', '/'), f.isDirectory, if (f.isFile) f.length() else 0L) { f.inputStream() }
            }.toList()
            write(entries, zo, rnd, vanilla, progress)
        } else FileOps.openZip(src).use { z ->
            val seen = HashSet<String>()
            val entries = z.entries().toList().mapNotNull { e ->
                val p = e.name.replace('\\', '/').trimStart('/').trimEnd('/')
                if (p.isEmpty() || !seen.add(p)) null
                else Entry(p, e.isDirectory, e.size.coerceAtLeast(0)) { z.getInputStream(e) }
            }
            write(entries, zo, rnd, vanilla, progress)
        }
        zo.finish()
        return r
    }

    private fun write(entries: List<Entry>, zo: ZipOutputStream, rnd: Random, vanilla: Set<String>, progress: Progress?): Result {
        val byPath = entries.associateBy { it.path }
        // Read when needed (twice per JSON: once for paths, once when written) instead of keeping them all in memory
        fun text(p: String): String? {
            val e = byPath[p] ?: return null
            return if (e.size > 8_000_000) null else runCatching { e.open().use { it.readBytes() }.toString(Charsets.UTF_8) }.getOrNull()
        }
        // Progress: reading every JSON for paths, then writing every file
        val total = entries.count { !it.isDir } + entries.count { !it.isDir && ext(it.path) in TEXT_EXT }
        var done = 0
        val step = { if (progress != null && !progress.update(++done, total)) throw Cancelled() }
        val renames = plan(entries, ::text, rnd, vanilla, step)
        val roots = packRoots(entries.filter { !it.isDir }.map { it.path })
        var renamed = 0
        var kept = 0
        val written = HashSet<String>()
        for (e in entries) {
            if (e.isDir) {
                if (written.add(e.path + "/")) { zo.putNextEntry(ZipEntry(e.path + "/")); zo.closeEntry() }
                continue
            }
            val target = renames[e.path] ?: e.path
            if (!written.add(target)) continue
            if (target != e.path) renamed++ else kept++
            zo.putNextEntry(ZipEntry(target))
            when {
                ext(e.path) in TEXT_EXT -> {
                    val t = text(e.path)
                    val nt = t?.let { rewrite(it, rootOf(e.path, roots), roots, renames) }
                    if (nt != null) zo.write(nt.toByteArray(Charsets.UTF_8)) else e.open().use { it.copyTo(zo) }
                }
                ext(e.path) in NESTED && e.size in 1 until 256_000_000 -> {
                    // A pack inside an add-on is randomized on its own
                    val bytes = e.open().use { it.readBytes() }
                    val nested = runCatching { nestedEntries(bytes) }.getOrNull()
                    if (nested == null || nested.none { it.path == "manifest.json" || it.path.endsWith("/manifest.json") }) zo.write(bytes)
                    else {
                        val buf = ByteArrayOutputStream()
                        val inner = ZipOutputStream(buf)
                        val r = write(nested, inner, rnd, vanilla, null)
                        inner.finish()
                        renamed += r.renamed; kept += r.kept
                        zo.write(buf.toByteArray())
                    }
                }
                else -> e.open().use { it.copyTo(zo) }
            }
            zo.closeEntry()
            step()
        }
        return Result(renamed, kept)
    }

    private fun nestedEntries(bytes: ByteArray): List<Entry> {
        val out = ArrayList<Entry>()
        val seen = HashSet<String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                val p = e.name.replace('\\', '/').trimStart('/').trimEnd('/')
                if (p.isEmpty() || !seen.add(p)) continue
                val data = if (e.isDirectory) ByteArray(0) else z.readBytes()
                out += Entry(p, e.isDirectory, data.size.toLong()) { ByteArrayInputStream(data) }
            }
        }
        return out
    }

    /** Loads the vanilla path list shipped in the app's assets. */
    fun loadVanilla(open: () -> InputStream): Set<String> = open().bufferedReader().useLines { l ->
        l.filter { it.isNotBlank() && !it.startsWith("#") }.toHashSet()
    }
}
