package com.example.curaandroid

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import java.io.File
import kotlin.math.max
import kotlin.math.min

class LayerPreviewView(context: Context) : View(context) {
    private val layers = HashMap<Int, MutableList<FloatArray>>()
    private var currentLayer = 0
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(30, 110, 190)
        strokeWidth = 2f
        style = Paint.Style.STROKE
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.DKGRAY
        textSize = 32f
        textAlign = Paint.Align.CENTER
    }

    val layerIndices: List<Int> get() = layers.keys.sorted()

    fun loadGcode(file: File) {
        layers.clear()
        var layer = -1
        var lastX = 0f
        var lastY = 0f
        var lastE = 0f
        var eBase = 0f
        var hasPosition = false
        var segmentCount = 0

        file.forEachLine { raw ->
            val line = raw.trim()
            if (line.startsWith(";LAYER:")) {
                layer = line.removePrefix(";LAYER:").trim().toIntOrNull() ?: -1
                hasPosition = false
                return@forEachLine
            }
            if (layer < 0 || segmentCount >= MAX_SEGMENTS) return@forEachLine
            if (line.startsWith("G92")) {
                if (line.contains("E")) eBase = lastE
                return@forEachLine
            }
            if (!line.startsWith("G0 ") && !line.startsWith("G1 ") && line != "G0" && line != "G1") return@forEachLine

            var newX: Float? = null
            var newY: Float? = null
            var newE: Float? = null
            for (token in line.split(Regex("\\s+"))) {
                when {
                    token.startsWith("X") -> token.substring(1).toFloatOrNull()?.let { newX = it }
                    token.startsWith("Y") -> token.substring(1).toFloatOrNull()?.let { newY = it }
                    token.startsWith("E") -> token.substring(1).toFloatOrNull()?.let { newE = it }
                    token == "G92" -> eBase = lastE
                }
            }
            val x = newX ?: lastX
            val y = newY ?: lastY
            if (newE != null) {
                val absoluteE = newE!! + eBase
                val extruding = absoluteE > lastE + 0.00001f
                lastE = absoluteE
                if (extruding && hasPosition) {
                    val list = layers.getOrPut(layer) { ArrayList() }
                    list.add(floatArrayOf(lastX, lastY, x, y))
                    segmentCount++
                }
            }
            lastX = x
            lastY = y
            hasPosition = true
        }
        currentLayer = layerIndices.firstOrNull() ?: 0
        invalidate()
    }

    fun showLayer(layer: Int) {
        currentLayer = layer
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val segments = layers[currentLayer]
        if (segments.isNullOrEmpty()) {
            canvas.drawText(context.getString(R.string.no_layer_data), width / 2f, height / 2f, hintPaint)
            return
        }
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (s in segments) {
            minX = min(minX, min(s[0], s[2]))
            minY = min(minY, min(s[1], s[3]))
            maxX = max(maxX, max(s[0], s[2]))
            maxY = max(maxY, max(s[1], s[3]))
        }
        val span = max(maxX - minX, maxY - minY).coerceAtLeast(1f)
        val scale = min(width, height) * 0.86f / span
        val offsetX = (width - (maxX - minX) * scale) / 2f - minX * scale
        val offsetY = (height - (maxY - minY) * scale) / 2f + maxY * scale

        for (s in segments) {
            canvas.drawLine(
                s[0] * scale + offsetX, s[1] * -scale + offsetY,
                s[2] * scale + offsetX, s[3] * -scale + offsetY,
                paint
            )
        }
    }

    private companion object {
        const val MAX_SEGMENTS = 120_000
    }
}
