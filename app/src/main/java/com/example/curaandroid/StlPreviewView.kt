package com.example.curaandroid

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.view.View
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

class StlPreviewView(context: Context) : View(context) {
    /** When false, touches pass through to the scroll view instead of rotating the model. */
    var rotationEnabled = false

    private var mesh: MeshPreview? = null
    private var yaw = 0.7f
    private var pitch = -0.45f
    private var lastX = 0f
    private var lastY = 0f

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.6f
        color = Color.argb(90, 20, 40, 60)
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

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!rotationEnabled) return false
        parent?.requestDisallowInterceptTouchEvent(true)
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.x
                lastY = event.y
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                yaw += (event.x - lastX) * 0.01f
                pitch = (pitch - (event.y - lastY) * 0.01f).coerceIn(-1.5f, 1.5f)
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
        val extent = max(
            model.max[0] - model.min[0],
            max(model.max[1] - model.min[1], model.max[2] - model.min[2])
        ).coerceAtLeast(1f)
        val scale = min(width, height) * 0.40f / (extent / 2f)
        val centerX = width / 2f
        val centerY = height / 2f
        val cosY = cos(yaw)
        val sinY = sin(yaw)
        val cosP = cos(pitch)
        val sinP = sin(pitch)

        val data = model.triangles
        val faces = ArrayList<Face>(data.size / 9)
        var i = 0
        while (i < data.size) {
            val x0 = data[i] - cx
            val y0 = data[i + 1] - cy
            val z0 = data[i + 2] - cz
            val x1 = data[i + 3] - cx
            val y1 = data[i + 4] - cy
            val z1 = data[i + 5] - cz
            val x2 = data[i + 6] - cx
            val y2 = data[i + 7] - cy
            val z2 = data[i + 8] - cz
            i += 9

            val ax = x0 * cosY + z0 * sinY
            val az = -x0 * sinY + z0 * cosY
            val ay = y0 * cosP - az * sinP
            val depth0 = y0 * sinP + az * cosP

            val bx = x1 * cosY + z1 * sinY
            val bz = -x1 * sinY + z1 * cosY
            val by = y1 * cosP - bz * sinP
            val depth1 = y1 * sinP + bz * cosP

            val dx = x2 * cosY + z2 * sinY
            val dz = -x2 * sinY + z2 * cosY
            val dy = y2 * cosP - dz * sinP
            val depth2 = y2 * sinP + dz * cosP

            val ux = bx - ax
            val uy = by - ay
            val uz = bz - az
            val vx = dx - ax
            val vy = dy - ay
            val vz = dz - az
            val nx = uy * vz - uz * vy
            val ny = uz * vx - ux * vz
            val nz = ux * vy - uy * vx
            val length = kotlin.math.sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1f)
            faces.add(
                Face(
                    floatArrayOf(ax * scale + centerX, ay * scale + centerY, bx * scale + centerX, by * scale + centerY, dx * scale + centerX, dy * scale + centerY),
                    (depth0 + depth1 + depth2) / 3f,
                    kotlin.math.abs(nz / length)
                )
            )
        }
        faces.sortBy { it.depth }

        for (face in faces) {
            val path = Path()
            val p = face.points
            path.moveTo(p[0], p[1])
            path.lineTo(p[2], p[3])
            path.lineTo(p[4], p[5])
            path.close()
            val shade = (110 + face.light * 130).toInt().coerceIn(0, 255)
            fillPaint.color = Color.rgb((shade * 0.75f).toInt(), shade, (shade * 0.92f).toInt())
            canvas.drawPath(path, fillPaint)
            canvas.drawPath(path, strokePaint)
        }
    }

    private data class Face(val points: FloatArray, val depth: Float, val light: Float)
}
