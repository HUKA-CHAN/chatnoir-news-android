package to.chatnoir.news

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 保存済み記事の一覧（pureNews の SavedScreen 相当）。タップでリーダー、長押しで保存解除。 */
class SavedActivity : AppCompatActivity() {

    private lateinit var listView: ListView
    private lateinit var emptyText: TextView
    private lateinit var countText: TextView
    private var items: List<SavedArticle> = emptyList()
    private val adapter = SavedAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildLayout())
        listView.adapter = adapter
        listView.setOnItemClickListener { _, _, position, _ ->
            val item = items[position]
            SavedArticles.markRead(this, item.link)
            startActivity(Intent(this, ReaderActivity::class.java).apply {
                putExtra(ReaderActivity.EXTRA_LINK, item.link)
                putExtra(ReaderActivity.EXTRA_TITLE, item.title)
                putExtra(ReaderActivity.EXTRA_SOURCE, item.source)
                putExtra(ReaderActivity.EXTRA_PUBDATE, item.pubDate)
            })
        }
        listView.setOnItemLongClickListener { _, _, position, _ ->
            val item = items[position]
            SavedArticles.remove(this, item.link)
            Toast.makeText(this, "保存を解除しました", Toast.LENGTH_SHORT).show()
            refresh()
            true
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun buildLayout(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BACKGROUND)
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(6))
            addView(TextView(this@SavedActivity).apply {
                text = "保存済みの記事"
                Ui.setTextSize(this, 20f)
                setTextColor(Ui.NAVY)
                typeface = AppFont.bold(this@SavedActivity)
            })
            countText = TextView(this@SavedActivity).apply {
                Ui.setTextSize(this, 13f)
                setTextColor(Ui.TEXT_SUB)
                typeface = AppFont.regular(this@SavedActivity)
                setPadding(0, dp(4), 0, 0)
            }
            addView(countText)
        }
        root.addView(header)
        emptyText = TextView(this).apply {
            text = "保存した記事はまだありません。\n記事画面の「保存」ボタンから追加できます。"
            Ui.setTextSize(this, 15f)
            setTextColor(Ui.TEXT_SUB)
            typeface = AppFont.regular(this@SavedActivity)
            gravity = Gravity.CENTER
            setPadding(dp(32), dp(48), dp(32), dp(32))
            visibility = View.GONE
        }
        root.addView(emptyText)
        listView = ListView(this).apply {
            divider = null
            dividerHeight = 0
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        root.addView(listView)
        return root
    }

    private fun refresh() {
        items = SavedArticles.list(this)
        countText.text = "広告なしでオフライン閲覧できます（${items.size}件）・長押しで保存解除"
        emptyText.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        adapter.notifyDataSetChanged()
    }

    private inner class SavedAdapter : BaseAdapter() {
        override fun getCount(): Int = items.size
        override fun getItem(position: Int): SavedArticle = items[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val context = this@SavedActivity
            val item = items[position]
            val titleView = TextView(context).apply {
                text = item.title
                Ui.setTextSize(this, 16f)
                setTextColor(Ui.TEXT_MAIN)
                typeface = AppFont.bold(context)
                maxLines = 3
            }
            val chipView = TextView(context).apply {
                Ui.styleChip(this)
                text = item.source
                visibility = if (item.source.isBlank()) View.GONE else View.VISIBLE
            }
            val dateView = TextView(context).apply {
                val saved = SimpleDateFormat("M/d HH:mm", Locale.JAPAN)
                    .format(Date(item.savedAt))
                text = "保存 $saved"
                Ui.setTextSize(this, 12f)
                setTextColor(Ui.TEXT_SUB)
                typeface = AppFont.regular(context)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(dp(8), 0, 0, 0) }
            }
            val metaRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(8), 0, 0)
                addView(chipView)
                addView(dateView)
            }
            val removeButton = Button(context).apply {
                text = "解除"
                Ui.setTextSize(this, 13f)
                typeface = AppFont.regular(context)
                setOnClickListener {
                    SavedArticles.remove(context, item.link)
                    Toast.makeText(context, "保存を解除しました", Toast.LENGTH_SHORT).show()
                    refresh()
                }
            }
            val texts = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                addView(titleView)
                addView(metaRow)
            }
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = Ui.roundedRect(context, Ui.CARD, 12, Ui.DIVIDER)
                elevation = dp(2).toFloat()
                setPadding(dp(12), dp(12), dp(12), dp(12))
                addView(texts)
                addView(removeButton)
            }
            return LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(6), dp(12), dp(6))
                addView(card)
            }
        }
    }
}
