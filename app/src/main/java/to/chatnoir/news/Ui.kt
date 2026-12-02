package to.chatnoir.news

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.CompoundButton
import android.widget.TextView

/** 画面共通の色使いとDrawable生成（濃紺＋アクセントオレンジ＋薄グレー背景＋白カード）。 */
object Ui {

    val NAVY: Int = Color.rgb(0x1A, 0x23, 0x7E)
    val NAVY_DARK: Int = Color.rgb(0x0D, 0x14, 0x42)
    val ACCENT: Int = Color.rgb(0xFF, 0x6D, 0x00)
    val BACKGROUND: Int = Color.rgb(0xF5, 0xF5, 0xF5)
    val CARD: Int = Color.WHITE
    val TEXT_MAIN: Int = Color.rgb(0x21, 0x21, 0x21)
    val TEXT_SUB: Int = Color.rgb(0x75, 0x75, 0x75)
    val TEXT_ON_NAVY_SUB: Int = Color.rgb(0xC5, 0xCA, 0xE9)
    val CHIP_BG: Int = Color.rgb(0xE8, 0xEA, 0xF6)
    val DIVIDER: Int = Color.rgb(0xE0, 0xE0, 0xE0)
    val WEATHER_TEXT_SUB: Int = Color.rgb(0xE3, 0xF2, 0xFD)

    fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    /** TextView の基準サイズ（sp）に、設定の文字サイズ倍率（Prefs.textScale）を掛けて設定する。 */
    fun setTextSize(view: TextView, baseSp: Float) {
        view.textSize = baseSp * Prefs.textScale(view.context)
    }

    /** ラジオボタン/チェックボックスのボタン色: 選択中はアクセント、未選択はグレー。 */
    fun controlTint(): ColorStateList = ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
        intArrayOf(ACCENT, TEXT_SUB)
    )

    /**
     * ラジオボタン/チェックボックスに、濃い文字色とボタン色を明示する。
     * テーマ（DayNight）の既定色は端末のダークモード時に白系になり、
     * 白カード上ではラベルと未選択の丸が見えなくなるため、明示指定が必要。
     */
    fun styleControl(button: CompoundButton) {
        button.setTextColor(TEXT_MAIN)
        button.buttonTintList = controlTint()
    }

    /** 角丸の単色背景。strokeColor を渡すと薄い境界線も付ける。 */
    fun roundedRect(
        context: Context,
        color: Int,
        radiusDp: Int,
        strokeColor: Int? = null
    ): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(context, radiusDp).toFloat()
        if (strokeColor != null) setStroke(dp(context, 1).coerceAtLeast(1), strokeColor)
    }

    /** 天気カード用の青系グラデーション背景。 */
    fun weatherGradient(context: Context, radiusDp: Int): GradientDrawable =
        GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.rgb(0x42, 0xA5, 0xF5), Color.rgb(0x15, 0x65, 0xC0))
        ).apply {
            cornerRadius = dp(context, radiusDp).toFloat()
        }

    /** 出典名などを表示する小さな角丸チップ（バッジ）として TextView を整える。 */
    fun styleChip(chip: TextView) {
        val context = chip.context
        chip.typeface = AppFont.regular(context)
        chip.background = roundedRect(context, CHIP_BG, 8)
        chip.setTextColor(NAVY)
        setTextSize(chip, 11f)
        chip.setPadding(dp(context, 8), dp(context, 2), dp(context, 8), dp(context, 3))
    }

    /** ImageView などに角丸クリッピングを適用する（ビューサイズに追随）。 */
    fun applyRoundedClip(view: View, radiusDp: Int) {
        val radiusPx = dp(view.context, radiusDp).toFloat()
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                outline.setRoundRect(0, 0, v.width, v.height, radiusPx)
            }
        }
        view.clipToOutline = true
    }
}
