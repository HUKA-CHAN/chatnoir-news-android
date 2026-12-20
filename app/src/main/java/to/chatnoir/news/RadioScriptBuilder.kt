package to.chatnoir.news

/**
 * ラジオで読み上げる記事1件。ニュース本体は CHATNOIRニュースの [NewsItem] そのもので、
 * [channelName] は所属チャンネル名（テーマ紹介に使う）。
 */
data class RadioItem(val channelName: String, val news: NewsItem)

/**
 * 読み上げ1セグメント。speaker: 0=ダイチ（男性役）, 1=アカリ（女性役）。
 * [bgmChannel] が入っているセグメントの再生開始時に、BGMをそのカテゴリ用へ切り替える。
 */
data class Segment(val speaker: Int, val text: String, val bgmChannel: String? = null)

/**
 * 台本中の括弧書きの扱い（画面表示と読み上げで共通）。
 *
 * モデルは括弧の中に台詞の続きや必要な補足を入れてしまうことがあり、
 * 括弧書きを一律に除去すると意味が欠けて歯抜けになる（実機指摘）。
 * そのため、動作・表情などのト書きだけを除去し、内容を含む括弧書きは
 * 括弧記号だけを外して台詞として残す。
 */
object RadioParentheses {

    private val stageWords = listOf(
        "笑顔", "微笑", "笑い", "笑う", "笑っ", "うなず", "頷", "首を", "手を",
        "見つめ", "ため息", "沈黙", "間を置", "音楽", "効果音", "BGM", "拍手",
        "しながら", "様子", "表情", "声色", "トーン",
        "楽しそう", "嬉しそう", "興味深そう", "驚い", "驚き", "照れ",
        "相槌", "考え込", "真剣な顔", "深刻そう", "明るい声", "元気よく"
    )

    /** ト書きらしい括弧書きは除去し、それ以外は括弧だけ外して中身を残す。 */
    fun clean(text: String): String {
        var s = text
        // 入れ子の括弧にも対応できるよう、内側から繰り返し処理する
        val paren = Regex("[（(]([^（）()]{1,200})[）)]")
        var guard = 0
        while (guard++ < 10) {
            val next = paren.replace(s) { m ->
                val inner = m.groupValues[1].trim().trimStart('：', ':', '、', ' ', '　')
                if (isStageDirection(inner)) "" else inner
            }
            if (next == s) break
            s = next
        }
        // 除去・展開で生じた空白や句読点の浮きを整える
        s = s.replace(Regex("[ \\t　]+"), " ")
        s = s.replace(Regex("(?<=[\\u3040-\\u30FF\\u4E00-\\u9FFF]) (?=[\\u3040-\\u30FF\\u4E00-\\u9FFF])"), "")
        s = s.replace(Regex(" +([、。！？!?])"), "$1")
        s = s.replace(Regex("、。"), "。")
        s = s.replace(Regex("([。！？])、"), "$1")
        return s.trim()
    }

    /**
     * 括弧の中身がト書き（動作・表情・演出の説明）だけかどうか。
     * 文になっているもの、数字を含むもの、長いものは台詞の内容とみなして残す。
     */
    fun isStageDirection(inner: String): Boolean {
        val t = inner.trim().trimEnd('。', '！', '？', '!', '?', '…')
        if (t.isEmpty()) return true
        // 文として完結している、または述語で終わるものは台詞の内容
        if (inner.any { it in "。！？!?" }) return false
        if (t.endsWith("です") || t.endsWith("ます") || t.endsWith("でした") ||
            t.endsWith("でしょう") || t.endsWith("ください") || t.endsWith("である")
        ) return false
        // 数字・日付・金額などを含むものは内容（例: 2026年4月から、約2ドル）
        if (t.any { it.isDigit() }) return false
        // 長い括弧書きは補足説明などの内容とみなす（ト書きは短い）
        if (t.length > 18) return false
        if (stageWords.none { it in t }) return false
        // 読点で区切られた後半に内容らしい節が続く場合は残す
        // （例: 笑顔で、値上がりが続いています → 述語判定でも残るが念のため）
        val afterComma = t.substringAfter('、', "")
        if (afterComma.length >= 6) return false
        return true
    }
}

/**
 * 台本に混ざった「裏台本」（文字数表記や演出・指示文）の除去。
 *
 * 実機で、台詞末尾に「約50文字」「約15文字」という文字数指示がそのまま付き、
 * 「ダイチ・アカリ『その通りです。』と揃って黙り、最後の行に向けて準備を
 * 整える。」のような演出指示が台詞に混ざって読み上げられた。
 * プロンプトでも禁止するが、1Bモデルは指示を出力に漏らすことがあるため、
 * 表示・読み上げの両方で後処理でも落とす。
 */
object RadioMetaText {

    /**
     * 文字数表記と演出・指示文らしい文を除去する。
     * [sourceText]（記事本文）に同じ文字数表記がある場合は、記事の内容として残す。
     */
    fun clean(text: String, sourceText: String = ""): String {
        var s = text
        // ハングル等、日本語以外の文字体系が混ざった文は落とす（文字化け・読み上げ飛ばし対策）
        val foreignScript = Regex("[\\u1100-\\u11FF\\u3130-\\u318F\\uAC00-\\uD7AF\\u0400-\\u04FF\\u0600-\\u06FF\\u0E00-\\u0E7F]")
        if (foreignScript.containsMatchIn(s)) {
            s = s.split(Regex("(?<=[。！？])")).filterNot { foreignScript.containsMatchIn(it) }.joinToString("")
            s = s.replace(foreignScript, "")
        }
        // 括弧付きの文字数表記（（約50文字）[50文字] など）
        s = Regex("[（(\\[【]\\s*(?:約\\s*)?[0-9０-９]+\\s*文字\\s*(?:程度|くらい|ぐらい|以内|前後)?\\s*[）)\\]】]")
            .replace(s) { m -> if (isInSource(m.value, sourceText)) m.value else "" }
        // 「約50文字」「約15文字」のような文字数表記。台詞末尾や文の切れ目に
        // 付いたものだけを対象にし、「約140文字以内に…」のような
        // 文中の正当な表現（助詞が続くもの）は壊さない。
        s = Regex("約\\s*[0-9０-９]+\\s*文字\\s*(?:程度|くらい|ぐらい|以内|前後)?(?=$|[。？！!?\\s　）)\\]】]|ダイチ|アカリ)")
            .replace(s) { m -> if (isInSource(m.value, sourceText)) m.value else "" }
        // 文末・行末に単独で付いた「50文字」のような表記
        s = Regex("(?<=[。？！!?])\\s*[0-9０-９]+\\s*文字\\s*(?=$|[。？！!?])")
            .replace(s) { m -> if (isInSource(m.value, sourceText)) m.value else "" }
        s = Regex("^\\s*[0-9０-９]+\\s*文字\\s*(?=$|[。？！!?])")
            .replace(s) { m -> if (isInSource(m.value, sourceText)) m.value else "" }
        // 行番号の指示が台詞末尾に漏れることがある（実機で「…考えます。」2行目：」）
        s = s.replace(Regex("[」』]?\\s*[0-9０-９]+\\s*行目\\s*[：:]"), "")
        s = s.replace(Regex("(?<![0-9０-９])[0-9０-９]+\\s*行目(?=$|[。？！])"), "")
        // 演出・指示文らしい文を落とす
        s = dropMetaSentences(s)
        // 主語などの名詞が抜けて歯抜けになった文を落とす
        // （実機で「のや設備に問題が」「の安否が心配ね」「今回は本当にだったね」）
        s = dropBrokenSentences(s)
        // 除去で生じた空白や句読点の浮きを整える
        s = s.replace(Regex("[ \\t　]+"), " ")
        s = s.replace(Regex("(?<=[\\u3040-\\u30FF\\u4E00-\\u9FFF]) (?=[\\u3040-\\u30FF\\u4E00-\\u9FFF])"), "")
        s = s.replace(Regex(" +([、。！？!?])"), "$1")
        s = s.replace(Regex("、。"), "。")
        s = s.replace(Regex("([。！？])、"), "$1")
        s = s.replace(Regex("^[、。！？!?・…]+"), "")
        // 除去で主語が消えて文頭に助詞だけ残った場合は助詞も落とす（「はい。には…」対策）。
        // ただし「はい、」の「は」は台詞の一部なので落とさない。
        s = s.replace(Regex("(?<=[。！？])\\s*(?:は(?!い[、。])|が|を|に|へ|と|も)+(?=[\\u3040-\\u30FF\\u4E00-\\u9FFF])"), "")
        s = s.replace(Regex("^\\s*(?:は(?!い[、。])|が|を|に|へ|と|も)+(?=[\\u3040-\\u30FF\\u4E00-\\u9FFF])"), "")
        // 除去で残った「はなどの」のような浮いた表現を整える
        s = s.replace("はなどの", "は")
        s = s.replace("がなどの", "が")
        return s.trim()
    }

    /** 文字数表記が記事本文にもあるか（空白・括弧を除いて比べる）。 */
    private fun isInSource(match: String, sourceText: String): Boolean {
        if (sourceText.isEmpty()) return false
        val core = match.replace(Regex("[\\s　（()）\\[\\]【】]"), "")
        val source = sourceText.replace(Regex("[\\s　]"), "")
        return core.isNotEmpty() && core in source
    }

    /**
     * 文単位に分け、演出・指示文らしい文だけを落とす。
     * 鉤括弧の中の句点でも分割されるが、通常の台詞はそのまま再結合され、
     * 演出指示は前後の断片とも判定に掛かって落ちる。
     */
    private fun dropMetaSentences(text: String): String {
        val sentences = Regex("[^。！？!?]+[。！？!?]?").findAll(text).map { it.value }.toList()
        if (sentences.isEmpty()) return text
        return sentences.filterNot { isMetaSentence(it) }.joinToString("")
    }

    /**
     * 名詞が抜けて文法的に壊れた文だけを落とす。
     * 小さいモデルは主語・目的語の名詞を落として助詞だけ残すことがある。
     * 正当な言い回し（そのやり方、の順に、のちほど等）は壊さない。
     * 全文が壊れている場合は元のまま返し、行ごとの判定に委ねる。
     */
    private fun dropBrokenSentences(text: String): String {
        val sentences = Regex("[^。！？!?]+[。！？!?]?").findAll(text).map { it.value }.toList()
        if (sentences.size <= 1) {
            return if (sentences.any { isBrokenSentence(it) }) "" else text
        }
        val kept = sentences.filterNot { isBrokenSentence(it) }
        return if (kept.isEmpty()) text else kept.joinToString("")
    }

    private fun isBrokenSentence(sentence: String): Boolean {
        val t = sentence.trim()
        if (t.isEmpty()) return true
        // 「のや設備」型: 名詞が抜けて「のや」+漢字名詞になっている
        // （「そのやり方」は のや+ひらがな なので当たらない）
        if (Regex("のや[一-鿿]").containsMatchIn(t)) return true
        // 「にの情報」「そうにの」型: 助詞の直後に「の」+漢字
        if (Regex("[にをがへ]の[一-鿿]").containsMatchIn(t)) return true
        // 「本当にだった」「でだった」型: 副詞・助詞の直後に「だった」
        if (Regex("[にで]だった").containsMatchIn(t)) return true
        // 文頭・読点直後の「の」+漢字+助詞（主語が抜けた形）。
        // 「の順に」「のちほど」等の正当な言い回しは除く。
        val validNo = listOf("順", "上", "後", "前", "間", "他", "通", "為", "様", "儘", "程", "癖", "所為", "陰")
        val m = Regex("(?:^|、)の([一-鿿]{1,4}?)(?:が|は|を|に|へ|も)").find(t)
        if (m != null && validNo.none { m.groupValues[1].startsWith(it) }) return true
        return false
    }

    /** 1文が演出・指示文（裏台本）らしいかどうか。 */
    private fun isMetaSentence(sentence: String): Boolean {
        val t = sentence.trim()
        if (t.isEmpty()) return true
        // 台本の構成そのものに言及する文は台詞ではない
        val strongMeta = listOf(
            "最後の行", "次の行", "前の行", "この行", "行目", "台本", "台詞",
            "文字数", "演出指示", "裏台本", "揃って黙", "揃って沈黙"
        )
        if (strongMeta.any { it in t }) return true
        // 2人を並べて三人称で説明する文（「ダイチ・アカリ…」等）は演出指示
        if (Regex("(ダイチ|アカリ)[・と](ダイチ|アカリ)").containsMatchIn(t)) return true
        // 「二人」が黙る・揃う・準備する等の進行説明
        if ("二人" in t && listOf("黙", "沈黙", "揃って", "準備を整え", "顔を見合わせ", "うなずき合")
                .any { it in t }
        ) return true
        // 揃って何かする進行説明
        if ("揃って" in t && listOf("黙", "沈黙", "準備", "言", "唱").any { it in t }) return true
        // 次の台詞へ向けた準備の説明
        if ("準備を整え" in t && listOf("ダイチ", "アカリ", "二人", "揃って", "向けて")
                .any { it in t }
        ) return true
        // 文頭で話者を三人称の主語にして動作を説明する文
        // （「アカリはどう思う？」のような呼びかけは動作語が無いので残る）
        if (Regex("^(ダイチ|アカリ)(は|が|も)?[、 ]").containsMatchIn(t) &&
            listOf("黙", "沈黙", "うなず", "笑っ", "笑い", "見つめ", "準備を整え", "向けて", "間を置")
                .any { it in t }
        ) return true
        // 鉤括弧の後ろに続く演出の断片（「」と揃って黙り、…」等）
        if (t.startsWith("」") &&
            listOf("揃って", "黙", "沈黙", "準備を整え", "うなず", "笑", "向けて")
                .any { it in t }
        ) return true
        return false
    }
}

/**
 * ラジオ台本のテンプレート部品。
 * 記事の紹介は原則ローカルLLM（LlmSummarizer）が本文から生成し、
 * 取れない場合のフォールバックとして forItem を使う。
 */
object ScriptBuilder {

    const val HOST_M = 0
    const val HOST_F = 1

    private val reactions = listOf(
        "これは気になりますね。",
        "続報にも注目です。",
        "要チェックですね。",
        "なるほど、そういう動きがあるんですね。",
        "あとで詳しく読んでおきたいニュースです。",
        "これは押さえておきたいところです。"
    )

    fun opening(): List<Segment> = listOf(
        Segment(HOST_M, "こんにちは。AIお好みパーソナルラジオの時間です。パーソナリティのダイチです。"),
        Segment(HOST_F, "アカリです。今日も、CHATNOIRニュースの新着を拾ってお届けします。")
    )

    fun closing(): List<Segment> = listOf(
        Segment(HOST_M, "今日のニュースは以上です。"),
        Segment(HOST_F, "以上、AIお好みパーソナルラジオでした。また次回お会いしましょう。")
    )

    fun themeIntro(theme: String, first: Boolean = false): Segment =
        if (first) {
            Segment(HOST_F, "それでは、はじめに${theme}ニュースです。")
        } else {
            Segment(HOST_F, "続いては、${theme}のニュースです。")
        }

    fun emptyNotice(): List<Segment> = listOf(
        Segment(HOST_M, "すみません、今回は新しいニュースを取得できませんでした。通信環境を確認して、もう一度お試しください。"),
        Segment(HOST_F, "以上、AIお好みパーソナルラジオでした。")
    )

    /** テンプレートによる記事紹介（LLMが使えないときのフォールバック）。 */
    fun forItem(item: RadioItem, reactionIndex: Int): List<Segment> {
        val segments = mutableListOf<Segment>()
        segments += Segment(HOST_M, "『${item.news.title}』。")
        if (item.news.source.isNotEmpty()) {
            segments += Segment(HOST_M, "${item.news.source}が報じています。")
        }
        segments += Segment(HOST_F, reactions[reactionIndex % reactions.size])
        return segments
    }

    /** 全記事をテンプレートだけで組み立てる（従来方式）。 */
    fun build(items: List<RadioItem>): List<Segment> {
        if (items.isEmpty()) return emptyNotice()
        val segments = mutableListOf<Segment>()
        segments += opening()
        var reactionIndex = 0
        var currentTheme: String? = null
        for (item in items) {
            if (item.channelName != currentTheme) {
                currentTheme = item.channelName
                segments += themeIntro(item.channelName)
            }
            segments += forItem(item, reactionIndex)
            reactionIndex++
        }
        segments += closing()
        return segments
    }
}
