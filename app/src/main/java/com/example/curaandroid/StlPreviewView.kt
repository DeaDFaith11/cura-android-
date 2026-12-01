package com.example.curaandroid

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

class StlPreviewView(context: Context) : View(context) {
    /** When false, touches pass through to the scroll view instead of rotating the model. */
    var rotationEnabled = true
    var moveMode = false
    var offsetX = 0f
    var offsetY = 0f
    var offsetZ = 0f
    var modelAngle = 0f
    var bedWidth = 220f
    var bedDepth = 220f
    var bedHeight = 250f

    private var activeAxis = -1
    private val arrowX = FloatArray(2)
    private val arrowY = FloatArray(2)
    private val arrowZ = FloatArray(2)
    private val gizmoCenter = FloatArray(2)

    private var mesh: MeshPreview? = null
    private var supportData: GcodePreviewData? = null
    private var yaw = 0.7f
    private var pitch = 0.55f
    private var zoom = 1f
    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            zoom = (zoom * detector.scaleFactor).coerceIn(0.4f, 4f)
            invalidate()
            return true
        }
    })
    private var lastX = 0f
    private var lastY = 0f

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.6f
        color = Color.argb(90, 20, 40, 60)
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.6f
        color = Color.argb(120, 170, 190, 200)
    }
    private val platePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(45, 190, 215, 230)
    }
    private val plateEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
        color = Color.rgb(120, 165, 200)
    }
    private val plateLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(90, 120, 145)
        textSize = 22f
        textAlign = Paint.Align.CENTER
    }
    private val supportPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.9f
        alpha = 200
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.DKGRAY
        textSize = 36f
        textAlign = Paint.Align.CENTER
    }

    fun setMesh(preview: MeshPreview?) {
        mesh = preview
        invalidate()
    }

    /** Support/brim toolpaths from the sliced G-code, drawn on the bed with the model. */
    fun setSupportOverlay(data: GcodePreviewData?) {
        supportData = data
        invalidate()
    }

    fun resetView() {
        yaw = 0.7f
        pitch = 0.55f
        zoom = 1f
        modelAngle = 0f
        offsetX = 0f
        offsetY = 0f
        offsetZ = 0f
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!rotationEnabled) return false
        scaleDetector.onTouchEvent(event)
        if (scaleDetector.isInProgress) return true
        parent?.requestDisallowInterceptTouchEvent(true)
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.x
                lastY = event.y
                activeAxis = -1
                if (moveMode) {
                    var best = 90f
                    listOf(0 to arrowX, 1 to arrowY, 2 to arrowZ).forEach { (axis, point) ->
                        val dist = kotlin.math.hypot(event.x - point[0], event.y - point[1])
                        if (dist < best) { best = dist; activeAxis = axis }
                    }
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - lastX
                val dy = event.y - lastY
                if (moveMode && activeAxis >= 0) {
                    val arrow = when (activeAxis) { 0 -> arrowX; 1 -> arrowY; else -> arrowZ }
                    val vx = arrow[0] - gizmoCenter[0]
                    val vy = arrow[1] - gizmoCenter[1]
                    val length = kotlin.math.hypot(vx, vy).coerceAtLeast(1f)
                    val amount = (dx * vx + dy * vy) / length * 0.6f
                    when (activeAxis) {
                        0 -> offsetX = (offsetX + amount).coerceIn(-bedWidth / 2f, bedWidth / 2f)
                        1 -> offsetY = (offsetY + amount).coerceIn(-bedDepth / 2f, bedDepth / 2f)
                        else -> offsetZ = (offsetZ + amount).coerceIn(0f, bedHeight)
                    }
                } else if (!moveMode) {
                    // Orbit the camera: the model and the build plate move together.
                    yaw += dx * 0.01f
                    pitch = (pitch - dy * 0.01f).coerceIn(0.05f, 1.2f)
                }
                lastX = event.x
                lastY = event.y
                invalidate()
                return true
            }
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val model = mesh
        if (model == null) {
            canvas.drawText(context.getString(R.string.model_not_loaded), width / 2f, height / 2f, hintPaint)
            return
        }

        val cx = (model.min[0] + model.max[0]) / 2f
        val cy = (model.min[1] + model.max[1]) / 2f
        val cz = (model.min[2] + model.max[2]) / 2f
        val extent = max(max(bedWidth, bedDepth), bedHeight).coerceAtLeast(1f)
        val scale = min(width, height) * 0.62f / (extent / 2f) * zoom
        val centerX = width / 2f
        val centerY = height / 2f
        val cosY = cos(yaw)
        val sinY = sin(yaw)
        val cosP = cos(pitch)
        val sinP = sin(pitch)

        // Mesh vertices are already centered on the origin; grid coordinates are
        // world coordinates on the build plate, so both share this projection.
        fun project(x: Float, y: Float, z: Float): FloatArray {
            val rx = x * cosY - y * sinY
            val depth = x * sinY + y * cosY
            val az = z - cz
            val sy = -az * cosP - depth * sinP
            return floatArrayOf(rx * scale + centerX, sy * scale + centerY)
        }

        // Build plate sized from the printer settings, centered on the origin.
        val steps = 10
        val halfW = bedWidth / 2f
        val halfD = bedDepth / 2f
        val pA = project(-halfW, -halfD, model.min[2])
        val pB = project(halfW, -halfD, model.min[2])
        val pC = project(halfW, halfD, model.min[2])
        val pD = project(-halfW, halfD, model.min[2])
        val plate = android.graphics.Path()
        plate.moveTo(pA[0], pA[1]); plate.lineTo(pB[0], pB[1])
        plate.lineTo(pC[0], pC[1]); plate.lineTo(pD[0], pD[1]); plate.close()
        canvas.drawPath(plate, platePaint)
        canvas.drawPath(plate, plateEdgePaint)
        canvas.drawText(
            "${bedWidth.toInt()} × ${bedDepth.toInt()} mm", width / 2f,
            maxOf(pA[1], pB[1], pC[1], pD[1]) + 34f, plateLabelPaint
        )
        for (i in 0..steps) {
            val gx = -halfW + bedWidth * i / steps
            val gy = -halfD + bedDepth * i / steps
            val a = project(gx, -halfD, model.min[2])
            val b = project(gx, halfD, model.min[2])
            canvas.drawLine(a[0], a[1], b[0], b[1], gridPaint)
            val c = project(-halfW, gy, model.min[2])
            val d = project(halfW, gy, model.min[2])
            canvas.drawLine(c[0], c[1], d[0], d[1], gridPaint)
        }
        val origin = project(-halfW, -halfD, model.min[2])
        val axisX = project(-halfW + bedWidth * 0.25f, -halfD, model.min[2])
        val axisY = project(-halfW, -halfD + bedDepth * 0.25f, model.min[2])
        val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 2f; color = Color.rgb(220, 60, 60) }
        canvas.drawLine(origin[0], origin[1], axisX[0], axisX[1], axisPaint)
        axisPaint.color = Color.rgb(60, 170, 80)
        canvas.drawLine(origin[0], origin[1], axisY[0], axisY[1], axisPaint)

        if (moveMode) {
            val baseZ = model.min[2] + offsetZ
            val center = project(offsetX, offsetY, baseZ)
            gizmoCenter[0] = center[0]
            gizmoCenter[1] = center[1]
            val tipX = project(offsetX + bedWidth * 0.22f, offsetY, baseZ)
            val tipY = project(offsetX, offsetY + bedDepth * 0.22f, baseZ)
            val tipZ = project(offsetX, offsetY, baseZ + bedHeight * 0.22f)
            fun arrow(tip: FloatArray, color: Int, store: FloatArray) {
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    this.color = color
                    strokeWidth = 3f
                    style = Paint.Style.STROKE
                }
                canvas.drawLine(center[0], center[1], tip[0], tip[1], paint)
                canvas.drawCircle(tip[0], tip[1], 10f, paint)
                store[0] = tip[0]; store[1] = tip[1]
            }
            arrow(tipX, Color.rgb(220, 60, 60), arrowX)
            arrow(tipY, Color.rgb(60, 170, 80), arrowY)
            arrow(tipZ, Color.rgb(60, 120, 230), arrowZ)
        }

        val data = model.triangles
        val faces = ArrayList<Face>(data.size / 9)
        val cosA = cos(modelAngle)
        val sinA = sin(modelAngle)
        var i = 0
        while (i < data.size) {
            val rx0 = (data[i] - cx) * cosA - (data[i + 1] - cy) * sinA + offsetX
            val ry0 = (data[i] - cx) * sinA + (data[i + 1] - cy) * cosA + offsetY
            val rz0 = data[i + 2] - cz + offsetZ
            val rx1 = (data[i + 3] - cx) * cosA - (data[i + 4] - cy) * sinA + offsetX
            val ry1 = (data[i + 3] - cx) * sinA + (data[i + 4] - cy) * cosA + offsetY
            val rz1 = data[i + 5] - cz + offsetZ
            val rx2 = (data[i + 6] - cx) * cosA - (data[i + 7] - cy) * sinA + offsetX
            val ry2 = (data[i + 6] - cx) * sinA + (data[i + 7] - cy) * cosA + offsetY
            val rz2 = data[i + 8] - cz + offsetZ
            i += 9
            val x0 = rx0; val y0 = ry0; val z0 = rz0
            val x1 = rx1; val y1 = ry1; val z1 = rz1
            val x2 = rx2; val y2 = ry2; val z2 = rz2

            val ax = x0 * cosY - y0 * sinY
            val ad = x0 * sinY + y0 * cosY
            val ay = -z0 * cosP - ad * sinP
            val depth0 = ad * cosP - z0 * sinP

            val bx = x1 * cosY - y1 * sinY
            val bd = x1 * sinY + y1 * cosY
            val by = -z1 * cosP - bd * sinP
            val depth1 = bd * cosP - z1 * sinP

            val dx = x2 * cosY - y2 * sinY
            val dd = x2 * sinY + y2 * cosY
            val dy = -z2 * cosP - dd * sinP
            val depth2 = dd * cosP - z2 * sinP

            val ux = bx - ax
            val uy = by - ay
            val uz = bd - ad
            val vx = dx - ax
            val vy = dy - ay
            val vz = dd - ad
            val nx = uy * vz - uz * vy
            val ny = uz * vx - ux * vz
            val nz = ux * vy - uy * vx
            val length = kotlin.math.sqrt((nx * nx + ny * ny + nz * nz).toDouble()).toFloat().coerceAtLeast(1f)
            faces.add(
                Face(
                    floatArrayOf(ax * scale + centerX, ay * scale + centerY, bx * scale + centerX, by * scale + centerY, dx * scale + centerX, dy * scale + centerY),
                    (depth0 + depth1 + depth2) / 3f,
                    kotlin.math.abs(nz / length)
                )
            )
        }
        // Far faces first, near faces last (simple painter's algorithm).
        faces.sortByDescending { it.depth }

        for (face in faces) {
            val path = Path()
            val p = face.points
            path.moveTo(p[0], p[1])
            path.lineTo(p[2], p[3])
            path.lineTo(p[4], p[5])
            path.close()
            val shade = (150 + face.light * 105).toInt().coerceIn(0, 255)
            fillPaint.color = Color.rgb(
                shade,
                (shade * 0.80f).toInt().coerceIn(0, 255),
                (shade * 0.35f).toInt().coerceIn(0, 255)
            )
            canvas.drawPath(path, fillPaint)
            canvas.drawPath(path, strokePaint)
        }

        val supports = supportData
        if (supports != null && supports.coords.isNotEmpty()) {
            // G-code coordinates are in machine space; map them onto the model's bed box.
            val gcx = (supports.minX + supports.maxX) / 2f
            val gcy = (supports.minY + supports.maxY) / 2f
            val sx = (model.max[0] - model.min[0]).coerceAtLeast(1f) /
                    (supports.maxX - supports.minX).coerceAtLeast(1f)
            val sy = (model.max[1] - model.min[1]).coerceAtLeast(1f) /
                    (supports.maxY - supports.minY).coerceAtLeast(1f)
            val sz = (model.max[2] - model.min[2]).coerceAtLeast(1f) /
                    (supports.maxZ - supports.minZ).coerceAtLeast(1f)
            var previousColor = -1
            var drawn = 0
            for (i in supports.colors.indices) {
                val color = supports.colors[i]
                if (color != PreviewColors.SUPPORT && color != PreviewColors.SKIRT) continue
                // Thin out the very dense support lattice so it reads as a wireframe.
                if (color == PreviewColors.SUPPORT && drawn++ % 8 != 0) continue
                if (previousColor != color) {
                    supportPaint.color = color
                    previousColor = color
                }
                val o = i * 6
                val ax = (supports.coords[o] - gcx) * sx + offsetX
                val ay = (supports.coords[o + 1] - gcy) * sy + offsetY
                val az = model.min[2] + (supports.coords[o + 2] - supports.minZ) * sz + offsetZ
                val bx = (supports.coords[o + 3] - gcx) * sx + offsetX
                val by = (supports.coords[o + 4] - gcy) * sy + offsetY
                val bz = model.min[2] + (supports.coords[o + 5] - supports.minZ) * sz + offsetZ
                val a = project(ax, ay, az)
                val b = project(bx, by, bz)
                canvas.drawLine(a[0], a[1], b[0], b[1], supportPaint)
            }
        }
    }

    private data class Face(val points: FloatArray, val depth: Float, val light: Float)
}
