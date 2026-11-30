package com.example.curaandroid

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipInputStream
import kotlin.math.max
import kotlin.math.min

data class TmfVertex(val x: Float, val y: Float, val z: Float)
data class TmfTriangle(val a: Int, val b: Int, val c: Int)
data class TmfItem(val objectId: String, val transform: FloatArray?)

class TmfObject {
    val vertices = ArrayList<TmfVertex>()
    val triangles = ArrayList<TmfTriangle>()
}

/** Minimal 3MF reader: main model, external object models and build transforms. */
object ThreeMfParser {
    private const val EXTERNAL_KEY = "__external__"

    fun is3mf(file: File): Boolean {
        if (file.extension.equals("3mf", ignoreCase = true)) return true
        if (file.length() < 4) return false
        val bytes = ByteArray(2)
        file.inputStream().use { it.read(bytes) }
        return bytes[0] == 'P'.toByte() && bytes[1] == 'K'.toByte()
    }

    fun parse(file: File): MeshPreview {
        val entries = readZip(file)
        val mainXml = entries["3D/3dmodel.model"]
            ?: throw IllegalArgumentException("3MF: 3D/3dmodel.model not found")
        val objects = HashMap<String, TmfObject>()
        val items = ArrayList<TmfItem>()

        parseXml(mainXml, objects, items, collectItems = true)
        // Many slicers store the actual mesh in external object_*.model files.
        entries.forEach { (name, xml) ->
            if (name.contains("3D/Objects/") && name.endsWith(".model", ignoreCase = true)) {
                val external = HashMap<String, TmfObject>()
                parseXml(xml, external, items, collectItems = false)
                val combined = objects.getOrPut(EXTERNAL_KEY) { TmfObject() }
                external.values.forEach { obj ->
                    val offset = combined.vertices.size
                    combined.vertices.addAll(obj.vertices)
                    obj.triangles.forEach {
                        combined.triangles.add(
                            TmfTriangle(it.a + offset, it.b + offset, it.c + offset)
                        )
                    }
                }
            }
        }

        // If a build item references an object without a mesh, use the external mesh.
        val selected = if (items.isEmpty()) {
            objects.keys.map { TmfItem(it, identity()) }
        } else {
            items.map { item ->
                if (objects[item.objectId]?.triangles?.isEmpty() != false &&
                    objects[EXTERNAL_KEY]?.triangles?.isNotEmpty() == true
                ) item.copy(objectId = EXTERNAL_KEY) else item
            }
        }

        val out = ArrayList<Float>(selected.size * 9)
        var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE
        var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        var minZ = Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE
        for (item in selected) {
            val obj = objects[item.objectId] ?: continue
            val m = item.transform ?: identity()
            fun point(index: Int): TmfVertex {
                val v = obj.vertices.getOrNull(index) ?: TmfVertex(0f, 0f, 0f)
                return TmfVertex(
                    m[0] * v.x + m[1] * v.y + m[2] * v.z + m[9],
                    m[3] * v.x + m[4] * v.y + m[5] * v.z + m[10],
                    m[6] * v.x + m[7] * v.y + m[8] * v.z + m[11]
                )
            }
            for (t in obj.triangles) {
                for (v in listOf(point(t.a), point(t.b), point(t.c))) {
                    out.add(v.x); out.add(v.y); out.add(v.z)
                    minX = min(minX, v.x); maxX = max(maxX, v.x)
                    minY = min(minY, v.y); maxY = max(maxY, v.y)
                    minZ = min(minZ, v.z); maxZ = max(maxZ, v.z)
                }
            }
        }
        if (out.isEmpty()) throw IllegalArgumentException("3MF: no triangles found")
        return MeshPreview(
            FloatArray(out.size) { out[it] },
            floatArrayOf(minX, minY, minZ),
            floatArrayOf(maxX, maxY, maxZ)
        )
    }

    private fun identity(): FloatArray =
        floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f)

    private fun parseXml(
        xml: String,
        objects: HashMap<String, TmfObject>,
        items: ArrayList<TmfItem>,
        collectItems: Boolean
    ) {
        val parser = XmlPullParserFactory.newInstance().newPullParser()
        parser.setInput(StringReader(xml))
        var current: TmfObject? = null
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                when (parser.name) {
                    "object" -> current = objects.getOrPut(parser.attr("id") ?: "") { TmfObject() }
                    "vertex" -> current?.let {
                        it.vertices.add(
                            TmfVertex(
                                parser.attr("x")?.toFloatOrNull() ?: 0f,
                                parser.attr("y")?.toFloatOrNull() ?: 0f,
                                parser.attr("z")?.toFloatOrNull() ?: 0f
                            )
                        )
                    }
                    "triangle" -> current?.let {
                        it.triangles.add(
                            TmfTriangle(
                                parser.attr("v1")?.toIntOrNull() ?: 0,
                                parser.attr("v2")?.toIntOrNull() ?: 0,
                                parser.attr("v3")?.toIntOrNull() ?: 0
                            )
                        )
                    }
                    "item" -> if (collectItems) {
                        val transform = parser.attr("transform")
                            ?.split(Regex("\\s+"))?.mapNotNull { it.toFloatOrNull() }
                        items.add(
                            TmfItem(
                                parser.attr("objectid") ?: "",
                                if (transform?.size == 12) FloatArray(12) { transform[it] } else identity()
                            )
                        )
                    }
                }
            } else if (event == XmlPullParser.END_TAG && parser.name == "object") {
                current = null
            }
            event = parser.next()
        }
    }

    /** CuraEngine reads meshes from STL, so convert the 3MF result before slicing. */
    fun writeStl(mesh: MeshPreview, output: File) {
        val data = ByteArrayOutputStream()
        data.write(ByteArray(80))
        data.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(mesh.triangleCount).array())
        val t = mesh.triangles
        var i = 0
        while (i < t.size) {
            val ux = t[i + 3] - t[i]; val uy = t[i + 4] - t[i + 1]; val uz = t[i + 5] - t[i + 2]
            val vx = t[i + 6] - t[i]; val vy = t[i + 7] - t[i + 1]; val vz = t[i + 8] - t[i + 2]
            val buffer = ByteBuffer.allocate(50).order(ByteOrder.LITTLE_ENDIAN)
            buffer.putFloat(uy * vz - uz * vy)
            buffer.putFloat(uz * vx - ux * vz)
            buffer.putFloat(ux * vy - uy * vx)
            for (j in 0..8) buffer.putFloat(t[i + j])
            buffer.putShort(0)
            data.write(buffer.array())
            i += 9
        }
        FileOutputStream(output).use { it.write(data.toByteArray()) }
    }

    private fun XmlPullParser.attr(name: String): String? {
        for (i in 0 until attributeCount) {
            if (getAttributeName(i) == name) return getAttributeValue(i)
        }
        return null
    }

    private fun readZip(file: File): Map<String, String> {
        val result = HashMap<String, String>()
        ZipInputStream(file.inputStream()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (!entry.isDirectory && entry.name.endsWith(".model", ignoreCase = true)) {
                    val out = ByteArrayOutputStream()
                    zip.copyTo(out)
                    result[entry.name] = String(out.toByteArray(), Charsets.UTF_8)
                }
                entry = zip.nextEntry
            }
        }
        return result
    }
}
