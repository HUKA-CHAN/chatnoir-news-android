package to.chatnoir.news

import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.util.concurrent.Executors

/** 記事本文を広告なしで読むリーダー画面。本文が取れない場合は元記事への導線を出す。 */
class ReaderActivity : AppCompatActivity() {

    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var progress: ProgressBar
    private lateinit var titleView: TextView
    private lateinit var metaView: TextView
    private lateinit var contentContainer: LinearLayout
    private lateinit var openOriginalButton: Button

    private var articleUrl: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val link = intent.getStringExtra(EXTRA_LINK).orEmpty()
        val fallbackTitle = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        val source = intent.getStringExtra(EXTRA_SOURCE).orEmpty()
        articleUrl = link
        setContentView(buildLayout(fallbackTitle, source))
        loadArticle(link, fallbackTitle)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun buildLayout(fallbackTitle: String, source: String): View {
        titleView = TextView(this).apply {
            text = fallbackTitle
            textSize = 18f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        metaView = TextView(this).apply {
            text = source
            textSize = 13f
            setPadding(0, dp(4), 0, dp(8))
        }
        openOriginalButton = Button(this).apply {
            text = "元の記事を開く"
            setOnClickListener {
                val intent = Intent(this@ReaderActivity, WebViewActivity::class.java).apply {
                    putExtra(WebViewActivity.EXTRA_URL, articleUrl)
                }
                startActivity(intent)
            }
        }
        contentContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12), 0, dp(24))
        }
        progress = ProgressBar(this).apply {
            setPadding(0, dp(24), 0, dp(24))
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            addView(titleView)
            addView(metaView)
            addView(openOriginalButton)
            addView(progress)
            addView(contentContainer)
        }
        return ScrollView(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            addView(column)
        }
    }

    private fun loadArticle(link: String, fallbackTitle: String) {
        executor.execute {
            val article = ArticleFetcher.fetchArticle(this, link)
            mainHandler.post {
                progress.visibility = View.GONE
                if (article == null) {
                    addTextBlock("本文を取得できませんでした。「元の記事を開く」から配信元のページでお読みください。")
                    return@post
                }
                articleUrl = article.resolvedUrl
                if (article.title.isNotBlank()) titleView.text = article.title
                else if (fallbackTitle.isNotBlank()) titleView.text = fallbackTitle
                renderBlocks(article)
            }
        }
    }

    /** 段落と画像のブロック列を描画する。画像は非同期に読み込み、失敗したら表示しない。 */
    private fun renderBlocks(article: Article) {
        contentContainer.removeAllViews()
        val blocks = article.blocks.ifEmpty { listOf(ArticleBlock.Text(article.body)) }
        for (block in blocks) {
            when (block) {
                is ArticleBlock.Text -> addTextBlock(block.text)
                is ArticleBlock.Image -> addImageBlock(block.url)
            }
        }
    }

    private fun addTextBlock(text: String) {
        contentContainer.addView(TextView(this).apply {
            this.text = text
            textSize = 16f
            setLineSpacing(0f, 1.4f)
            setPadding(0, dp(6), 0, dp(6))
        })
    }

    private fun addImageBlock(imageUrl: String) {
        val imageView = ImageView(this).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = View.GONE // 読み込めた場合だけ表示する
        }
        contentContainer.addView(imageView)
        ThumbnailLoader.loadImage(this, imageUrl) { bitmap ->
            if (bitmap != null && !isFinishing) {
                // 画像全体が収まるよう、幅は本文幅・高さは最大 MAX_IMAGE_HEIGHT_DP に収まるサイズへ縮小する
                val maxWidth = contentContainer.width.takeIf { it > 0 }
                    ?: (resources.displayMetrics.widthPixels - dp(32))
                val maxHeight = dp(MAX_IMAGE_HEIGHT_DP)
                val scale = minOf(
                    maxWidth.toFloat() / bitmap.width,
                    maxHeight.toFloat() / bitmap.height,
                    1f
                )
                val targetWidth = (bitmap.width * scale).toInt().coerceAtLeast(1)
                val targetHeight = (bitmap.height * scale).toInt().coerceAtLeast(1)
                val displayBitmap = if (targetWidth == bitmap.width && targetHeight == bitmap.height) {
                    bitmap
                } else {
                    Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true)
                }
                imageView.layoutParams = LinearLayout.LayoutParams(targetWidth, targetHeight).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    setMargins(0, dp(8), 0, dp(8))
                }
                imageView.setImageBitmap(displayBitmap)
                imageView.visibility = View.VISIBLE
            }
        }
    }

    companion object {
        /** 記事画像の表示高さの上限（dp）。縦長写真でも画面を占有しないようにする。 */
        private const val MAX_IMAGE_HEIGHT_DP = 240

        const val EXTRA_LINK = "link"
        const val EXTRA_TITLE = "title"
        const val EXTRA_SOURCE = "source"
        const val EXTRA_PUBDATE = "pubDate"
    }
}
