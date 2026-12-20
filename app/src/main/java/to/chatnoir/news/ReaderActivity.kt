package to.chatnoir.news

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.Executors

/** 記事本文を広告なしで読むリーダー画面。本文が取れない場合は元記事への導線を出す。 */
class ReaderActivity : AppCompatActivity() {

    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var progress: ProgressBar
    private lateinit var titleView: TextView
    private lateinit var sourceChip: TextView
    private lateinit var dateView: TextView
    private lateinit var contentContainer: LinearLayout
    private lateinit var openOriginalButton: Button
    private lateinit var shareButton: Button
    private lateinit var saveButton: Button
    private var fallbackItem: NewsItem? = null

    private var articleUrl: String = ""

    // リーダーテーマ（pureNews 統合）: 背景・カード・本文・副次文字の色
    private val theme = lazy { Prefs.readerTheme(this) }
    private fun bgColor(): Int = when (theme.value) {
        Prefs.ReaderTheme.PAPER -> Ui.BACKGROUND
        Prefs.ReaderTheme.SEPIA -> android.graphics.Color.rgb(0xF3, 0xE9, 0xD2)
        Prefs.ReaderTheme.DARK -> android.graphics.Color.rgb(0x12, 0x12, 0x12)
    }
    private fun cardColor(): Int = when (theme.value) {
        Prefs.ReaderTheme.PAPER -> Ui.CARD
        Prefs.ReaderTheme.SEPIA -> android.graphics.Color.rgb(0xFA, 0xF3, 0xE0)
        Prefs.ReaderTheme.DARK -> android.graphics.Color.rgb(0x1E, 0x1E, 0x1E)
    }
    private fun mainTextColor(): Int = when (theme.value) {
        Prefs.ReaderTheme.DARK -> android.graphics.Color.rgb(0xE8, 0xE8, 0xE8)
        else -> Ui.TEXT_MAIN
    }
    private fun subTextColor(): Int = when (theme.value) {
        Prefs.ReaderTheme.DARK -> android.graphics.Color.rgb(0xAA, 0xAA, 0xAA)
        else -> Ui.TEXT_SUB
    }

    /** 表示済み記事画像のフィンガープリント（内容ベースの重複排除用）。メインスレッドからのみ触る。 */
    private val displayedFingerprints = mutableListOf<ThumbnailLoader.Fingerprint>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val link = intent.getStringExtra(EXTRA_LINK).orEmpty()
        val fallbackTitle = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        val source = intent.getStringExtra(EXTRA_SOURCE).orEmpty()
        val pubDate = intent.getStringExtra(EXTRA_PUBDATE).orEmpty()
        articleUrl = link
        fallbackItem = NewsItem(fallbackTitle, link, pubDate, source)
        SavedArticles.markRead(this, link)
        setContentView(buildLayout(fallbackTitle, source, pubDate))
        loadArticle(link, fallbackTitle)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun buildLayout(fallbackTitle: String, source: String, pubDate: String): View {
        titleView = TextView(this).apply {
            text = fallbackTitle
            Ui.setTextSize(this, 22f)
            setTextColor(mainTextColor())
            typeface = AppFont.bold(this@ReaderActivity)
            setLineSpacing(0f, 1.2f)
        }
        sourceChip = TextView(this).apply {
            Ui.styleChip(this)
            text = source
            visibility = if (source.isBlank()) View.GONE else View.VISIBLE
        }
        dateView = TextView(this).apply {
            text = formatPubDate(pubDate)
            Ui.setTextSize(this, 12f)
            setTextColor(subTextColor())
            typeface = AppFont.regular(this@ReaderActivity)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(8), 0, 0, 0) }
        }
        val metaRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, 0)
            addView(sourceChip)
            addView(dateView)
        }
        openOriginalButton = Button(this).apply {
            text = "元の記事を開く"
            Ui.setTextSize(this, 14f)
            typeface = AppFont.bold(this@ReaderActivity)
            setTextColor(Color.WHITE)
            background = Ui.roundedRect(this@ReaderActivity, Ui.NAVY, 8)
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ).apply { setMargins(0, 0, dp(4), 0) }
            setOnClickListener {
                val intent = Intent(this@ReaderActivity, WebViewActivity::class.java).apply {
                    putExtra(WebViewActivity.EXTRA_URL, articleUrl)
                }
                startActivity(intent)
            }
        }
        shareButton = Button(this).apply {
            text = "共有"
            Ui.setTextSize(this, 14f)
            typeface = AppFont.bold(this@ReaderActivity)
            setTextColor(Color.WHITE)
            background = Ui.roundedRect(this@ReaderActivity, Ui.NAVY, 8)
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ).apply { setMargins(dp(4), 0, 0, 0) }
            setOnClickListener {
                // articleUrl は取得後に resolvedUrl へ差し替わるため、
                // 解決済みURLがあればそれを、無ければ元のリンクを共有する。
                val title = titleView.text.toString()
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, title)
                    putExtra(Intent.EXTRA_TEXT, "$title\n$articleUrl")
                }
                startActivity(Intent.createChooser(shareIntent, "共有"))
            }
        }
        saveButton = Button(this).apply {
            text = if (SavedArticles.isSaved(this@ReaderActivity, articleUrl)) "保存済み" else "保存"
            Ui.setTextSize(this, 14f)
            typeface = AppFont.bold(this@ReaderActivity)
            setTextColor(Color.WHITE)
            background = Ui.roundedRect(this@ReaderActivity, Ui.ACCENT, 8)
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ).apply { setMargins(dp(4), 0, 0, 0) }
            setOnClickListener {
                val base = fallbackItem ?: return@setOnClickListener
                // 解決済みURLで保存すると一覧のリンクと一致しなくなるため、
                // 保存キーは元リンク（fallbackItem.link）を使う
                val item = base.copy(title = titleView.text.toString().ifBlank { base.title })
                val saved = SavedArticles.toggle(this@ReaderActivity, item)
                text = if (saved) "保存済み" else "保存"
                Toast.makeText(
                    this@ReaderActivity,
                    if (saved) "記事を保存しました" else "保存を解除しました",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        val buttonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, dp(14), 0, 0) }
            addView(openOriginalButton)
            addView(shareButton)
            addView(saveButton)
        }
        contentContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12), 0, dp(8))
        }
        progress = ProgressBar(this).apply {
            setPadding(0, dp(24), 0, dp(24))
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.roundedRect(this@ReaderActivity, cardColor(), 12, Ui.DIVIDER)
            setPadding(dp(20), dp(20), dp(20), dp(20))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(12), dp(12), dp(12), dp(12)) }
            addView(titleView)
            addView(metaRow)
            addView(buttonRow)
            addView(progress)
            addView(contentContainer)
        }
        return ScrollView(this).apply {
            setBackgroundColor(bgColor())
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            addView(column)
        }
    }

    private fun formatPubDate(raw: String): String {
        if (raw.isBlank()) return ""
        return try {
            val parser = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss z", Locale.US)
            val date = parser.parse(raw) ?: return raw
            SimpleDateFormat("yyyy/M/d HH:mm", Locale.JAPAN).format(date)
        } catch (e: Exception) {
            raw
        }
    }

    private fun loadArticle(link: String, fallbackTitle: String) {
        executor.execute {
            // 本文キャッシュがあればネットワーク取得をせず即表示する（ニュース記事は静的なため）。
            // なければ取得し、成功したら次回用にキャッシュへ保存する。
            val cached = NewsCache.loadBody(this, link)
            // 要約ページ等で薄く取れた古いキャッシュは、取り直して長ければ差し替える
            val article = if (cached != null && cached.body.length >= 500) {
                cached
            } else {
                val fetched = ArticleFetcher.fetchArticle(this, link)
                if (fetched != null && (cached == null || fetched.body.length > cached.body.length)) {
                    NewsCache.saveBody(this, link, fetched)
                    fetched
                } else {
                    cached ?: fetched
                }
            }
            mainHandler.post {
                progress.visibility = View.GONE
                if (article == null) {
                    addTextBlock("本文を取得できませんでした。「元の記事を開く」から配信元のページでお読みください。")
                    return@post
                }
                articleUrl = article.resolvedUrl
                if (article.readTimeMinutes > 0) {
                    dateView.text = (dateView.text.toString() +
                        "　約${article.readTimeMinutes}分で読めます").trim()
                }
                if (article.title.isNotBlank()) titleView.text = article.title
                else if (fallbackTitle.isNotBlank()) titleView.text = fallbackTitle
                renderBlocks(article)
            }
        }
    }

    /** 段落と画像のブロック列を描画する。画像は非同期に読み込み、失敗したら表示しない。 */
    private fun renderBlocks(article: Article) {
        contentContainer.removeAllViews()
        displayedFingerprints.clear()
        val blocks = article.blocks.ifEmpty { listOf(ArticleBlock.Text(article.body)) }
        for (block in blocks) {
            when (block) {
                is ArticleBlock.Text -> addTextBlock(block.text)
                is ArticleBlock.Image -> addImageBlock(block.url)
            }
        }
    }

    private fun addTextBlock(text: String) {
        val paragraph = TextView(this).apply {
            this.text = text
            Ui.setTextSize(this, 16f)
            setTextColor(mainTextColor())
            typeface = AppFont.regular(this@ReaderActivity)
            setLineSpacing(0f, 1.5f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 0, 0, dp(12)) } // 段落間は12dp空ける
        }
        contentContainer.addView(paragraph)
    }

    private fun addImageBlock(imageUrl: String) {
        val imageView = ImageView(this).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = View.GONE // 読み込めた場合だけ表示する
            Ui.applyRoundedClip(this, 12)
        }
        contentContainer.addView(imageView)
        ThumbnailLoader.loadImage(this, imageUrl) { bitmap ->
            if (bitmap != null && !isFinishing) {
                // 内容ベースの重複排除: 別URL・別クロップで配信された同じ写真は、
                // フィンガープリントの距離が近ければ同一とみなして表示しない（先に表示した方を残す）。
                // 判定対象外の小さい画像は従来どおり表示する。
                val fingerprint = ThumbnailLoader.fingerprint(bitmap)
                if (fingerprint != null) {
                    val isDuplicate = displayedFingerprints.any {
                        ThumbnailLoader.fingerprintDistance(it, fingerprint) <= DUPLICATE_HASH_DISTANCE
                    }
                    if (isDuplicate) return@loadImage // ImageView は GONE のまま（空白は残らない）
                    displayedFingerprints.add(fingerprint)
                }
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
                // 読み込めた画像だけタップ可能にし、全画面ビューアで開く
                imageView.setOnClickListener {
                    val intent = Intent(this@ReaderActivity, ImageViewerActivity::class.java).apply {
                        putExtra(ImageViewerActivity.EXTRA_URL, imageUrl)
                    }
                    startActivity(intent)
                }
            }
        }
    }

    companion object {
        /** 記事画像の表示高さの上限（dp）。縦長写真でも画面を占有しないようにする。 */
        private const val MAX_IMAGE_HEIGHT_DP = 240

        /** フィンガープリントの距離がこの値以下なら同じ写真とみなす（64bit中）。
         *  実測: 帯付きの同一写真で距離 3、別アスペクト（16:9 と 3:2）配信の
         *  同一写真で距離 5、別写真との距離は 15 以上だったため 10 とする。 */
        private const val DUPLICATE_HASH_DISTANCE = 10

        const val EXTRA_LINK = "link"
        const val EXTRA_TITLE = "title"
        const val EXTRA_SOURCE = "source"
        const val EXTRA_PUBDATE = "pubDate"
    }
}
