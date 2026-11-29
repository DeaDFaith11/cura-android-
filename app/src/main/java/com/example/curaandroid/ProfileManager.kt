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

    fun builtIn(): CuraProfile = CuraProfile(DEFAULT_NAME, emptyMap())

    /** Loads JSON profiles and Cura's .curaprofile (ZIP with INI sections). */
    fun load(directory: File): List<CuraProfile> {
        val profiles = mutableListOf(builtIn())
        directory.mkdirs()
        directory.listFiles { file ->
            file.isFile && (file.extension.equals("json", true) ||
                    file.extension.equals("curaprofile", true))
        }?.sortedBy { it.name }?.forEach { file ->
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
            parseCuraProfile(String(readFirstZipEntry(bytes), Charsets.UTF_8), file)
        } else {
            val text = String(bytes, Charsets.UTF_8)
            if (text.trimStart().startsWith("{")) parseJson(text, file)
            else parseCuraProfile(text, file)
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

    /** Cura exports .curaprofile as a ZIP containing an INI-like container. */
    private fun parseCuraProfile(text: String, file: File): CuraProfile? {
        var section = ""
        var name = file.nameWithoutExtension
        val settings = LinkedHashMap<String, String>()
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
                "general" -> if (key.equals("name", true) && value.isNotEmpty()) name = value
                "values" -> if (value.isNotEmpty()) settings[key] = value
            }
        }
        if (settings.isEmpty()) return null
        return CuraProfile(name, settings, file)
    }

    private fun readFirstZipEntry(bytes: ByteArray): ByteArray {
        ZipInputStream(bytes.inputStream()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val output = ByteArrayOutputStream()
                    zip.copyTo(output)
                    return output.toByteArray()
                }
                entry = zip.nextEntry
            }
        }
        return ByteArray(0)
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
