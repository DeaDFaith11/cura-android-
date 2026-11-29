package com.example.curaandroid

import org.json.JSONObject
import java.io.File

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

    /** Reads Cura-style JSON: a "settings" (or "overrides") object, or a plain key/value object. */
    fun load(directory: File): List<CuraProfile> {
        val profiles = mutableListOf(builtIn())
        directory.mkdirs()
        directory.listFiles { file -> file.isFile && file.extension.equals("json", true) }
            ?.sortedBy { it.name }
            ?.forEach { file ->
                try {
                    parse(file)?.let { profiles.add(it) }
                } catch (_: Exception) {
                    // Skip malformed files instead of breaking the whole list.
                }
            }
        return profiles
    }

    fun parse(file: File): CuraProfile? {
        val root = JSONObject(file.readText())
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
            val text = value.toString().trim()
            if (text.isNotEmpty()) settings[key] = text
        }
        if (settings.isEmpty()) return null
        val name = root.optString("name", file.nameWithoutExtension)
        return CuraProfile(name, settings, file)
    }

    fun store(directory: File, source: File, displayName: String): CuraProfile {
        directory.mkdirs()
        val safe = displayName.replace(Regex("[^A-Za-z0-9._-]+"), "_")
            .trim('_')
            .ifEmpty { "profile" }
        var target = File(directory, if (safe.endsWith(".json", true)) safe else "$safe.json")
        var counter = 1
        while (target.exists()) {
            target = File(directory, "${safe.removeSuffix(".json")}_${counter++}.json")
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
