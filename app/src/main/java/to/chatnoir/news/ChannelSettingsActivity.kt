package to.chatnoir.news

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/** チャンネルの有効/無効と並び替え。変更は即座に保存される。 */
class ChannelSettingsActivity : AppCompatActivity() {

    private var entries: MutableList<Channels.Entry> = mutableListOf()
    private val adapter = ChannelAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        entries = Channels.loadState(this).toMutableList()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), 0)
        }
        root.addView(TextView(this).apply {
            text = "チャンネルの管理"
            textSize = 20f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            text = "チェックを外すとタブに表示されません。↑↓で並び替えます。"
            textSize = 13f
            setPadding(0, dp(4), 0, dp(8))
        })
        val listView = ListView(this).apply {
            adapter = this@ChannelSettingsActivity.adapter
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        root.addView(listView)
        setContentView(root)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun persist() {
        Channels.saveState(this, entries)
    }

    private inner class ChannelAdapter : BaseAdapter() {
        override fun getCount(): Int = entries.size
        override fun getItem(position: Int): Channels.Entry = entries[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val entry = entries[position]
            val row = LinearLayout(this@ChannelSettingsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(4), dp(6), dp(4), dp(6))
            }
            val checkBox = CheckBox(this@ChannelSettingsActivity).apply {
                isChecked = entry.enabled
                setOnCheckedChangeListener { _, checked ->
                    entries[position] = entry.copy(enabled = checked)
                    persist()
                }
            }
            val name = TextView(this@ChannelSettingsActivity).apply {
                text = entry.channel.name
                textSize = 16f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val up = Button(this@ChannelSettingsActivity).apply {
                text = "↑"
                isEnabled = position > 0
                setOnClickListener {
                    if (position > 0) {
                        val item = entries.removeAt(position)
                        entries.add(position - 1, item)
                        persist()
                        notifyDataSetChanged()
                    }
                }
            }
            val down = Button(this@ChannelSettingsActivity).apply {
                text = "↓"
                isEnabled = position < entries.size - 1
                setOnClickListener {
                    if (position < entries.size - 1) {
                        val item = entries.removeAt(position)
                        entries.add(position + 1, item)
                        persist()
                        notifyDataSetChanged()
                    }
                }
            }
            row.addView(checkBox)
            row.addView(name)
            row.addView(up)
            row.addView(down)
            return row
        }
    }
}
