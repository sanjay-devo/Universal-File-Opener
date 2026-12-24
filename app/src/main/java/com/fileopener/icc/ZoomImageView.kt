package com.fileopener.icc

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.appcompat.widget.AppCompatImageView
import kotlin.math.min

/** Image view with pinch zoom, pan, double-tap, rotation and fit-to-screen. */
class ZoomImageView @JvmOverloads constructor(c: Context, a: AttributeSet? = null) : AppCompatImageView(c, a) {
    private val base = Matrix()
    private val user = Matrix()
    private val draw = Matrix()
    private var zoom = 1f
    var rotationDeg = 0; private set
    var onSwipe: ((Int) -> Unit)? = null
    /** Whether there is a page in that direction (+1 next, -1 previous); the page follows the finger. */
    var canSwipe: ((Int) -> Boolean)? = null
    private var dragging = false
    private var dragX = 0f
    private var flung = false
    /** Tap and long-press in bitmap coordinates (PDF links and text selection). Return true if handled. */
    var onTapAt: ((Float, Float) -> Boolean)? = null
    var onLongPressAt: ((Float, Float) -> Unit)? = null
    /** Selected text, drawn in the selection colour (bitmap coordinates). */
    var selection: List<RectF> = emptyList()
        set(v) { field = v; invalidate() }
    private val selPaint = Paint().apply { color = 0x553D8BFD; style = Paint.Style.FILL }

    /** Maps a touch point on the view to bitmap coordinates. */
    fun toBitmap(x: Float, y: Float): FloatArray {
        val inv = Matrix(); imageMatrix.invert(inv)
        val pt = floatArrayOf(x, y); inv.mapPoints(pt); return pt
    }

    /** Screen rect of a bitmap-space rect (for placing the copy menu). */
    fun toScreen(r: RectF): RectF { val o = RectF(r); imageMatrix.mapRect(o); return o }
    var highlights: List<RectF> = emptyList()
        set(v) { field = v; invalidate() }
    private val hlPaint = Paint().apply { color = 0x66F8CB46; style = Paint.Style.FILL }
    private val hlStroke = Paint().apply { color = 0xFFD9A31A.toInt(); style = Paint.Style.STROKE; strokeWidth = 3f }

    init { scaleType = ScaleType.MATRIX }

    private val scaler = ScaleGestureDetector(c, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            val nz = (zoom * d.scaleFactor).coerceIn(1f, 8f)
            val f = nz / zoom
            zoom = nz
            user.postScale(f, f, d.focusX, d.focusY)
            clamp(); apply(); return true
        }
    })

    private val gestures = GestureDetector(c, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (zoom <= 1.01f) {
                if (onSwipe == null || e1 == null) return false
                val tx = e2.x - e1.x
                if (!dragging && kotlin.math.abs(tx) > 12 * resources.displayMetrics.density && kotlin.math.abs(tx) > kotlin.math.abs(e2.y - e1.y)) dragging = true
                if (dragging) {
                    val dir = if (tx < 0) 1 else -1
                    // Resist at the first/last page.
                    dragX = if (canSwipe?.invoke(dir) == false) tx / 4f else tx
                    animate().cancel(); translationX = dragX
                    alpha = 1f - (kotlin.math.abs(dragX) / width.coerceAtLeast(1)) * 0.35f
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                return dragging
            }
            user.postTranslate(-dx, -dy); clamp(); apply(); return true
        }
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            val p = toBitmap(e.x, e.y)
            return onTapAt?.invoke(p[0], p[1]) ?: false
        }
        override fun onLongPress(e: MotionEvent) {
            val p = toBitmap(e.x, e.y)
            onLongPressAt?.invoke(p[0], p[1])
        }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (zoom > 1.01f) fit() else { zoom = 2.5f; user.postScale(2.5f, 2.5f, e.x, e.y); clamp(); apply() }
            return true
        }
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (zoom > 1.01f || e1 == null) return false
            val dx = e2.x - e1.x
            if (kotlin.math.abs(dx) > width / 8f && kotlin.math.abs(vx) > kotlin.math.abs(vy) && kotlin.math.abs(vx) > 600) {
                val dir = if (dx < 0) 1 else -1
                if (canSwipe?.invoke(dir) != false) { flung = true; finishDrag(dir); return true }
            }
            return false
        }
    })

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        scaler.onTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_DOWN) { flung = false; dragging = false; dragX = 0f }
        gestures.onTouchEvent(e)
        if ((e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) && dragging && !flung) {
            val dir = if (dragX < 0) 1 else -1
            if (kotlin.math.abs(dragX) > width / 4f && canSwipe?.invoke(dir) != false && e.actionMasked == MotionEvent.ACTION_UP) finishDrag(dir)
            else animate().translationX(0f).alpha(1f).setDuration(160).setInterpolator(android.view.animation.DecelerateInterpolator()).start()
            dragging = false
        }
        if (zoom > 1.01f) parent?.requestDisallowInterceptTouchEvent(true)
        return true
    }

    /** Slides the current page out, then the next one comes in (ViewerActivity animates the new page in). */
    private fun finishDrag(dir: Int) {
        dragging = false
        animate().cancel()
        animate().translationX(-dir * width.toFloat()).alpha(0.3f).setDuration(110)
            .setInterpolator(android.view.animation.AccelerateInterpolator())
            .withEndAction { onSwipe?.invoke(dir) }.start()
    }

    override fun setImageDrawable(d: Drawable?) {
        super.setImageDrawable(d)
        if (width > 0) fit() else post { fit() }
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh); fit()
    }

    fun rotate() { rotationDeg = (rotationDeg + 90) % 360; fit() }

    fun fit() {
        val d = drawable ?: return
        val dw = d.intrinsicWidth.toFloat(); val dh = d.intrinsicHeight.toFloat()
        if (dw <= 0 || dh <= 0 || width == 0 || height == 0) return
        val rot = rotationDeg % 180 != 0
        val bw = if (rot) dh else dw; val bh = if (rot) dw else dh
        val vw = (width - paddingLeft - paddingRight).toFloat(); val vh = (height - paddingTop - paddingBottom).toFloat()
        val s = min(vw / bw, vh / bh)
        base.reset()
        base.postTranslate(-dw / 2, -dh / 2)
        base.postRotate(rotationDeg.toFloat())
        base.postScale(s, s)
        base.postTranslate(paddingLeft + vw / 2, paddingTop + vh / 2)
        user.reset(); zoom = 1f
        apply()
    }

    private fun clamp() {
        val d = drawable ?: return
        val r = RectF(0f, 0f, d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat())
        draw.set(base); draw.postConcat(user); draw.mapRect(r)
        var dx = 0f; var dy = 0f
        val w = width.toFloat(); val h = height.toFloat()
        dx = if (r.width() <= w) w / 2 - r.centerX() else if (r.left > 0) -r.left else if (r.right < w) w - r.right else 0f
        dy = if (r.height() <= h) h / 2 - r.centerY() else if (r.top > 0) -r.top else if (r.bottom < h) h - r.bottom else 0f
        user.postTranslate(dx, dy)
    }

    private fun apply() {
        draw.set(base); draw.postConcat(user)
        imageMatrix = draw
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (highlights.isEmpty() && selection.isEmpty()) return
        canvas.save()
        canvas.concat(imageMatrix)
        selection.forEach { canvas.drawRect(it, selPaint) }
        highlights.forEach { canvas.drawRect(it, hlPaint); canvas.drawRect(it, hlStroke) }
        canvas.restore()
    }

    val isZoomed get() = zoom > 1.01f
}
