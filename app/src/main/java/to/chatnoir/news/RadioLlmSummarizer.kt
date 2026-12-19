package to.chatnoir.news

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.LogSeverity
import com.google.ai.edge.litertlm.SamplerConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
* LiteRT-LM 上の sarashina2.2-1b-instruct-v0.1（int4）で、記事本文を2人の掛け合い台本に変換する。
* モデルは初回に Hugging Face から端末へダウンロードする（約906MB）。
* sarashinaは日本語向けに学習されたLlama型モデルで、thinkingチャネルを持たない。
* 失敗時は null を返し、呼び出し側はテンプレート台本にフォールバックする。
*/
class LlmSummarizer(context: Context) {

private val appContext = context.applicationContext
private var engine: Engine? = null
/** 生成・初期化・バックエンド切替を直列化し、端末を圧迫しないためのロック。 */
private val engineLock = Any()
/** LLM専用の単一スレッド。生成を並行させず、UI/TTS用のコアを残す。 */
private val llmDispatcher = Executors.newSingleThreadExecutor { r ->
Thread(r, "radio-llm").apply { priority = Thread.NORM_PRIORITY - 1 }
}.asCoroutineDispatcher()

/** 直近の失敗理由（画面ログで原因を追えるようにするための診断情報）。 */
@Volatile
var lastError: String? = null
private set

/** 初期化に成功したバックエンド名（"GPU" / "CPU"）。未初期化は null。 */
@Volatile
var backendName: String? = null
private set

companion object {
private const val MODEL_URL =
"https://huggingface.co/litert-community/sarashina2.2-1b-instruct-v0.1/resolve/main/sarashina2.2-1b-instruct-v0.1_int4.litertlm"
private const val MODEL_FILE_NAME = "sarashina2.2-1b-int4.litertlm"
private const val MODEL_MIN_BYTES = 850_000_000L
private const val MAX_DIALOGUE_LINES = 8

private val SYSTEM_INSTRUCTION = """
あなたはラジオ番組の台本作家です。ニュース記事を、パーソナリティ2人の掛け合いで紹介する台本を書きます。
ダイチは落ち着いた男性の解説役で、時々軽口も言います。アカリは明るい女性で、好奇心旺盛に質問したり率直な感想を言ったりします。
2人が本当に会話しているように、相槌・言い換え・感想を交えて自然な流れにしてください。聞き手が記事を読まなくても内容が分かることが大切です。

台本の例:
ダイチ：最初のニュースです。東北新幹線に新型車両が入るそうで、来年の春から走り始めます。
アカリ：新型ですか。今の車両と何が違うんですか？
ダイチ：一番大きいのは速さで、最高速度が320キロに上がるんです。盛岡まであと10分短くなる計算ですね。
アカリ：10分は大きいですね。通勤の人も助かります。
ダイチ：あと、車内が静かになるのも売りだそうです。揺れを抑える装置が新しくなったとか。
アカリ：静かだと寝過ごしそうで怖いですけど、速くて静かで値段そのままなら文句なしですね。
""".trimIndent()

private val KEYPOINTS_INSTRUCTION = """
あなたはニュース編集者です。記事から事実だけを抜き出すのが仕事です。感想や推測は書かないでください。
""".trimIndent()
}

private fun modelFile(): File =
File(appContext.filesDir, "models/$MODEL_FILE_NAME")

fun isModelReady(): Boolean {
val f = modelFile()
return f.exists() && f.length() > MODEL_MIN_BYTES
}

/** モデルをダウンロードする。進捗は 0-100 のパーセントで通知する。 */
suspend fun downloadModel(onProgress: (Int) -> Unit): Boolean = withContext(Dispatchers.IO) {
val target = modelFile()
target.parentFile?.mkdirs()
val part = File(target.parentFile, "$MODEL_FILE_NAME.part")
try {
val conn = URL(MODEL_URL).openConnection() as HttpURLConnection
conn.connectTimeout = 30000
conn.readTimeout = 60000
conn.instanceFollowRedirects = true
conn.setRequestProperty("User-Agent", "ChatnoirNews/1.0 (Android)")
val total = conn.contentLengthLong
conn.inputStream.use { input ->
part.outputStream().use { output ->
val buffer = ByteArray(256 * 1024)
var downloaded = 0L
var lastPercent = -1
while (true) {
val read = input.read(buffer)
if (read < 0) break
output.write(buffer, 0, read)
downloaded += read
if (total > 0) {
val percent = (downloaded * 100 / total).toInt()
if (percent!= lastPercent) {
lastPercent = percent
withContext(Dispatchers.Main) { onProgress(percent)}
}
}
}
}
}
conn.disconnect()
if (part.length() > MODEL_MIN_BYTES) {
part.renameTo(target)
isModelReady()
} else {
part.delete()
false
}
} catch (e: Exception) {
part.delete()
false
}
}

/**
* エンジンを初期化する（モデル読み込みに数秒かかるためバックグラウンドで呼ぶ）。
* sarashina int4はGPU向きのためまずGPUで試すが、初期化が通っても生成時に
* OpenCL不在で失敗する実機があるため、短いテスト生成まで通った場合だけGPUを採用する。
* OpenCLライブラリが見当たらない端末では最初からCPUにする。
* CPUはスレッド数を絞り、端末操作を圧迫しないようにする。
*/
suspend fun initialize(): Boolean = withContext(llmDispatcher) {
synchronized(engineLock) {
if (engine != null) return@synchronized true
if (!isModelReady()) return@synchronized false
Engine.setNativeMinLogSeverity(LogSeverity.ERROR)
var gpuError: String? = null
if (hasOpenClLibrary()) {
gpuError = tryBackendLocked("GPU")
if (engine != null) return@synchronized true
} else {
gpuError = "OpenCLライブラリが見つからないためGPUを試行しませんでした"
}
val cpuError = tryBackendLocked("CPU")
if (engine != null) {
lastError = "GPUが使えないためCPUで動作: $gpuError"
return@synchronized true
}
lastError = "初期化失敗（GPU: $gpuError / CPU: $cpuError）"
false
}
}

/** OpenCL共有ライブラリの有無を標準的な配置場所で確認する。 */
private fun hasOpenClLibrary(): Boolean {
val dirs = listOf(
"/vendor/lib64", "/system/vendor/lib64", "/system/lib64",
"/vendor/lib", "/system/vendor/lib", "/system/lib",
"/odm/lib64", "/odm/lib"
)
return dirs.any { File(it, "libOpenCL.so").exists() }
}

/**
* 指定バックエンドでエンジンを作り、短いテスト生成まで行う。
* 成功時は engine/backendName を設定して null、失敗時は理由を返す（engineLock保持前提）。
*/
private fun tryBackendLocked(name: String): String? {
var created: Engine? = null
return try {
val backend = if (name == "GPU") Backend.GPU()
else Backend.CPU(threadCount = cpuThreadCount())
val config = EngineConfig(
modelPath = modelFile().absolutePath,
backend = backend,
maxNumTokens = 4096,
cacheDir = appContext.cacheDir.absolutePath
)
created = Engine(config)
created.initialize()
// 初期化成功だけでは生成可否が分からない実機があるため、必ず実生成で確認する
val warmupError = warmupLocked(created)
if (warmupError != null) throw IllegalStateException(warmupError)
engine = created
backendName = name
null
} catch (e: Exception) {
try { created?.close() } catch (ignored: Exception) {}
"${e.javaClass.simpleName}: ${e.message}"
}
}

/** CPU生成スレッド数。コアを全部使わず、最大4に絞る。 */
private fun cpuThreadCount(): Int =
(Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)

/** 短いテスト生成。失敗したら理由、成功したら null。 */
private fun warmupLocked(eng: Engine): String? {
var conversation: com.google.ai.edge.litertlm.Conversation? = null
return try {
conversation = eng.createConversation(
ConversationConfig(
samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0, seed = 1),
maxOutputToken = 4
)
)
conversation.sendMessage("こんにちは")
null
} catch (e: Exception) {
"テスト生成失敗: ${e.javaClass.simpleName}: ${e.message}"
} finally {
try { conversation?.close() } catch (ignored: Exception) {}
}
}

/**
* 生成中にGPUが失敗した場合にCPUへ切り替える（engineLock保持前提）。
* 成功したら true。以降の生成はCPUで行い、GPUの失敗を繰り返さない。
*/
private fun switchToCpuLocked(reason: String): Boolean {
try { engine?.close() } catch (ignored: Exception) {}
engine = null
backendName = null
val cpuError = tryBackendLocked("CPU")
return if (engine != null) {
lastError = "GPU生成失敗のためCPUへ切替: $reason"
true
} else {
lastError = "GPU生成失敗（$reason）後、CPU切替も失敗: $cpuError"
false
}
}

/**
* 記事1本分の掛け合い台本を生成する。会話は記事ごとに作り直して文脈を持ち越さない。
* 先に要点を抽出してから台本化する2段階方式で、要点抽出に失敗したら1段階で台本化する。
* 生成できなければ null。
*/
suspend fun generateDialogue(
item: RadioItem,
bodyText: String,
prevTitle: String? = null
): List<Segment>? = withContext(llmDispatcher) {
synchronized(engineLock) {
if (engine == null) return@withContext null
// シードを記事ごとに変える。固定シードだと生成の言い回しが毎回同じ型に収束し、
// 記事が変わっても同じフレーズの繰り返しに聞こえるため。
val seed = (item.news.title.hashCode() and Int.MAX_VALUE) % 100000
val keyPoints = extractKeyPoints(item, bodyText, seed)
val prompt = buildDialoguePrompt(item, bodyText, keyPoints, prevTitle)
val text = runGeneration(SYSTEM_INSTRUCTION, prompt, temperature = 0.7, maxOutputToken = 460, seed = seed + 1)
?: return@withContext null
val parsed = parseDialogue(text)
if (parsed == null) {
lastError = "出力形式不一致（${text.length}文字）: " +
text.replace("\n", " ").take(80)
}
parsed
}
}

/** 1回分の生成を行う（会話を作って送って閉じる）。失敗時は null で lastError に理由を残す。 */
private fun runGeneration(
systemInstruction: String,
prompt: String,
temperature: Double,
maxOutputToken: Int,
seed: Int
): String? {
val eng = engine ?: return null
var conversation: com.google.ai.edge.litertlm.Conversation? = null
return try {
conversation = eng.createConversation(
ConversationConfig(
systemInstruction = Contents.of(systemInstruction),
samplerConfig = SamplerConfig(topK = 40, topP = 0.9, temperature = temperature, seed = seed),
maxOutputToken = maxOutputToken
)
)
val response = conversation.sendMessage(prompt)
response.contents.contents
.filterIsInstance<Content.Text>()
.joinToString("") { it.text }
} catch (e: Exception) {
val reason = "${e.javaClass.simpleName}: ${e.message}"
// GPUで生成に失敗したら、その場でCPUへ切り替えて1回だけ再試行する。
// 以降はCPU固定になるため、記事ごとにGPU失敗を繰り返さない。
try { conversation?.close() } catch (ignored: Exception) {}
conversation = null
if (backendName == "GPU" && switchToCpuLocked(reason)) {
return runGeneration(systemInstruction, prompt, temperature, maxOutputToken, seed)
}
lastError = "生成失敗: $reason"
null
} finally {
try {
conversation?.close()
} catch (e: Exception) {
// クローズ失敗は無視する
}
}
}

/** 記事の要点を事実だけ3つまで抜き出す。失敗したら null（台本生成は本文だけで行う）。 */
private fun extractKeyPoints(item: RadioItem, bodyText: String, seed: Int): List<String>? {
// 要点抽出は冒頭だけ読めば足りることが多く、生成時間短縮のため入力を絞る
val prompt = """
次のニュース記事の要点を、事実だけ3つ、箇条書きで抜き出してください。

タイトル: ${item.news.title}

${bodyText.take(800)}

条件:
- 各行は「・」で始め、1行に1つの事実だけを書くこと
- 数字や固有名詞を優先すること
- 1行40文字以内にすること
- 記事に書かれていないことは書かないこと
- 箇条書き以外の文章は書かないこと
""".trimIndent()
val text = runGeneration(KEYPOINTS_INSTRUCTION, prompt, temperature = 0.3, maxOutputToken = 120, seed = seed)
?: return null
val points = text.lines()
.map { it.trim().trimStart('・', '-', ' ', '　').trim() }
.filter { it.length in 8..60 }
.take(3)
return if (points.size >= 2) points else null
}

private fun buildDialoguePrompt(
item: RadioItem,
bodyText: String,
keyPoints: List<String>?,
prevTitle: String?
): String {
val sourceLine = if (item.news.source.isNotEmpty()) "\n${item.news.source}" else ""
val pointsBlock = if (keyPoints != null) {
"\n【要点】\n" + keyPoints.joinToString("\n") { "・$it" } + "\n"
} else {
""
}
// 要点が取れているときは本文は裏付け用なので短くし、生成時間を稼ぐ
val bodyForPrompt = if (keyPoints != null) bodyText.take(700) else bodyText.take(1200)
val prevBlock = if (!prevTitle.isNullOrEmpty()) {
"\n（前の話題は「$prevTitle」。関連がある場合だけ、冒頭で軽く触れてよい。無関係なら触れないこと）\n"
} else {
""
}
return """
次のニュース記事について、2人の掛け合いの台本を書いてください。

${item.news.title}$sourceLine
$pointsBlock
【本文】
$bodyForPrompt
$prevBlock
条件:
- 次の6行構成を厳密に守ること（会話のキャッチボールが目的。順番と役割を変えないこと）:
  1行目 ダイチ：ニュースの紹介。何が起きたかを具体的に言う
  2行目 アカリ：内容についての具体的な質問を1つ（数字・理由・違いなど、本文から答えられること）
  3行目 ダイチ：2行目の質問への直接の答え。本文の事実で答える
  4行目 アカリ：3行目の答えを受けた感想か、自分の言葉での言い換え
  5行目 ダイチ：まだ触れていない、もう1つの事実の補足（別の事実が本文にない場合は、5・6行目を作らず4行で終えること。無理に言い換えて埋めないこと）
  6行目 アカリ：締めの一言（5行目を作った場合のみ）
- 話者は必ず交互にすること。同じ話者が2行続くのは禁止
- アカリの質問にダイチが答えていない台本は禁止。質問と無関係な話題を始めないこと
- 同じ内容を言い換えて繰り返さないこと。同じ相槌や感想の言い回しを2回以上使わないこと
- 要点と本文の具体的な内容（数字や固有名詞を2つ以上）を、会話の中で自然に触れること。タイトルの言い換えだけで済ませないこと
- 「〜だそうです」「〜とのことです」のような伝聞調を繰り返さないこと
- 本文と要点に書かれていない事実は絶対に作らないこと。特に、勝敗・所属・数字を推測で書かないこと
- 日本語だけで書くこと。外国語の単語を混ぜないこと
- 台本以外の文章（前置き、説明、見出し、箇条書き）は書かないこと
- 話者名は「ダイチ：」「アカリ：」とだけ書き、** のような装飾記号を付けないこと
""".trimIndent()
}

/** モデル出力を台本セグメントに変換する。形式が崩れていたら null。 */
private fun parseDialogue(raw: String): List<Segment>? {
val withoutThink = raw.replace("<think>[\\s\\S]*?</think>".toRegex(), "")
// モデルは話者名を **ダイチ** のように太字で出すことがあるので、強調記号を先に除く。
// また改行なしで話者が切り替わる出力にも耐えるよう、行単位ではなく
// 話者マーカーの位置で本文を分割する。
// 実機で **ダイチ** : 〜 **アカリ** : 〜 のMarkdown太字＋半角コロン形式が返り、
// 受け付けられなかった。太字・見出し・引用等の装飾記号を除き、
// 【ダイチ】[アカリ]（ダイチ）ダイチ「〜」行頭の「ダイチ 〜」など
// 話者表記の揺れをすべて「ダイチ：」形式へ寄せてから分割する。
var flat = withoutThink.replace("*", "").replace("`", "")
flat = flat.replace(Regex("(?m)^[ \\t　]*[#>]\\s*"), "")
flat = flat.replace(Regex("[【\\[（(](ダイチ|アカリ)[】\\]）)]\\s*[：:]?"), "$1：")
flat = flat.replace(Regex("(ダイチ|アカリ)\\s*[「『]"), "$1：")
flat = flat.replace(Regex("(?m)^([ \\t　]*[-・]?[ \\t　]*)(ダイチ|アカリ)[ \\t　]+(?![：:])"), "$1$2：")
val marker = Regex("(ダイチ|アカリ)\\s*[：:]")
val matches = marker.findAll(flat).toList()
val parsed = mutableListOf<Segment>()
for ((index, match) in matches.withIndex()) {
val speaker = if (match.groupValues[1] == "ダイチ") ScriptBuilder.HOST_M else ScriptBuilder.HOST_F
val bodyStart = match.range.last + 1
val bodyEnd = matches.getOrNull(index + 1)?.range?.first ?: flat.length
val cleaned = flat.substring(bodyStart, bodyEnd)
.replace(Regex("(?m)^[ \\t　]*\\d+[.．、][ \\t　]*"), "")
.trim().trimStart('-', '・', ' ', '　', '「', '『', '：', ':').trim()
.trimEnd('」', '』').trim()
if (cleaned.length >= 2) {
parsed += Segment(speaker, cleaned.take(280))
}
if (parsed.size >= MAX_DIALOGUE_LINES + 2) break
}
// 会話として成立させるための整形:
// - 既出の行と内容がほぼ同じ行は落とす（言い換えの繰り返し対策）
// - 同じ話者が続いたら後ろの行を落とし、話者の交互を強制する（キャッチボール対策）
val segments = mutableListOf<Segment>()
for (seg in parsed) {
if (segments.any { isNearDuplicate(it.text, seg.text) }) continue
if (segments.lastOrNull()?.speaker == seg.speaker) continue
segments += seg
if (segments.size >= MAX_DIALOGUE_LINES) break
}
// 締めはアカリの行にしたいので、最後がダイチなら落とす（短い台本はそのまま使う）
while (segments.size > 4 && segments.last().speaker == ScriptBuilder.HOST_M) {
segments.removeAt(segments.lastIndex)
}
// 実機では2〜3行・質問なしの短い掛け合いが返り、旧条件（4行以上・80文字以上・
// 質問→回答必須）で弾かれてテンプレート紹介に落ちていた。内容のある掛け合いなら
// 短くても台本として使う方がよいので、両話者がいて合計40文字以上あれば受け付ける。
val totalChars = segments.sumOf { it.text.length}
val hasBothSpeakers = segments.any { it.speaker == ScriptBuilder.HOST_M } &&
segments.any { it.speaker == ScriptBuilder.HOST_F }
return if (segments.size >= 2 && totalChars >= 40 && hasBothSpeakers) segments else null
}

/** 句読点と空白を除いて正規化する（重複判定用）。 */
private fun normalizeForCompare(s: String): String =
s.filter { !it.isWhitespace() && it !in "、。！？・「」『』（）【】…ー~〜" }

/**
 * 2文がほぼ同じ内容か判定する。言い換えの繰り返しは言い回しが変わるため、
 * バイグラムの重なりに加えて、8文字以上の共通部分文字列がある場合も重複とみなす。
 */
private fun isNearDuplicate(a: String, b: String): Boolean {
val na = normalizeForCompare(a)
val nb = normalizeForCompare(b)
if (na.length < 2 || nb.length < 2) return a == b
fun bigrams(s: String): Set<String> =
(0 until s.length - 1).map { s.substring(it, it + 2) }.toSet()
val setA = bigrams(na)
val setB = bigrams(nb)
val overlap = setA.intersect(setB).size
if (overlap.toDouble() / minOf(setA.size, setB.size) >= 0.65) return true
return longestCommonSubstringLength(na, nb) >= 8
}

/** 2文字列の最長共通部分文字列の長さ（台本の行同士の比較用に単純なDPで十分）。 */
private fun longestCommonSubstringLength(a: String, b: String): Int {
if (a.isEmpty() || b.isEmpty()) return 0
var prev = IntArray(b.length + 1)
var best = 0
for (i in 1..a.length) {
val cur = IntArray(b.length + 1)
for (j in 1..b.length) {
if (a[i - 1] == b[j - 1]) {
cur[j] = prev[j - 1] + 1
if (cur[j] > best) best = cur[j]
}
}
prev = cur
}
return best
}

fun close() {
synchronized(engineLock) {
try {
engine?.close()
} catch (e: Exception) {
// 二重クローズ等は無視する
}
engine = null
backendName = null
}
}
}
