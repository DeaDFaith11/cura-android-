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
data class TmfItem(
    val objectId: String,
    val scale: Float,
    val dx: Float,
    val dy: Float,
    val dz: Float
)

class TmfObject {
    val vertices = ArrayList<TmfVertex>()
    val triangles = ArrayList<TmfTriangle>()
}

/** Minimal 3MF (ZIP + 3D/3dmodel.model) reader for the model preview and slicer. */
object ThreeMfParser {
    fun is3mf(file: File): Boolean {
        if (file.extension.equals("3mf", ignoreCase = true)) return true
        if (file.length() < 4) return false
        val bytes = ByteArray(2)
        file.inputStream().use { it.read(bytes) }
        return bytes[0] == 'P'.toByte() && bytes[1] == 'K'.toByte()
    }

    fun parse(file: File): MeshPreview {
        val modelXml = readZipEntry(file, "3D/3dmodel.model")
            ?: throw IllegalArgumentException("3MF: 3D/3dmodel.model not found")
        val objects = HashMap<String, TmfObject>()
        val items = ArrayList<TmfItem>()

        val parser = XmlPullParserFactory.newInstance().newPullParser()
        parser.setInput(StringReader(modelXml))
        var current: TmfObject? = null
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                when (parser.name) {
                    "object" -> {
                        val id = parser.attr("id") ?: ""
                        current = objects.getOrPut(id) { TmfObject() }
                    }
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
                    "item" -> items.add(
                        TmfItem(
                            parser.attr("objectid") ?: "",
                            parser.attr("scale")?.toFloatOrNull() ?: 1f,
                            parser.attr("x")?.toFloatOrNull() ?: 0f,
                            parser.attr("y")?.toFloatOrNull() ?: 0f,
                            parser.attr("z")?.toFloatOrNull() ?: 0f
                        )
                    )
                }
            } else if (event == XmlPullParser.END_TAG && parser.name == "object") {
                current = null
            }
            event = parser.next()
        }

        val selected = if (items.isEmpty()) objects.keys.map { TmfItem(it, 1f, 0f, 0f, 0f) }
        else items
        val out = ArrayList<Float>(selected.size * 9)
        var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE
        var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        var minZ = Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE
        for (item in selected) {
            val obj = objects[item.objectId] ?: continue
            fun point(index: Int): TmfVertex {
                val v = obj.vertices.getOrNull(index) ?: TmfVertex(0f, 0f, 0f)
                return TmfVertex(
                    v.x * item.scale + item.dx,
                    v.y * item.scale + item.dy,
                    v.z * item.scale + item.dz
                )
            }
            for (t in obj.triangles) {
                val a = point(t.a); val b = point(t.b); val c = point(t.c)
                for (v in listOf(a, b, c)) {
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

    /** CuraEngine reads meshes from STL, so convert the 3MF result before slicing. */
    fun writeStl(mesh: MeshPreview, output: File) {
        val data = ByteArrayOutputStream()
        data.write(ByteArray(80))
        val count = mesh.triangleCount
        val header = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(count).array()
        data.write(header)
        val t = mesh.triangles
        var i = 0
        while (i < t.size) {
            val ux = t[i + 3] - t[i]; val uy = t[i + 4] - t[i + 1]; val uz = t[i + 5] - t[i + 2]
            val vx = t[i + 6] - t[i]; val vy = t[i + 7] - t[i + 1]; val vz = t[i + 8] - t[i + 2]
            val nx = uy * vz - uz * vy
            val ny = uz * vx - ux * vz
            val nz = ux * vy - uy * vx
            val buffer = ByteBuffer.allocate(50).order(ByteOrder.LITTLE_ENDIAN)
            buffer.putFloat(nx); buffer.putFloat(ny); buffer.putFloat(nz)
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

    private fun readZipEntry(file: File, suffix: String): String? {
        ZipInputStream(file.inputStream()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (entry.name.endsWith(suffix, ignoreCase = true)) {
                    val out = ByteArrayOutputStream()
                    zip.copyTo(out)
                    return String(out.toByteArray(), Charsets.UTF_8)
                }
                entry = zip.nextEntry
            }
        }
        return null
    }
}
