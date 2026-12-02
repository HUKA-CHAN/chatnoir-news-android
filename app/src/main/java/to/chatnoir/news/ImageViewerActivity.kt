package to.chatnoir.news

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.os.Bundle
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * 記事画像の全画面ビューア。黒背景に画像をフィット表示し、
 * ピンチで拡大縮小、ドラッグで移動、ダブルタップでフィット/拡大を切り替える。
 * 閉じ方は Back キー（標準動作）と右上の ✕ ボタン。
 * 画像は ThumbnailLoader 経由（共有のフィルタ付きHTTP＋生バイトのディスクキャッシュ）で、
 * デコードは長辺2048pxまで許す loadImageLarge を使う。
 */
class ImageViewerActivity : AppCompatActivity() {

    private lateinit var zoomView: ZoomView
    private lateinit var progress: ProgressBar

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra(EXTRA_URL).orEmpty()
        if (url.isBlank()) {
            finish()
            return
        }
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        zoomView = ZoomView(this)
        root.addView(
            zoomView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        progress = ProgressBar(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }
        root.addView(progress)
        val closeButton = TextView(this).apply {
            text = "✕"
            setTextColor(Color.WHITE)
            Ui.setTextSize(this, 22f)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END
            )
            setOnClickListener { finish() }
        }
        root.addView(closeButton)
        setContentView(root)

        ThumbnailLoader.loadImageLarge(this, url) { bitmap ->
            if (isFinishing) return@loadImageLarge
            progress.visibility = View.GONE
            if (bitmap == null) {
                finish() // 読み込めなかったらビューアは開かない
            } else {
                zoomView.setBitmap(bitmap)
            }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_URL = "imageUrl"
    }

    /**
     * 行列変換で描く簡易ズームビュー。
     * scale はフィット表示を 1 とする相対倍率、tx/ty は画面中心からのずらし量。
     */
    private class ZoomView(context: Context) : View(context) {

        private var bitmap: Bitmap? = null
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val matrix = Matrix()

        private var scale = 1f
        private var tx = 0f
        private var ty = 0f

        private val scaleDetector = ScaleGestureDetector(
            context,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    zoomBy(detector.scaleFactor, detector.focusX, detector.focusY)
                    return true
                }
            }
        )

        private val gestureDetector = GestureDetector(
            context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onScroll(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    distanceX: Float,
                    distanceY: Float
                ): Boolean {
                    tx -= distanceX
                    ty -= distanceY
                    clampTranslation()
                    invalidate()
                    return true
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    if (scale > 1.05f) {
                        scale = 1f
                        tx = 0f
                        ty = 0f
                    } else {
                        zoomTo(DOUBLE_TAP_SCALE, e.x, e.y)
                    }
                    invalidate()
                    return true
                }
            }
        )

        fun setBitmap(bitmap: Bitmap) {
            this.bitmap = bitmap
            scale = 1f
            tx = 0f
            ty = 0f
            invalidate()
        }

        /** フィット表示の倍率（絶対値）。 */
        private fun fitScale(): Float {
            val bmp = bitmap ?: return 1f
            if (bmp.width == 0 || bmp.height == 0 || width == 0 || height == 0) return 1f
            return minOf(
                width.toFloat() / bmp.width,
                height.toFloat() / bmp.height
            )
        }

        /** focus（画面座標）を中心に、相対倍率を factor 倍する。 */
        private fun zoomBy(factor: Float, focusX: Float, focusY: Float) {
            zoomTo(scale * factor, focusX, focusY)
        }

        private fun zoomTo(newScale: Float, focusX: Float, focusY: Float) {
            val clamped = newScale.coerceIn(1f, MAX_SCALE)
            if (clamped == scale) return
            val ratio = clamped / scale
            // 焦点の下にある画像上の点が動かないよう、ずらし量を補正する
            val cx = width / 2f
            val cy = height / 2f
            tx = focusX - cx - (focusX - cx - tx) * ratio
            ty = focusY - cy - (focusY - cy - ty) * ratio
            scale = clamped
            clampTranslation()
            invalidate()
        }

        /** 画像が画面より小さい方向は中央固定、大きい方向は端が画面内に出ないよう制限する。 */
        private fun clampTranslation() {
            val bmp = bitmap ?: return
            val s = fitScale() * scale
            val maxTx = maxOf(0f, (bmp.width * s - width) / 2f)
            val maxTy = maxOf(0f, (bmp.height * s - height) / 2f)
            tx = tx.coerceIn(-maxTx, maxTx)
            ty = ty.coerceIn(-maxTy, maxTy)
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            clampTranslation()
            invalidate()
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            scaleDetector.onTouchEvent(event)
            gestureDetector.onTouchEvent(event)
            return true
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val bmp = bitmap ?: return
            val s = fitScale() * scale
            matrix.reset()
            matrix.postScale(s, s)
            matrix.postTranslate(
                (width - bmp.width * s) / 2f + tx,
                (height - bmp.height * s) / 2f + ty
            )
            canvas.drawBitmap(bmp, matrix, paint)
        }

        companion object {
            /** フィット表示に対する最大倍率。 */
            private const val MAX_SCALE = 4f

            /** ダブルタップで拡大するときの相対倍率。 */
            private const val DOUBLE_TAP_SCALE = 2.5f
        }
    }
}
