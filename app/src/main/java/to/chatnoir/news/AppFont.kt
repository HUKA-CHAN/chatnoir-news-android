package to.chatnoir.news

import android.content.Context
import android.graphics.Typeface
import android.widget.TextView

/**
 * 画面の文字に使うフォントを、設定（Prefs.fontChoice）に応じて返す。
 * - BUNDLED: assets/fonts/ の BIZ UDPゴシック（モリサワ、SIL Open Font License）を使う。
 * - SYSTEM: Typeface.DEFAULT / DEFAULT_BOLD を使い、端末のシステムフォント設定に従う。
 * 同梱フォントの読み込みに失敗した場合はデフォルトフォントへフォールバックする。
 */
object AppFont {

    private const val REGULAR_ASSET = "fonts/BIZUDPGothic-Regular.ttf"
    private const val BOLD_ASSET = "fonts/BIZUDPGothic-Bold.ttf"

    @Volatile
    private var bundledRegular: Typeface? = null

    @Volatile
    private var bundledBold: Typeface? = null

    fun regular(context: Context): Typeface = when (Prefs.fontChoice(context)) {
        Prefs.FontChoice.SYSTEM -> Typeface.DEFAULT
        Prefs.FontChoice.BUNDLED -> loadBundled(context, bold = false) ?: Typeface.DEFAULT
    }

    fun bold(context: Context): Typeface = when (Prefs.fontChoice(context)) {
        Prefs.FontChoice.SYSTEM -> Typeface.DEFAULT_BOLD
        Prefs.FontChoice.BUNDLED -> loadBundled(context, bold = true) ?: Typeface.DEFAULT_BOLD
    }

    /** TextView に現在の設定のフォントを適用する。 */
    fun apply(view: TextView, bold: Boolean = false) {
        view.typeface = if (bold) bold(view.context) else regular(view.context)
    }

    private fun loadBundled(context: Context, bold: Boolean): Typeface? {
        val cached = if (bold) bundledBold else bundledRegular
        if (cached != null) return cached
        val created = try {
            Typeface.createFromAsset(
                context.applicationContext.assets,
                if (bold) BOLD_ASSET else REGULAR_ASSET
            )
        } catch (e: Exception) {
            null
        }
        if (created != null) {
            if (bold) bundledBold = created else bundledRegular = created
        }
        return created
    }
}
