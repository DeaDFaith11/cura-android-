package com.example.curaandroid

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max

data class MeshPreview(
    val triangles: FloatArray,
    val min: FloatArray,
    val max: FloatArray
) {
    val triangleCount: Int get() = triangles.size / 9
}

object StlParser {
    private const val MAX_TRIANGLES = 150000

    fun parse(file: File): MeshPreview {
        val bytes = file.readBytes()
        val triangles = if (isBinary(bytes)) parseBinary(bytes) else parseAscii(bytes)
        require(triangles.isNotEmpty()) { "В STL нет треугольников" }

        val min = floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE)
        val max = floatArrayOf(-Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
        for (i in triangles.indices step 3) {
            for (axis in 0..2) {
                min[axis] = kotlin.math.min(min[axis], triangles[i + axis])
                max[axis] = kotlin.math.max(max[axis], triangles[i + axis])
            }
        }
        return MeshPreview(triangles, min, max)
    }

    /**
     * CuraEngine shifts a mesh by half the machine size when the bed origin is at
     * the corner, so the mesh itself must be centred on (0, 0). This places the
     * printed object in the middle of the build plate in both origin modes.
     */
    fun centerOnBed(mesh: MeshPreview): MeshPreview {
        val dx = -(mesh.min[0] + mesh.max[0]) / 2f
        val dy = -(mesh.min[1] + mesh.max[1]) / 2f
        val dz = -mesh.min[2]
        val moved = FloatArray(mesh.triangles.size) { i ->
            mesh.triangles[i] + when (i % 3) { 0 -> dx; 1 -> dy; else -> dz }
        }
        return MeshPreview(
            moved,
            floatArrayOf(mesh.min[0] + dx, mesh.min[1] + dy, mesh.min[2] + dz),
            floatArrayOf(mesh.max[0] + dx, mesh.max[1] + dy, mesh.max[2] + dz)
        )
    }

    private fun isBinary(bytes: ByteArray): Boolean {
        if (bytes.size < 84) return false
        val count = ByteBuffer.wrap(bytes, 80, 4).order(ByteOrder.LITTLE_ENDIAN).int
        return count in 1..5_000_000 && bytes.size == 84 + count * 50
    }

    private fun parseBinary(bytes: ByteArray): FloatArray {
        val count = ByteBuffer.wrap(bytes, 80, 4).order(ByteOrder.LITTLE_ENDIAN).int
        val stride = max(1, (count + MAX_TRIANGLES - 1) / MAX_TRIANGLES)
        val out = FloatArray(((count + stride - 1) / stride) * 9)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var outIndex = 0
        for (triangle in 0 until count step stride) {
            val offset = 84 + triangle * 50 + 12 // skip normal
            for (vertex in 0..2) {
                for (axis in 0..2) {
                    out[outIndex++] = buffer.getFloat(offset + vertex * 12 + axis * 4)
                }
            }
        }
        return out
    }

    private fun parseAscii(bytes: ByteArray): FloatArray {
        val result = ArrayList<Float>(MAX_TRIANGLES * 9)
        val numbers = FloatArray(3)
        var numberIndex = 0
        var vertexCount = 0
        val text = String(bytes, Charsets.UTF_8)
        for (line in text.lineSequence()) {
            val trimmed = line.trim()
            if (!trimmed.startsWith("vertex", ignoreCase = true)) continue
            val parts = trimmed.split(Regex("\\s+"))
            if (parts.size < 4) continue
            for (axis in 0..2) {
                numbers[axis] = parts[axis + 1].toFloatOrNull() ?: return FloatArray(0)
            }
            for (axis in 0..2) result.add(numbers[axis])
            vertexCount++
            if (vertexCount >= MAX_TRIANGLES * 3) break
        }
        return FloatArray(result.size) { result[it] }
    }
}
