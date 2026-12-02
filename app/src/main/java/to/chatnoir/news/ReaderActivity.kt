package to.chatnoir.news

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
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
    private lateinit var bodyView: TextView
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
        bodyView = TextView(this).apply {
            textSize = 16f
            setLineSpacing(0f, 1.4f)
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
            addView(bodyView)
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
                    bodyView.text = "本文を取得できませんでした。「元の記事を開く」から配信元のページでお読みください。"
                    return@post
                }
                articleUrl = article.resolvedUrl
                if (article.title.isNotBlank()) titleView.text = article.title
                else if (fallbackTitle.isNotBlank()) titleView.text = fallbackTitle
                bodyView.text = article.body
            }
        }
    }

    companion object {
        const val EXTRA_LINK = "link"
        const val EXTRA_TITLE = "title"
        const val EXTRA_SOURCE = "source"
        const val EXTRA_PUBDATE = "pubDate"
    }
}
