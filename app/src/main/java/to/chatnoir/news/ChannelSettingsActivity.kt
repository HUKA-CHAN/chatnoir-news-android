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
            setBackgroundColor(Ui.BACKGROUND)
            setPadding(dp(16), dp(16), dp(16), 0)
        }
        root.addView(TextView(this).apply {
            text = "チャンネルの管理"
            Ui.setTextSize(this, 20f)
            setTextColor(Ui.NAVY)
            typeface = AppFont.bold(this@ChannelSettingsActivity)
        })
        root.addView(TextView(this).apply {
            text = "チェックを外すとタブに表示されません。↑↓で並び替えます。"
            Ui.setTextSize(this, 13f)
            setTextColor(Ui.TEXT_SUB)
            typeface = AppFont.regular(this@ChannelSettingsActivity)
            setPadding(0, dp(4), 0, dp(8))
        })
        val listView = ListView(this).apply {
            adapter = this@ChannelSettingsActivity.adapter
            divider = android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT)
            dividerHeight = dp(8)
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
                background = Ui.roundedRect(this@ChannelSettingsActivity, Ui.CARD, 10, Ui.DIVIDER)
                setPadding(dp(12), dp(8), dp(8), dp(8))
            }
            val checkBox = CheckBox(this@ChannelSettingsActivity).apply {
                // テーマ既定のボタン色はダークモード時に白系になり白カードで見えなくなるため明示する
                Ui.styleControl(this)
                isChecked = entry.enabled
                setOnCheckedChangeListener { _, checked ->
                    entries[position] = entry.copy(enabled = checked)
                    persist()
                }
            }
            val name = TextView(this@ChannelSettingsActivity).apply {
                text = entry.channel.name
                Ui.setTextSize(this, 16f)
                setTextColor(Ui.TEXT_MAIN)
                typeface = AppFont.regular(this@ChannelSettingsActivity)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val up = Button(this@ChannelSettingsActivity).apply {
                text = "↑"
                Ui.setTextSize(this, 14f)
                typeface = AppFont.regular(this@ChannelSettingsActivity)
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
                Ui.setTextSize(this, 14f)
                typeface = AppFont.regular(this@ChannelSettingsActivity)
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
