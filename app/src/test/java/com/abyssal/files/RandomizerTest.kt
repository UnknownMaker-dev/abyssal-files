package com.abyssal.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.random.Random

class RandomizerTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun zipBytes(files: Map<String, String>): ByteArray {
        val b = ByteArrayOutputStream()
        ZipOutputStream(b).use { z -> files.forEach { (n, c) -> z.putNextEntry(ZipEntry(n)); z.write(c.toByteArray()); z.closeEntry() } }
        return b.toByteArray()
    }

    private fun read(bytes: ByteArray): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        ZipInputStream(bytes.inputStream()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (!e.isDirectory) out[e.name] = z.readBytes().toString(Charsets.UTF_8)
            }
        }
        return out
    }

    private val pack = mapOf(
        "manifest.json" to "{}",
        "pack_icon.png" to "icon",
        "blocks.json" to "{}",
        "loading_messages.json" to "{}",
        "credits.txt" to "thanks",
        "texts/en_US.lang" to "a=b",
        "textures/terrain_texture.json" to """{"texture_data":{"ruby":{"textures":"textures/blocks/ruby_ore"}}}""",
        "textures/blocks/ruby_ore.png" to "RUBY",
        "textures/blocks/stone.png" to "STONE",                        // replaces vanilla: kept
        "textures/blocks/unused_thing.png" to "U",                     // nothing points to it: kept
        "textures/blocks/glow.png" to "G",
        "textures/blocks/glow_mer.png" to "GM",
        "textures/blocks/glow.texture_set.json" to """{"minecraft:texture_set":{"color":"glow","metalness_emissive_roughness":"glow_mer"}}""",
        "entity/ruby_golem.entity.json" to """{"description":{"textures":{"default":"textures\/entity\/ruby_golem"}}}""",
        "textures/entity/ruby_golem.png" to "GOLEM",
        "models/entity/ruby_golem.geo.json" to "{}",
        "sounds/sound_definitions.json" to """{"x":{"sounds":["sounds/mob/ruby"]}} // "sounds/mob/ruby" in a comment""",
        "sounds/mob/ruby.ogg" to "OGG",
    )

    private fun run(files: Map<String, String>, seed: Int = 1): Pair<Map<String, String>, Randomizer.Result> {
        val src = File(tmp.root, "pack.mcpack").apply { writeBytes(zipBytes(files)) }
        val out = ByteArrayOutputStream()
        val r = Randomizer.run(src, out, setOf("textures/blocks/stone"), Random(seed))
        return read(out.toByteArray()) to r
    }

    @Test fun keepsEssentialAndTxtFiles() {
        val (out, _) = run(pack)
        listOf(
            "manifest.json", "pack_icon.png", "blocks.json", "loading_messages.json", "credits.txt", "texts/en_US.lang",
            "textures/terrain_texture.json", "sounds/sound_definitions.json",
        ).forEach { assertTrue(it, it in out) }
    }

    @Test fun keepsVanillaOverridesUnusedFilesAndTextureSets() {
        val (out, _) = run(pack)
        listOf(
            "textures/blocks/stone.png", "textures/blocks/unused_thing.png",
            "textures/blocks/glow.png", "textures/blocks/glow_mer.png", "textures/blocks/glow.texture_set.json",
        ).forEach { assertTrue(it, it in out) }
    }

    @Test fun renamesAndRewritesReferences() {
        val (out, r) = run(pack)
        assertFalse("textures/blocks/ruby_ore.png" in out)
        val ruby = out.entries.single { it.value == "RUBY" }.key
        assertTrue(ruby.startsWith("textures/blocks/") && ruby.endsWith(".png"))
        val terrain = out.getValue("textures/terrain_texture.json")
        assertTrue(terrain, terrain.contains("\"${ruby.removeSuffix(".png")}\""))

        // Escaped slashes stay escaped
        val golem = out.entries.single { it.value == "GOLEM" }.key.removeSuffix(".png")
        val entity = out.entries.single { it.key.startsWith("entity/") }
        assertNotEquals("entity/ruby_golem.entity.json", entity.key)
        assertTrue(entity.value, entity.value.contains(golem.replace("/", "\\/")))

        // Scanned JSON (models) is renamed even though nothing points to it
        assertFalse("models/entity/ruby_golem.geo.json" in out)
        assertEquals(1, out.keys.count { it.startsWith("models/entity/") && it.endsWith(".json") })

        val ogg = out.entries.single { it.value == "OGG" }.key.removeSuffix(".ogg")
        val defs = out.getValue("sounds/sound_definitions.json")
        assertTrue(defs.contains("[\"$ogg\"]"))
        assertTrue("comments are left alone", defs.contains("// \"sounds/mob/ruby\" in a comment"))
        assertEquals(5, r.renamed)
        assertEquals(pack.size, out.size)
    }

    @Test fun samePathDifferentExtensionsShareTheName() {
        val (out, _) = run(
            mapOf(
                "manifest.json" to "{}",
                "textures/item_texture.json" to """{"texture_data":{"a":{"textures":"textures/items/gem"}}}""",
                "textures/items/gem.png" to "P", "textures/items/gem.tga" to "T",
            ),
        )
        val p = out.entries.single { it.value == "P" }.key
        val t = out.entries.single { it.value == "T" }.key
        assertEquals(p.removeSuffix(".png"), t.removeSuffix(".tga"))
        assertNotEquals("textures/items/gem.png", p)
    }

    @Test fun addonPacksAreRandomizedInside() {
        val inner = zipBytes(mapOf("manifest.json" to "{}", "animations/walk.animation.json" to "{}"))
        val src = File(tmp.root, "addon.mcaddon")
        ZipOutputStream(src.outputStream()).use { z -> z.putNextEntry(ZipEntry("RP.mcpack")); z.write(inner); z.closeEntry() }
        val out = ByteArrayOutputStream()
        Randomizer.run(src, out, emptySet(), Random(3))
        val top = ZipInputStream(out.toByteArray().inputStream()).use { z -> z.nextEntry!!.name to z.readBytes() }
        assertEquals("RP.mcpack", top.first)
        val files = read(top.second)
        assertTrue("manifest.json" in files)
        assertFalse("animations/walk.animation.json" in files)
    }

    @Test fun folderInput() {
        val dir = File(tmp.root, "MyPack")
        pack.forEach { (n, c) -> File(dir, n).apply { parentFile?.mkdirs(); writeText(c) } }
        val out = ByteArrayOutputStream()
        val r = Randomizer.run(dir, out, setOf("textures/blocks/stone"), Random(1))
        val files = read(out.toByteArray())
        assertEquals(pack.size, files.size)
        assertEquals(5, r.renamed)
        assertTrue("manifest.json" in files)
    }

    @Test fun cancelStops() {
        val src = File(tmp.root, "pack.zip").apply { writeBytes(zipBytes(pack)) }
        var calls = 0
        val e = runCatching { Randomizer.run(src, ByteArrayOutputStream(), progress = { _, _ -> ++calls < 3 }) }.exceptionOrNull()
        assertTrue(e is Randomizer.Cancelled)
        assertEquals(3, calls)  // stops at the first progress step that says no
    }

    @Test fun scrambledNamesAreSafe() {
        repeat(200) {
            val s = Randomizer.scramble("Zombie_Head-01", Random(it))
            assertTrue(s, s.matches(Regex("[a-z0-9]{6,}")))
        }
    }
}
