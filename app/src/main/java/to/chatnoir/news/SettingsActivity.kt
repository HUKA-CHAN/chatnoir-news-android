package to.chatnoir.news

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.Toast
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/** 設定画面: DNSモードの選択と、チャンネル管理への入口。 */
class SettingsActivity : AppCompatActivity() {

    private var pendingBgmChannel: String? = null
    private val bgmLabels = mutableMapOf<String, TextView>()

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val channel = pendingBgmChannel ?: return
        pendingBgmChannel = null
        if (requestCode != REQUEST_BGM_MIDI || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {}
        Prefs.setBgmMidi(this, channel, uri.toString(), displayName(uri))
        refreshBgmLabel(channel)
    }

    private fun displayName(uri: Uri): String {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) return c.getString(0) ?: uri.lastPathSegment ?: "選択済み"
        }
        return uri.lastPathSegment ?: "選択済み"
    }

    private fun refreshBgmLabel(channel: String) {
        bgmLabels[channel]?.text = Prefs.bgmMidiName(this, channel) ?: "内蔵BGM"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildLayout())
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    /** 画面内の全TextViewへ現在のフォント設定を反映する（太字は維持）。 */
    private fun applyFontToTree(view: View) {
        if (view is TextView) {
            val wasBold = view.typeface?.isBold == true
            view.typeface = if (wasBold) AppFont.bold(this) else AppFont.regular(this)
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) applyFontToTree(view.getChildAt(i))
        }
    }

    /** 画面内の全TextViewの文字サイズへ倍率を掛ける。 */
    private fun applyTextScaleToTree(view: View, ratio: Float) {
        if (view is TextView) {
            view.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, view.textSize * ratio)
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) applyTextScaleToTree(view.getChildAt(i), ratio)
        }
    }

    private fun buildLayout(): View {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.roundedRect(this@SettingsActivity, Ui.CARD, 12, Ui.DIVIDER)
            setPadding(dp(20), dp(20), dp(20), dp(20))
            layoutParams = android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(12), dp(12), dp(12), dp(12)) }
        }
        column.addView(TextView(this).apply {
            text = "設定"
            Ui.setTextSize(this, 20f)
            setTextColor(Ui.NAVY)
            typeface = AppFont.bold(this@SettingsActivity)
        })
        column.addView(TextView(this).apply {
            text = "DNS（広告・危険サイトのフィルタ）"
            Ui.setTextSize(this, 16f)
            setTextColor(Ui.NAVY)
            typeface = AppFont.bold(this@SettingsActivity)
            setPadding(0, dp(20), 0, dp(4))
        })
        column.addView(TextView(this).apply {
            text = "アプリ内の通信（ニュース取得・記事・画像）は、選んだDNS over HTTPS経由で名前解決します。" +
                "広告・トラッカー・フィッシング等のドメインは解決の段階で遮断されます。" +
                "このフィルタが効くのは本アプリ内の通信だけです。"
            Ui.setTextSize(this, 13f)
            setTextColor(Ui.TEXT_SUB)
            typeface = AppFont.regular(this@SettingsActivity)
        })

        val current = Prefs.dnsMode(this)
        val group = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        for (mode in NetClient.DnsMode.values()) {
            val button = RadioButton(this).apply {
                text = mode.label
                Ui.setTextSize(this, 15f)
                Ui.styleControl(this)
                typeface = AppFont.regular(this@SettingsActivity)
                id = mode.ordinal + 1
                isChecked = mode == current
            }
            group.addView(button)
        }
        group.setOnCheckedChangeListener { _, checkedId ->
            val mode = NetClient.DnsMode.values().getOrNull(checkedId - 1) ?: return@setOnCheckedChangeListener
            Prefs.setDnsMode(this, mode)
        }
        column.addView(group)

        column.addView(TextView(this).apply {
            text = "フォント"
            Ui.setTextSize(this, 16f)
            setTextColor(Ui.NAVY)
            typeface = AppFont.bold(this@SettingsActivity)
            setPadding(0, dp(24), 0, dp(4))
        })
        column.addView(TextView(this).apply {
            text = "アプリ内の文字に使うフォントです。「端末の設定に従う」を選ぶと、端末のシステムフォントで表示します。"
            Ui.setTextSize(this, 13f)
            setTextColor(Ui.TEXT_SUB)
            typeface = AppFont.regular(this@SettingsActivity)
        })
        val currentFont = Prefs.fontChoice(this)
        val fontGroup = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        for (choice in Prefs.FontChoice.values()) {
            val button = RadioButton(this).apply {
                text = choice.label
                Ui.setTextSize(this, 15f)
                Ui.styleControl(this)
                typeface = AppFont.regular(this@SettingsActivity)
                id = choice.ordinal + 1
                isChecked = choice == currentFont
            }
            fontGroup.addView(button)
        }
        fontGroup.setOnCheckedChangeListener { _, checkedId ->
            val choice = Prefs.FontChoice.values().getOrNull(checkedId - 1)
                ?: return@setOnCheckedChangeListener
            if (choice != Prefs.fontChoice(this)) {
                Prefs.setFontChoice(this, choice)
                // recreate() は画面がフラッシュするため、その場で全TextViewへ反映する
                applyFontToTree(window.decorView)
            }
        }
        column.addView(fontGroup)

        column.addView(TextView(this).apply {
            text = "文字サイズ"
            Ui.setTextSize(this, 16f)
            setTextColor(Ui.NAVY)
            typeface = AppFont.bold(this@SettingsActivity)
            setPadding(0, dp(24), 0, dp(4))
        })
        column.addView(TextView(this).apply {
            text = "アプリ内の文字の大きさです。一覧・天気・記事本文など、画面全体の文字に適用されます。"
            Ui.setTextSize(this, 13f)
            setTextColor(Ui.TEXT_SUB)
            typeface = AppFont.regular(this@SettingsActivity)
        })
        val currentTextSize = Prefs.textSizeChoice(this)
        val textSizeGroup = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        for (choice in Prefs.TextSizeChoice.values()) {
            val button = RadioButton(this).apply {
                text = choice.label
                Ui.setTextSize(this, 15f)
                Ui.styleControl(this)
                typeface = AppFont.regular(this@SettingsActivity)
                id = choice.ordinal + 1
                isChecked = choice == currentTextSize
            }
            textSizeGroup.addView(button)
        }
        textSizeGroup.setOnCheckedChangeListener { _, checkedId ->
            val choice = Prefs.TextSizeChoice.values().getOrNull(checkedId - 1)
                ?: return@setOnCheckedChangeListener
            val old = Prefs.textSizeChoice(this)
            if (choice != old) {
                Prefs.setTextSizeChoice(this, choice)
                // recreate() は画面がフラッシュするため、その場で倍率分だけ拡大縮小する
                applyTextScaleToTree(window.decorView, choice.scale / old.scale)
            }
        }
        column.addView(textSizeGroup)

        column.addView(TextView(this).apply {
            text = "PR記事の除外"
            Ui.setTextSize(this, 16f)
            setTextColor(Ui.NAVY)
            typeface = AppFont.bold(this@SettingsActivity)
            setPadding(0, dp(24), 0, dp(4))
        })
        column.addView(CheckBox(this).apply {
            text = "PR・タイアップ見出しを一覧から除外する"
            Ui.setTextSize(this, 15f)
            Ui.styleControl(this)
            typeface = AppFont.regular(this@SettingsActivity)
            isChecked = Prefs.filterPr(this@SettingsActivity)
            setOnCheckedChangeListener { _, checked ->
                Prefs.setFilterPr(this@SettingsActivity, checked)
            }
        })

        column.addView(TextView(this).apply {
            text = "リーダーテーマ"
            Ui.setTextSize(this, 16f)
            setTextColor(Ui.NAVY)
            typeface = AppFont.bold(this@SettingsActivity)
            setPadding(0, dp(24), 0, dp(4))
        })
        val currentTheme = Prefs.readerTheme(this)
        val themeGroup = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        for (theme in Prefs.ReaderTheme.values()) {
            themeGroup.addView(RadioButton(this).apply {
                text = theme.label
                Ui.setTextSize(this, 15f)
                Ui.styleControl(this)
                typeface = AppFont.regular(this@SettingsActivity)
                id = theme.ordinal + 1
                isChecked = theme == currentTheme
            })
        }
        themeGroup.setOnCheckedChangeListener { _, checkedId ->
            val theme = Prefs.ReaderTheme.values().getOrNull(checkedId - 1)
                ?: return@setOnCheckedChangeListener
            Prefs.setReaderTheme(this, theme)
        }
        column.addView(themeGroup)

        column.addView(TextView(this).apply {
            text = "保存記事とDNS"
            Ui.setTextSize(this, 16f)
            setTextColor(Ui.NAVY)
            typeface = AppFont.bold(this@SettingsActivity)
            setPadding(0, dp(24), 0, dp(4))
        })
        column.addView(Button(this).apply {
            text = "保存済みの記事"
            Ui.setTextSize(this, 14f)
            typeface = AppFont.regular(this@SettingsActivity)
            setOnClickListener {
                startActivity(Intent(this@SettingsActivity, SavedActivity::class.java))
            }
        })
        column.addView(Button(this).apply {
            text = "DNSシールド（統計・ログ・検証）"
            Ui.setTextSize(this, 14f)
            typeface = AppFont.regular(this@SettingsActivity)
            setOnClickListener {
                startActivity(Intent(this@SettingsActivity, DnsShieldActivity::class.java))
            }
        })
        column.addView(Button(this).apply {
            text = "記事キャッシュを削除"
            Ui.setTextSize(this, 14f)
            typeface = AppFont.regular(this@SettingsActivity)
            setOnClickListener {
                NewsCache.clearAll(this@SettingsActivity)
                Toast.makeText(this@SettingsActivity, "キャッシュを削除しました", Toast.LENGTH_SHORT).show()
            }
        })

        column.addView(TextView(this).apply {
            text = "チャンネル"
            Ui.setTextSize(this, 16f)
            setTextColor(Ui.NAVY)
            typeface = AppFont.bold(this@SettingsActivity)
            setPadding(0, dp(24), 0, dp(4))
        })
        column.addView(Button(this).apply {
            text = "チャンネルの管理（表示・並び替え）"
            Ui.setTextSize(this, 14f)
            typeface = AppFont.regular(this@SettingsActivity)
            setOnClickListener {
                startActivity(Intent(this@SettingsActivity, ChannelSettingsActivity::class.java))
            }
        })

        column.addView(TextView(this).apply {
            text = "カテゴリ別BGM（.mid）"
            Ui.setTextSize(this, 16f)
            setTextColor(Ui.NAVY)
            typeface = AppFont.bold(this@SettingsActivity)
            setPadding(0, dp(24), 0, dp(4))
        })
        column.addView(TextView(this).apply {
            text = "ラジオでカテゴリが変わったときに流すBGMを、.midファイルで指定できます。指定しないカテゴリは内蔵BGMが鳴ります。"
            Ui.setTextSize(this, 13f)
            setTextColor(Ui.TEXT_SUB)
            typeface = AppFont.regular(this@SettingsActivity)
        })
        for (channel in Channels.ALL) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(0, dp(6), 0, 0)
            }
            row.addView(TextView(this).apply {
                text = channel.name
                Ui.setTextSize(this, 14f)
                setTextColor(Ui.TEXT_MAIN)
                typeface = AppFont.bold(this@SettingsActivity)
                layoutParams = LinearLayout.LayoutParams(dp(96), ViewGroup.LayoutParams.WRAP_CONTENT)
            })
            val label = TextView(this).apply {
                Ui.setTextSize(this, 13f)
                setTextColor(Ui.TEXT_SUB)
                typeface = AppFont.regular(this@SettingsActivity)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            bgmLabels[channel.name] = label
            row.addView(label)
            refreshBgmLabel(channel.name)
            row.addView(Button(this).apply {
                text = "選択"
                Ui.setTextSize(this, 13f)
                typeface = AppFont.regular(this@SettingsActivity)
                setOnClickListener {
                    pendingBgmChannel = channel.name
                    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "*/*"
                        putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("audio/midi", "audio/x-midi", "application/octet-stream"))
                    }
                    startActivityForResult(intent, REQUEST_BGM_MIDI)
                }
            })
            row.addView(Button(this).apply {
                text = "解除"
                Ui.setTextSize(this, 13f)
                typeface = AppFont.regular(this@SettingsActivity)
                setOnClickListener {
                    Prefs.setBgmMidi(this@SettingsActivity, channel.name, null, null)
                    refreshBgmLabel(channel.name)
                }
            })
            column.addView(row)
        }

        column.addView(TextView(this).apply {
            text = "試作"
            Ui.setTextSize(this, 16f)
            setTextColor(Ui.NAVY)
            typeface = AppFont.bold(this@SettingsActivity)
            setPadding(0, dp(24), 0, dp(4))
        })
        column.addView(Button(this).apply {
            text = "CureSynth .mid再生（試作・テスト視聴用）"
            Ui.setTextSize(this, 14f)
            typeface = AppFont.regular(this@SettingsActivity)
            setOnClickListener {
                startActivity(Intent(this@SettingsActivity, MidiPlayerActivity::class.java))
            }
        })

        return ScrollView(this).apply {
            setBackgroundColor(Ui.BACKGROUND)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            addView(column)
        }
    }

    companion object {
        private const val REQUEST_BGM_MIDI = 7
    }
}
