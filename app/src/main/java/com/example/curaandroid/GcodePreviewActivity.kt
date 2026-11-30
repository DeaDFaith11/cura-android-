package com.example.curaandroid

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import java.io.File
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

data class GcodePreviewData(
    val coords: FloatArray,
    val colors: IntArray,
    val zs: FloatArray,
    val layers: Int,
    val minX: Float, val maxX: Float,
    val minY: Float, val maxY: Float,
    val minZ: Float, val maxZ: Float
)

/** Colors close to the desktop Cura layer/simulation view. */
object PreviewColors {
    val WALL = Color.rgb(76, 190, 110)     // green wireframe
    val INFILL = Color.rgb(180, 220, 90)   // light green infill
    val SUPPORT = Color.rgb(235, 60, 55)   // red supports
    val SKIRT = Color.rgb(60, 160, 100)    // green skirt
    val SKIN = Color.rgb(230, 210, 50)     // yellow skins
}

object GcodeParser {
    private const val MAX_SEGMENTS = 120_000

    fun parse(file: File): GcodePreviewData {
        val coords = FloatArray(MAX_SEGMENTS * 6)
        val colors = IntArray(MAX_SEGMENTS)
        val zs = FloatArray(MAX_SEGMENTS)
        var count = 0
        var processed = 0
        var layers = 0
        var z = 0f
        var lastX = 0f
        var lastY = 0f
        var lastE = 0f
        var eBase = 0f
        var hasPosition = false
        var color = PreviewColors.WALL

        var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE
        var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        var minZ = Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE

        file.useLines { lines ->
            for (raw in lines) {
                val line = raw.trim()
                if (line.startsWith(";LAYER:")) {
                    layers++
                    continue
                }
                if (line.startsWith(";TYPE:")) {
                    color = colorFor(line.removePrefix(";TYPE:").trim().uppercase())
                    continue
                }
                if (line.startsWith("G92")) {
                    if (line.contains('E')) eBase = lastE
                    continue
                }
                if (count >= MAX_SEGMENTS) break
                if (!line.startsWith("G0 ") && !line.startsWith("G1 ") &&
                    line != "G0" && line != "G1") continue

                var newX: Float? = null
                var newY: Float? = null
                var newZ: Float? = null
                var newE: Float? = null
                for (token in line.split(Regex("\\s+"))) {
                    when {
                        token.startsWith("X") -> token.substring(1).toFloatOrNull()?.let { newX = it }
                        token.startsWith("Y") -> token.substring(1).toFloatOrNull()?.let { newY = it }
                        token.startsWith("Z") -> token.substring(1).toFloatOrNull()?.let { newZ = it }
                        token.startsWith("E") -> token.substring(1).toFloatOrNull()?.let { newE = it }
                    }
                }
                val x = newX ?: lastX
                val y = newY ?: lastY
                if (newZ != null) z = newZ!!
                if (newE != null) {
                    val absoluteE = newE!! + eBase
                    val extruding = absoluteE > lastE + 0.00001f
                    lastE = absoluteE
                    if (extruding && hasPosition) {
                        // Wireframe: only perimeters, supports and skirt are drawn.
                        val keep = color == PreviewColors.WALL ||
                                color == PreviewColors.SUPPORT ||
                                color == PreviewColors.SKIRT
                        processed++
                        if (keep) {
                            val offset = count * 6
                            coords[offset] = lastX; coords[offset + 1] = lastY; coords[offset + 2] = z
                            coords[offset + 3] = x; coords[offset + 4] = y; coords[offset + 5] = z
                            colors[count] = color
                            zs[count] = z
                            count++
                            minX = min(minX, min(lastX, x)); maxX = max(maxX, max(lastX, x))
                            minY = min(minY, min(lastY, y)); maxY = max(maxY, max(lastY, y))
                            minZ = min(minZ, z); maxZ = max(maxZ, z)
                        }
                    }
                }
                lastX = x
                lastY = y
                hasPosition = true
            }
        }
        if (count == 0) {
            minX = 0f; maxX = 1f; minY = 0f; maxY = 1f; minZ = 0f; maxZ = 1f
        }
        return GcodePreviewData(
            coords.copyOf(count * 6), colors.copyOf(count), zs.copyOf(count), layers,
            minX, maxX, minY, maxY, minZ, maxZ
        )
    }

    private fun colorFor(type: String): Int = when {
        type.contains("WALL") -> PreviewColors.WALL
        type.contains("SUPPORT") -> PreviewColors.SUPPORT
        type.contains("SKIRT") || type.contains("BRIM") -> PreviewColors.SKIRT
        type.contains("TOP") || type.contains("BOTTOM") || type.contains("SKIN") -> PreviewColors.SKIN
        else -> PreviewColors.INFILL
    }
}

/** Desktop-Cura-like layer view: colored toolpaths, bed grid and a layer slider. */
class GcodePreviewView(context: Context) : View(context) {
    private var data: GcodePreviewData? = null
    private var order = IntArray(0)
    private var currentLayer = Int.MAX_VALUE
    private var yaw = 0.7f
    private var pitch = 0.6f
    private var zoom = 1f
    private var lastX = 0f
    private var lastY = 0f

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            zoom = (zoom * detector.scaleFactor).coerceIn(0.4f, 4f)
            invalidate()
            return true
        }
    })

    private val pathPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.0f
        alpha = 255
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.6f
        color = Color.rgb(190, 200, 210)
        alpha = 130
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.DKGRAY
        textSize = 36f
        textAlign = Paint.Align.CENTER
    }

    fun setData(value: GcodePreviewData) {
        data = value
        order = value.colors.indices.sortedWith(
            compareBy<Int> { value.zs[it] }.thenBy { value.colors[it] }
        ).toIntArray()
        currentLayer = value.layers
        invalidate()
    }

    fun setLayer(layer: Int) {
        currentLayer = layer
        invalidate()
    }

    fun rotate(dYaw: Float, dPitch: Float) {
        yaw += dYaw
        pitch = (pitch + dPitch).coerceIn(0.05f, 1.2f)
        invalidate()
    }

    fun zoomBy(factor: Float) {
        zoom = (zoom * factor).coerceIn(0.4f, 4f)
        invalidate()
    }

    fun resetView() {
        yaw = 0.7f
        pitch = 0.6f
        zoom = 1f
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        if (scaleDetector.isInProgress) return true
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.x; lastY = event.y
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                rotate((event.x - lastX) * 0.012f, -(event.y - lastY) * 0.012f)
                lastX = event.x; lastY = event.y
                return true
            }
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val model = data
        if (model == null || model.coords.isEmpty()) {
            canvas.drawText(context.getString(R.string.preview_loading), width / 2f, height / 2f, hintPaint)
            return
        }
        val cx = (model.minX + model.maxX) / 2f
        val cy = (model.minY + model.maxY) / 2f
        val span = max(model.maxX - model.minX, model.maxY - model.minY).coerceAtLeast(1f)
        val scale = min(width, height) * 0.48f / (span / 2f) * zoom
        val cosY = cos(yaw); val sinY = sin(yaw)
        val cosP = cos(pitch); val sinP = sin(pitch)

        fun project(x: Float, y: Float, z: Float): Pair<Float, Float> {
            val ax = x - cx
            val ay = y - cy
            val rx = ax * cosY - ay * sinY
            val depth = ax * sinY + ay * cosY
            val sy = -(z - model.minZ) * cosP - depth * sinP
            return width / 2f + rx * scale to height * 0.62f + sy * scale
        }

        // Bed grid at z = minZ.
        val steps = 10
        for (i in 0..steps) {
            val gx = model.minX + (model.maxX - model.minX) * i / steps
            val gy = model.minY + (model.maxY - model.minY) * i / steps
            val a = project(gx, model.minY, model.minZ)
            val b = project(gx, model.maxY, model.minZ)
            canvas.drawLine(a.first, a.second, b.first, b.second, gridPaint)
            val c = project(model.minX, gy, model.minZ)
            val d = project(model.maxX, gy, model.minZ)
            canvas.drawLine(c.first, c.second, d.first, d.second, gridPaint)
        }

        val zSpan = (model.maxZ - model.minZ).coerceAtLeast(0.01f)
        val zLimit = if (currentLayer >= model.layers) model.maxZ + 1f
        else model.minZ + zSpan * (currentLayer.toFloat() / model.layers.coerceAtLeast(1))

        var previousColor = -1
        for (index in order) {
            if (model.zs[index] > zLimit) continue
            val offset = index * 6
            val a = project(model.coords[offset], model.coords[offset + 1], model.coords[offset + 2])
            val b = project(model.coords[offset + 3], model.coords[offset + 4], model.coords[offset + 5])
            if (previousColor != model.colors[index]) {
                pathPaint.color = model.colors[index]
                previousColor = model.colors[index]
            }
            canvas.drawLine(a.first, a.second, b.first, b.second, pathPaint)
        }

    }
}

class GcodePreviewActivity : Activity() {
    private lateinit var info: TextView
    private lateinit var view: GcodePreviewView
    private lateinit var layerSeek: SeekBar

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.preview_title)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        info = TextView(this).apply {
            text = getString(R.string.preview_loading)
            setPadding(24, 24, 24, 12)
        }
        root.addView(info)

        view = GcodePreviewView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            setBackgroundColor(Color.rgb(252, 252, 253))
        }
        root.addView(view)

        layerSeek = SeekBar(this).apply { max = 0 }
        layerSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                view.setLayer(progress + 1)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        root.addView(layerSeek)

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(16, 8, 16, 8)
        }
        fun control(label: String, action: () -> Unit) {
            controls.addView(Button(this@GcodePreviewActivity).apply {
                text = label
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { action() }
            })
        }
        control("↺") { view.rotate(-0.25f, 0f) }
        control("↻") { view.rotate(0.25f, 0f) }
        control("↑") { view.rotate(0f, -0.15f) }
        control("↓") { view.rotate(0f, 0.15f) }
        control("+") { view.zoomBy(1.2f) }
        control("−") { view.zoomBy(1 / 1.2f) }
        control(getString(R.string.reset_view)) { view.resetView() }
        root.addView(controls)

        val legend = TextView(this).apply {
            text = getString(R.string.preview_legend)
            textSize = 12f
            setPadding(24, 12, 24, 12)
        }
        root.addView(legend)

        val back = Button(this).apply { text = getString(R.string.cancel) }
        back.setOnClickListener { finish() }
        root.addView(back)
        setContentView(root)

        val gcodePath = intent.getStringExtra("path")
        if (gcodePath == null) {
            info.text = getString(R.string.need_slice)
            return
        }
        Thread {
            val gcode = GcodeParser.parse(File(gcodePath))
            runOnUiThread {
                view.setData(gcode)
                layerSeek.max = (gcode.layers - 1).coerceAtLeast(0)
                layerSeek.progress = layerSeek.max
                val supports = gcode.colors.count { it == PreviewColors.SUPPORT }
                val skirt = gcode.colors.count { it == PreviewColors.SKIRT }
                val counts = getString(R.string.preview_counts, gcode.layers, gcode.colors.size, supports, skirt)
                info.text = if (supports == 0) {
                    "$counts\n${getString(R.string.preview_no_supports)}"
                } else counts
            }
        }.start()
    }
}
