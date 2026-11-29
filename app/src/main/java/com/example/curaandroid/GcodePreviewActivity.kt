package com.example.curaandroid

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.Bundle
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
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

object PreviewColors {
    val OUTER = Color.rgb(33, 150, 243)
    val INNER = Color.rgb(0, 188, 212)
    val INFILL = Color.rgb(255, 152, 0)
    val SUPPORT = Color.rgb(244, 67, 54)
    val SKIRT = Color.rgb(150, 150, 150)
    val SKIN = Color.rgb(76, 175, 80)
}

object GcodeParser {
    private const val MAX_SEGMENTS = 80_000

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
        var color = PreviewColors.OUTER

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
                        val layerKeep = layers % 3 == 0
                        val keep = when (color) {
                            PreviewColors.INFILL -> false
                            PreviewColors.SKIN -> layerKeep && processed % 4 == 0
                            PreviewColors.SKIRT -> layerKeep
                            PreviewColors.SUPPORT -> true
                            else -> layerKeep
                        }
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
        type.contains("WALL-OUTER") -> PreviewColors.OUTER
        type.contains("WALL-INNER") -> PreviewColors.INNER
        type.contains("SUPPORT") -> PreviewColors.SUPPORT
        type.contains("SKIRT") || type.contains("BRIM") -> PreviewColors.SKIRT
        type.contains("FILL") || type.contains("INFILL") -> PreviewColors.INFILL
        type.contains("TOP") || type.contains("BOTTOM") || type.contains("SKIN") -> PreviewColors.SKIN
        else -> PreviewColors.OUTER
    }
}

/** Solid STL-like model with red support/skirt toolpaths from the G-code on top. */
class GcodePreviewView(context: Context) : View(context) {
    private var mesh: MeshPreview? = null
    private var data: GcodePreviewData? = null
    private var overlayIndices = IntArray(0)
    private var yaw = 0.7f
    private var pitch = 0.5f
    private var zoom = 1.15f
    private var lastX = 0f
    private var lastY = 0f

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            zoom = (zoom * detector.scaleFactor).coerceIn(0.4f, 4f)
            invalidate()
            return true
        }
    })

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.7f
        color = Color.argb(90, 20, 40, 60)
    }
    private val overlayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.4f
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.DKGRAY
        textSize = 36f
        textAlign = Paint.Align.CENTER
    }

    fun setMesh(value: MeshPreview?) {
        mesh = value
        invalidate()
    }

    fun setData(value: GcodePreviewData) {
        data = value
        overlayIndices = value.colors.indices.filter {
            value.colors[it] == PreviewColors.SUPPORT || value.colors[it] == PreviewColors.SKIRT
        }.toIntArray()
        invalidate()
    }

    fun overlayCount() = overlayIndices.size

    fun rotate(dYaw: Float, dPitch: Float) {
        yaw += dYaw
        pitch = (pitch + dPitch).coerceIn(-1.2f, 1.2f)
        invalidate()
    }

    fun zoomBy(factor: Float) {
        zoom = (zoom * factor).coerceIn(0.4f, 4f)
        invalidate()
    }

    fun resetView() {
        yaw = 0.7f
        pitch = 0.5f
        zoom = 1.15f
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
        val model = mesh
        val gcode = data
        if (model == null && gcode == null) {
            canvas.drawText(context.getString(R.string.preview_loading), width / 2f, height / 2f, hintPaint)
            return
        }

        val cosY = cos(yaw); val sinY = sin(yaw)
        val cosP = cos(pitch); val sinP = sin(pitch)

        if (model != null && model.triangles.isNotEmpty()) {
            drawMesh(canvas, model, cosY, sinY, cosP, sinP)
        }
        if (gcode != null && gcode.coords.isNotEmpty()) {
            drawOverlay(canvas, gcode, cosY, sinY, cosP, sinP)
        }
    }

    private fun drawMesh(canvas: Canvas, model: MeshPreview, cosY: Float, sinY: Float, cosP: Float, sinP: Float) {
        val cx = (model.min[0] + model.max[0]) / 2f
        val cy = (model.min[1] + model.max[1]) / 2f
        val cz = (model.min[2] + model.max[2]) / 2f
        val extent = max(
            model.max[0] - model.min[0],
            max(model.max[1] - model.min[1], model.max[2] - model.min[2])
        ).coerceAtLeast(1f)
        val scale = min(width, height) * 0.42f / (extent / 2f) * zoom
        val centerX = width / 2f
        val centerY = height / 2f

        val faces = ArrayList<Face>(model.triangleCount)
        val t = model.triangles
        var i = 0
        while (i < t.size) {
            val x0 = t[i] - cx; val y0 = t[i + 1] - cy; val z0 = t[i + 2] - cz
            val x1 = t[i + 3] - cx; val y1 = t[i + 4] - cy; val z1 = t[i + 5] - cz
            val x2 = t[i + 6] - cx; val y2 = t[i + 7] - cy; val z2 = t[i + 8] - cz
            i += 9

            val ax = x0 * cosY + z0 * sinY
            val az = -x0 * sinY + z0 * cosY
            val ay = y0 * cosP - az * sinP
            val d0 = y0 * sinP + az * cosP
            val bx = x1 * cosY + z1 * sinY
            val bz = -x1 * sinY + z1 * cosY
            val by = y1 * cosP - bz * sinP
            val d1 = y1 * sinP + bz * cosP
            val dx = x2 * cosY + z2 * sinY
            val dz = -x2 * sinY + z2 * cosY
            val dy = y2 * cosP - dz * sinP
            val d2 = y2 * sinP + dz * cosP

            val ux = bx - ax; val uy = by - ay; val uz = bz - az
            val vx = dx - ax; val vy = dy - ay; val vz = dz - az
            val nx = uy * vz - uz * vy
            val ny = uz * vx - ux * vz
            val nz = ux * vy - uy * vx
            val length = kotlin.math.sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1f)
            faces.add(
                Face(
                    floatArrayOf(
                        ax * scale + centerX, ay * scale + centerY,
                        bx * scale + centerX, by * scale + centerY,
                        dx * scale + centerX, dy * scale + centerY
                    ),
                    (d0 + d1 + d2) / 3f,
                    kotlin.math.abs(nz / length)
                )
            )
        }
        faces.sortBy { it.depth }
        for (face in faces) {
            val path = Path()
            val p = face.points
            path.moveTo(p[0], p[1]); path.lineTo(p[2], p[3]); path.lineTo(p[4], p[5]); path.close()
            val shade = (110 + face.light * 130).toInt().coerceIn(0, 255)
            fillPaint.color = Color.rgb((shade * 0.75f).toInt(), shade, (shade * 0.92f).toInt())
            canvas.drawPath(path, fillPaint)
            canvas.drawPath(path, edgePaint)
        }
    }

    private fun drawOverlay(canvas: Canvas, gcode: GcodePreviewData, cosY: Float, sinY: Float, cosP: Float, sinP: Float) {
        val cx = (gcode.minX + gcode.maxX) / 2f
        val cy = (gcode.minY + gcode.maxY) / 2f
        val cz = (gcode.minZ + gcode.maxZ) / 2f
        val span = max(
            max(gcode.maxX - gcode.minX, gcode.maxY - gcode.minY),
            (gcode.maxZ - gcode.minZ) * 2f
        ).coerceAtLeast(1f)
        val scale = min(width, height) * 0.42f / (span / 2f) * zoom

        var previousColor = -1
        for (index in overlayIndices) {
            val offset = index * 6
            val ax = gcode.coords[offset] - cx
            val ay = gcode.coords[offset + 1] - cy
            val az = gcode.coords[offset + 2] - cz
            val bx = gcode.coords[offset + 3] - cx
            val by = gcode.coords[offset + 4] - cy
            val bz = gcode.coords[offset + 5] - cz
            val arx = ax * cosY - ay * sinY
            val ary = ax * sinY + ay * cosY
            val brx = bx * cosY - by * sinY
            val bry = bx * sinY + by * cosY
            val asy = az * cosP - ary * sinP
            val bsy = bz * cosP - bry * sinP
            if (previousColor != gcode.colors[index]) {
                overlayPaint.color = gcode.colors[index]
                overlayPaint.alpha = 190
                previousColor = gcode.colors[index]
            }
            canvas.drawLine(
                width / 2f + arx * scale, height / 2f - asy * scale,
                width / 2f + brx * scale, height / 2f - bsy * scale,
                overlayPaint
            )
        }
    }

    private data class Face(val points: FloatArray, val depth: Float, val light: Float)
}

class GcodePreviewActivity : Activity() {
    private lateinit var info: TextView
    private lateinit var view: GcodePreviewView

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
            setBackgroundColor(Color.rgb(250, 250, 252))
        }
        root.addView(view)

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
        val stlPath = intent.getStringExtra("stl_path")
        if (gcodePath == null) {
            info.text = getString(R.string.need_slice)
            return
        }
        Thread {
            val gcode = GcodeParser.parse(File(gcodePath))
            val stl = stlPath?.let { path ->
                val file = File(path)
                if (file.exists()) try { StlParser.parse(file) } catch (_: Exception) { null } else null
            }
            runOnUiThread {
                view.setMesh(stl)
                view.setData(gcode)
                val triangles = stl?.triangleCount ?: 0
                info.text = getString(
                    R.string.preview_stats, gcode.layers,
                    triangles + view.overlayCount()
                )
            }
        }.start()
    }
}
