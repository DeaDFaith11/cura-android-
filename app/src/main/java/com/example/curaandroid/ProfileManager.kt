package com.example.curaandroid

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

data class CuraProfile(
    val name: String,
    val settings: Map<String, String>,
    val file: File? = null
)

object ProfileManager {
    const val DEFAULT_NAME = "По умолчанию (Cura Mobile)"

    private val metadataKeys = setOf(
        "name", "definition", "type", "version", "quality", "material", "variant",
        "machine", "extruder", "profile", "description", "author", "settings", "overrides"
    )

    fun builtIn(): CuraProfile = CuraProfile(
        DEFAULT_NAME,
        mapOf(
            "layer_height" to "0.2",
            "infill_sparse_density" to "20",
            "wall_line_count" to "2",
            "material_print_temperature" to "205",
            "material_bed_temperature" to "60",
            "speed_print" to "60"
        )
    )

    /** Loads JSON profiles and Cura's .curaprofile (ZIP with one or more INI containers). */
    fun load(directory: File): List<CuraProfile> {
        val profiles = mutableListOf(builtIn())
        directory.mkdirs()
        // Accept any regular file: .curaprofile exports often have no extension.
        directory.listFiles { it.isFile }?.sortedBy { it.name }?.forEach { file ->
            try {
                parse(file)?.let { profiles.add(it) }
            } catch (_: Exception) {
                // Ignore a broken profile instead of breaking the whole list.
            }
        }
        return profiles
    }

    fun parse(file: File): CuraProfile? {
        val bytes = file.readBytes()
        return if (bytes.size > 1 && bytes[0] == 'P'.toByte() && bytes[1] == 'K'.toByte()) {
            parseCuraProfile(readZipEntries(bytes), file)
        } else {
            val text = String(bytes, Charsets.UTF_8)
            if (text.trimStart().startsWith("{")) parseJson(text, file)
            else parseCuraProfile(listOf(text), file)
        }
    }

    private fun parseJson(text: String, file: File): CuraProfile? {
        val root = JSONObject(text)
        val container = root.optJSONObject("settings")
            ?: root.optJSONObject("overrides")
            ?: root
        val settings = LinkedHashMap<String, String>()
        val keys = container.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (container === root && key in metadataKeys) continue
            val raw = container.opt(key) ?: continue
            val value = when (raw) {
                is JSONObject -> raw.opt("value") ?: continue
                is org.json.JSONArray -> continue
                JSONObject.NULL -> continue
                else -> raw
            }
            val result = value.toString().trim()
            if (result.isNotEmpty()) settings[key] = result
        }
        if (settings.isEmpty()) return null
        return CuraProfile(root.optString("name", file.nameWithoutExtension), settings, file)
    }

    /** Cura exports .curaprofile as a ZIP of INI containers (global + extruder stacks). */
    private fun parseCuraProfile(entries: List<String>, file: File): CuraProfile? {
        val settings = LinkedHashMap<String, String>()
        var name: String? = null
        for (text in entries) {
            var section = ""
            text.lineSequence().forEach { raw ->
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) return@forEach
                if (line.startsWith("[") && line.endsWith("]")) {
                    section = line.removePrefix("[").removeSuffix("]").trim().lowercase()
                    return@forEach
                }
                val separator = line.indexOf('=')
                if (separator < 0) return@forEach
                val key = line.substring(0, separator).trim()
                val value = line.substring(separator + 1).trim()
                when (section) {
                    "general" -> if (key.equals("name", true) && value.isNotEmpty() && name == null) {
                        name = value
                    }
                    "values" -> if (value.isNotEmpty()) settings[key] = value
                }
            }
        }
        val profileName = name ?: return null
        // A profile with no explicit overrides is still a valid, selectable profile.
        return CuraProfile(profileName, settings, file)
    }

    private fun readZipEntries(bytes: ByteArray): List<String> {
        val result = ArrayList<String>()
        ZipInputStream(bytes.inputStream()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val output = ByteArrayOutputStream()
                    zip.copyTo(output)
                    result.add(String(output.toByteArray(), Charsets.UTF_8))
                }
                entry = zip.nextEntry
            }
        }
        return result
    }

    fun store(directory: File, source: File, displayName: String): CuraProfile {
        directory.mkdirs()
        val safe = displayName.replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_').ifEmpty { "profile" }
        val extension = when {
            safe.endsWith(".json", true) || safe.endsWith(".curaprofile", true) -> ""
            source.extension.equals("curaprofile", true) -> ".curaprofile"
            else -> ".json"
        }
        val base = safe.removeSuffix(".json").removeSuffix(".curaprofile")
        var target = File(directory, "$base$extension")
        var counter = 1
        while (target.exists()) {
            target = File(directory, "${base}_${counter++}$extension")
        }
        source.copyTo(target, overwrite = true)
        return parse(target) ?: CuraProfile(target.nameWithoutExtension, emptyMap(), target)
    }

    /** Saves current settings as a new JSON profile inside the app's profile directory. */
    fun save(directory: File, name: String, settings: Map<String, String>): CuraProfile {
        directory.mkdirs()
        val safe = name.replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_').ifEmpty { "profile" }
        var target = File(directory, "$safe.json")
        var counter = 1
        while (target.exists()) {
            target = File(directory, "${safe}_${counter++}.json")
        }
        target.writeText(exportJson(name, settings))
        return parse(target) ?: CuraProfile(name, settings, target)
    }

    fun exportJson(name: String, settings: Map<String, String>): String {
        val root = JSONObject()
        root.put("name", name)
        root.put("definition", "fdmprinter")
        val body = JSONObject()
        settings.forEach { (key, value) -> body.put(key, value) }
        root.put("settings", body)
        return root.toString(2)
    }
}
