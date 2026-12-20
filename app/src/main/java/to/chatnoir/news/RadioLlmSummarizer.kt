package to.chatnoir.news

import android.content.Context
import android.os.StatFs
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.LogSeverity
import com.google.ai.edge.litertlm.SamplerConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.coroutineContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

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
private val llmExecutor = Executors.newSingleThreadExecutor { r ->
Thread(r, "radio-llm").apply { priority = Thread.NORM_PRIORITY - 1 }
}
private val llmDispatcher = llmExecutor.asCoroutineDispatcher()

/**
 * 番組セッション番号。停止・再開のたびに進める。
 * ネイティブ生成（sendMessage）は途中で止められないため、停止後は
 * 要点抽出→台本生成の次の段階へ進まず、結果も捨てることで
 * 停止後も生成が続いて端末を圧迫し続けるのを防ぐ。
 */
private val sessionId = AtomicInteger(0)

/** close() 済みかどうか。閉じた後の初期化・生成は行わない。 */
@Volatile
private var closed = false

/** 新しい番組セッションを開始し、その番号を返す。古いセッションの生成結果は捨てられる。 */
fun newSession(): Int = sessionId.incrementAndGet()

/** 進行中の生成を無効化する（停止時に呼ぶ）。現在のネイティブ生成自体は止められないが、次の段階へ進まない。 */
fun cancelGeneration() {
sessionId.incrementAndGet()
}

private fun isSessionActive(session: Int): Boolean = !closed && sessionId.get() == session

/** 直近の失敗理由（画面ログで原因を追えるようにするための診断情報）。 */
@Volatile
var lastError: String? = null
private set

/** 初期化に成功したバックエンド名（"GPU" / "CPU"）。未初期化は null。 */
@Volatile
var backendName: String? = null
private set

companion object {
// 上流でファイルが差し替わってもハッシュ検証と食い違わないよう、
// 取得先は main ではなく検証済みリビジョンに固定する。
// サイズとSHA-256は同リビジョンの litertlm_manifest.json の値。
private const val MODEL_URL =
"https://huggingface.co/litert-community/sarashina2.2-1b-instruct-v0.1/resolve/13bf905d59041e0318a7458ee3e8d8632b31f443/sarashina2.2-1b-instruct-v0.1_int4.litertlm"
private const val MODEL_FILE_NAME = "sarashina2.2-1b-int4.litertlm"
private const val MODEL_EXPECTED_BYTES = 905_641_984L
private const val MODEL_SHA256 =
"6a68623f3e461508c92c436b48a38d5d13b27d177eeb79aebb93b24823a3026d"
// ダウンロード後に端末が満杯にならないよう、モデル本体に加えて確保しておく余裕
private const val MODEL_FREE_SPACE_MARGIN_BYTES = 100_000_000L
private const val MAX_DIALOGUE_LINES = 8

private val SYSTEM_INSTRUCTION = """
あなたはラジオ番組の台本作家です。ニュース記事を、パーソナリティ2人の掛け合いで紹介する台本を書きます。
ダイチは落ち着いた男性の解説役で、時々軽口も言います。アカリは明るい女性で、好奇心旺盛に質問したり率直な感想を言ったりします。
2人が本当に会話しているように、相槌・言い換え・感想を交えて自然な流れにしてください。聞き手が記事を読まなくても内容が分かることが大切です。
台本は日本語のみで書いてください。英単語や外国語の断片を混ぜないでください（例: ever、eerie、news、by、on、it、go のような英単語は、1〜2文字の前置詞や代名詞も含めて使わず、日本語に言い換えること。Indeed、Specifically のような英語の接続詞も禁止です）。固有名詞・型番・略称として必要な英字だけは例外です。
話者名はカタカナで正確に「ダイチ：」「アカリ：」と書いてください。ローマ字を混ぜた表記（アkari、ダichi など）は禁止です。

話すのは、渡された記事の内容だけです。他のニュースや別の出来事の話題を持ち込まないでください。記事に登場しない固有名詞や数字を出さないでください。
1行は40〜90文字程度に抑え、ダイチとアカリの分量をほぼ同じにしてください。ダイチだけ長く説明したり、アカリが短い相槌だけで終わったりしないでください。
括弧記号（（）や()）は一切使わないでください。（笑顔で）（うなずきながら）のようなト書き・動作や表情の説明は書かず、補足・言い換え・台詞の続きも括弧の中に入れず、すべて台詞の本文に書いてください。括弧書きを取り除くと意味が欠けるような書き方は禁止です。書くのは2人の台詞だけです。最後の行まで文を途中で切らず、必ず「。」か「？」で終えてください。
文字数の目安はあくまで指示です。「約N文字」のような文字数表記や、行数・構成の説明を台本の中に書かないでください。2人の動きや進行を説明する演出・指示文も書かないでください。出力するのは、読み上げられる台詞そのものだけです。
""".trimIndent()

private val KEYPOINTS_INSTRUCTION = """
あなたはニュース編集者です。記事から事実だけを抜き出すのが仕事です。感想や推測は書かないでください。
""".trimIndent()
}

private fun modelFile(): File =
File(appContext.filesDir, "models/$MODEL_FILE_NAME")

fun isModelReady(): Boolean {
val f = modelFile()
// サイズが正式な値と一致するものだけを使う。途中まで・余分に書かれた
// ファイルをエンジンに渡して初期化失敗を繰り返さないため。
return f.exists() && f.length() == MODEL_EXPECTED_BYTES
}

/**
* モデルをダウンロードする。進捗は 0-100 のパーセントで通知する。
* 開始前に空き容量を確認し、受信しながらSHA-256を計算して、
* サイズとハッシュが正式な値と一致した場合だけ本ファイルへ置き換える。
* 失敗理由は lastError に残す（画面ログで原因が分かるように）。
*/
suspend fun downloadModel(onProgress: (Int) -> Unit): Boolean = withContext(Dispatchers.IO) {
val target = modelFile()
target.parentFile?.mkdirs()
val part = File(target.parentFile, "$MODEL_FILE_NAME.part")
try {
// 約906MBを書き始めてから容量不足で落ちないよう、先に空きを確認する。
// 既存の不完全なモデルがある場合は、置き換えで空く分も見込む。
val existingBytes = if (target.exists()) target.length() else 0L
val requiredBytes = MODEL_EXPECTED_BYTES + MODEL_FREE_SPACE_MARGIN_BYTES - existingBytes
val availableBytes = StatFs(appContext.filesDir.absolutePath).availableBytes
if (availableBytes < requiredBytes) {
lastError = "AIモデルのダウンロードに必要な空き容量が足りません" +
"（必要 約${requiredBytes / 1_000_000}MB / 空き 約${availableBytes / 1_000_000}MB）"
return@withContext false
}
val conn = URL(MODEL_URL).openConnection() as HttpURLConnection
conn.connectTimeout = 30000
conn.readTimeout = 60000
conn.instanceFollowRedirects = true
conn.setRequestProperty("User-Agent", "ChatnoirNews/1.0 (Android)")
val total = conn.contentLengthLong
if (total > 0 && total != MODEL_EXPECTED_BYTES) {
conn.disconnect()
lastError = "AIモデルのサイズが想定と違うため中止しました（$total バイト）"
return@withContext false
}
val digest = MessageDigest.getInstance("SHA-256")
conn.inputStream.use { input ->
part.outputStream().use { output ->
val buffer = ByteArray(256 * 1024)
var downloaded = 0L
var lastPercent = -1
while (true) {
// 停止（キャンセル）されたらダウンロードを続けない
coroutineContext.ensureActive()
val read = input.read(buffer)
if (read < 0) break
output.write(buffer, 0, read)
digest.update(buffer, 0, read)
downloaded += read
if (downloaded > MODEL_EXPECTED_BYTES) {
throw IllegalStateException("受信サイズが想定を超えました")
}
val percent = (downloaded * 100 / MODEL_EXPECTED_BYTES).toInt()
if (percent != lastPercent) {
lastPercent = percent
withContext(Dispatchers.Main) { onProgress(percent) }
}
}
}
}
conn.disconnect()
val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
when {
part.length() != MODEL_EXPECTED_BYTES -> {
val receivedBytes = part.length()
part.delete()
lastError = "AIモデルのダウンロードが途中で終わりました（$receivedBytes バイト）"
false
}
sha256 != MODEL_SHA256 -> {
part.delete()
lastError = "AIモデルのハッシュが一致しないため破棄しました"
false
}
else -> {
// 検証を通ったものだけを本ファイルにする。不完全な既存ファイルは置き換える。
if (target.exists()) target.delete()
if (part.renameTo(target) && isModelReady()) {
lastError = null
true
} else {
part.delete()
lastError = "AIモデルの保存に失敗しました"
false
}
}
}
} catch (e: CancellationException) {
// キャンセルを握り潰すと停止後も番組処理が続いてしまうため、そのまま投げる
part.delete()
throw e
} catch (e: Exception) {
part.delete()
lastError = "AIモデルのダウンロード失敗: ${e.javaClass.simpleName}: ${e.message}"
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
if (closed) return@synchronized false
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
session: Int = sessionId.get()
): List<Segment>? = withContext(llmDispatcher) {
synchronized(engineLock) {
if (engine == null || !isSessionActive(session)) return@withContext null
// シードを記事ごとに変える。固定シードだと生成の言い回しが毎回同じ型に収束し、
// 記事が変わっても同じフレーズの繰り返しに聞こえるため。
val seed = (item.news.title.hashCode() and Int.MAX_VALUE) % 100000
val keyPoints = extractKeyPoints(item, bodyText, seed)
// 要点抽出の間に停止されていたら、台本生成へ進まない
if (!isSessionActive(session)) return@withContext null
// 実機で、前の記事（世論調査）の数字や話題が次の記事の台本へ
// 繰り返し混入する症状が出た。小さいモデルはプロンプトだけでは
// 止まらないため、生成後に「タイトルの語が台本に出るか」を検証し、
// 外れていたら温度を下げ・要点なしで1回だけ作り直す。
// それでも外れたらテンプレート紹介に落とす（混ざった台本より安全）。
for (attempt in 0..1) {
val prompt = buildDialoguePrompt(item, bodyText, if (attempt == 0) keyPoints else null)
// 上限が小さいとダイチの長い台詞で枠を使い切り、最後の行（アカリ）が
// 文の途中で切れる。1行の長さをプロンプトで抑えたうえで上限にも余裕を持たせる。
val text = runGeneration(
SYSTEM_INSTRUCTION, prompt,
temperature = if (attempt == 0) 0.6 else 0.4,
maxOutputToken = 720, seed = seed + 1 + attempt * 7919
) ?: return@withContext null
// 生成の間に停止・再開されていたら、古い番組の台本は捨てる
if (!isSessionActive(session)) return@withContext null
val parsed = parseDialogue(text, item.news.title + "\n" + bodyText)
if (parsed != null && dialogueMatchesTitle(parsed, item.news.title)) {
return@withContext parsed
}
lastError = if (parsed == null) {
"出力形式不一致（${text.length}文字）: " + text.replace("\n", " ").take(80)
} else {
"記事と台本の話題が一致しないため作り直し: 『${item.news.title.take(24)}』"
}
}
null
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
- 他のニュースや関連記事の内容を混ぜないこと
- 箇条書き以外の文章は書かないこと
""".trimIndent()
val text = runGeneration(KEYPOINTS_INSTRUCTION, prompt, temperature = 0.3, maxOutputToken = 120, seed = seed)
?: return null
val source = item.news.title + "\n" + bodyText
val points = text.lines()
.map { it.trim().trimStart('・', '-', ' ', '　').trim() }
.filter { it.length in 8..60 }
// 要点自体に他記事の数字が混ざると台本全体が引っ張られるため、
// 記事に無い数字を含む要点は捨てる
.filter { numbersIn(it).all { n -> n in normalizedNumbers(source) } }
.take(3)
return if (points.size >= 2) points else null
}

private fun buildDialoguePrompt(
item: RadioItem,
bodyText: String,
keyPoints: List<String>?
): String {
val sourceLine = if (item.news.source.isNotEmpty()) "\n${item.news.source}" else ""
val pointsBlock = if (keyPoints != null) {
"\n【要点】\n" + keyPoints.joinToString("\n") { "・$it" } + "\n"
} else {
""
}
// 要点が取れているときは本文は裏付け用なので短くし、生成時間を稼ぐ
val bodyForPrompt = if (keyPoints != null) bodyText.take(700) else bodyText.take(1200)
return """
次のニュース記事について、2人の掛け合いの台本を書いてください。

${item.news.title}$sourceLine
$pointsBlock
【本文】
$bodyForPrompt

条件:
- 次の6行構成を厳密に守ること（会話のキャッチボールが目的。順番と役割を変えないこと）:
  1行目 ダイチ：ニュースの紹介。何が起きたかを具体的に言う
  2行目 アカリ：内容についての具体的な質問を1つ（数字・理由・違いなど、本文から答えられること）
  3行目 ダイチ：2行目の質問への直接の答え。本文の事実で答える
  4行目 アカリ：3行目の答えを受けた感想か、自分の言葉での言い換え
  5行目 ダイチ：まだ触れていない、もう1つの事実の補足（別の事実が本文にない場合は、5・6行目を作らず4行で終えること。無理に言い換えて埋めないこと）
  6行目 アカリ：締めの一言（5行目を作った場合のみ）
- 話者は必ず交互にすること。同じ話者が2行続くのは禁止
- 主語や目的語の名詞を省略しすぎないこと。「のや設備」「の安否」のように名詞が抜けて助詞だけ残る文は禁止。誰が・何がどうしたかを名詞で明示すること
- アカリの質問にダイチが答えていない台本は禁止。質問と無関係な話題を始めないこと
- 同じ内容を言い換えて繰り返さないこと。同じ相槌や感想の言い回しを2回以上使わないこと
- 要点と本文の具体的な内容（数字や固有名詞を2つ以上）を、会話の中で自然に触れること。タイトルの言い換えだけで済ませないこと
- 「〜だそうです」「〜とのことです」のような伝聞調を繰り返さないこと
- 本文と要点に書かれていない事実は絶対に作らないこと。特に、勝敗・所属・数字を推測で書かないこと
- 話すのはこの記事の内容だけにすること。他のニュース、前の話題、別の出来事を持ち込まないこと。記事に登場しない固有名詞（人名・地名・商品名など）を出さないこと
- 日本語だけで書くこと。英単語・外国語の断片を絶対に混ぜないこと（ever、eerie、news、by、on、it、go などは、1〜2文字の英単語も含めて禁止。Indeed、Specifically のような英語の接続詞も禁止。「ニュース」と書くこと）。固有名詞・型番・略称として必要な英字だけは例外
- 台本以外の文章（前置き、説明、見出し、箇条書き）は書かないこと
- 括弧記号（（）や()）は一切使わないこと。（笑顔で）（うなずきながら）（ニュースを紹介しながら）のようなト書き・動作や表情の説明は書かず、補足・言い換え・台詞の続きも括弧の中に入れず、すべて台詞の本文に書くこと。括弧書きを取り除くと意味が欠ける書き方は禁止。書くのは2人の台詞だけにすること
- 1行は40〜90文字程度にし、長くても120文字以内にすること。ダイチだけ長く説明せず、ダイチとアカリの分量をほぼ同じにすること。文字数の目安は指示として守るだけで、「約N文字」のような文字数表記を台詞の末尾などに出力しないこと
- 2人の動きや進行を説明する演出・指示文を書かないこと。書くのは読み上げられる台詞だけにすること
- アカリも短い相槌だけで終わらせず、感想や自分の言葉での言い換えを2文程度話すこと
- 最後の行まで文を途中で切らず、必ず「。」か「？」で終えること
- 話者名はカタカナで正確に「ダイチ：」「アカリ：」とだけ書き、** のような装飾記号やローマ字（アkari、ダichi など）を付けないこと
""".trimIndent()
}

/** モデル出力を台本セグメントに変換する。形式が崩れていたら null。 */
private fun parseDialogue(raw: String, sourceText: String): List<Segment>? {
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
// 話者名自体が壊れて出ることがある（実機で「アkari：Indeed,'」「アkari：確かに、…」）。
// 認識できないと前の話者の台詞に混ざってそのまま読み上げられるため、
// コロンや閉じ括弧を伴う壊れた表記を正規の話者名へ寄せる。
// 本文中の「あかり」等の一般語を壊さないよう、話者マーカーの形をしている場合だけ対象にする。
flat = flat.replace(
Regex("(?i)(?<![A-Za-z])(?:ア\\s*kari|アカ\\s*ri|aカリ|あかり|akari)(?=\\s*(?:[：:]|[】\\]）)]))"),
"アカリ"
)
flat = flat.replace(
Regex("(?i)(?<![A-Za-z])(?:ダ\\s*ichi|ダイ\\s*chi|dアイチ|だいち|daichi)(?=\\s*(?:[：:]|[】\\]）)]))"),
"ダイチ"
)
// 行頭でコロンなしの壊れた表記（「アkari 〜」）も話者として認識する
flat = flat.replace(
Regex("(?mi)^([ \\t　]*[-・]?[ \\t　]*)(?:アkari|アカri|akari)(?=[ \\t　])"),
"$1アカリ"
)
flat = flat.replace(
Regex("(?mi)^([ \\t　]*[-・]?[ \\t　]*)(?:ダichi|ダイchi|daichi)(?=[ \\t　])"),
"$1ダイチ"
)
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
// ト書きの括弧書きと、閉じ括弧のないまま切れた末尾（「（ダイチとア」等）を落とす。
// 改行も詰めて1行の台詞にする（切れた断片が改行の後に残ることがあるため）。
// 裏台本（「約50文字」のような文字数表記や演出・指示文）も落とす。
// 記事本文にある文字数表記は内容として残すため sourceText を渡す。
val cleanedJa = RadioMetaText.clean(
cutUnclosedParenthesis(stripStageDirections(cleanForeignFragments(cleaned, sourceText))),
sourceText
).replace(Regex("[ \\t　]*\\n[ \\t　]*"), "").trim()
// 例文や他記事から漏れた話題の混入対策: 記事本文に無い固有名詞を含む行は落とす
val leakedTerms = listOf("盛岡", "新幹線", "寝過ごし", "Camry", "カムリ")
if (leakedTerms.any { it in cleanedJa && it !in sourceText }) continue
// 他記事の混入は数字に一番はっきり出る（実機で世論調査の66.4%等が
// 無関係な記事の台本へ繰り返し入った）。記事に無い数字を含む行は落とす。
// 「3つ」「2人」のような1桁の数え方は言い換えで生じるため対象外。
if (numbersIn(cleanedJa).any { it !in normalizedNumbers(sourceText) }) continue
// 日本語が無く英字・記号だけの行や、英語主体になってしまった行は台詞として落とす
// （「Indeed,'」のような断片を読み上げないため。固有名詞の多い行は日本語も多いので残る）
val jpChars = cleanedJa.count { it in '぀'..'ヿ' || it in '一'..'鿿' }
val latinChars = cleanedJa.count { it in 'A'..'Z' || it in 'a'..'z' }
if (jpChars == 0) continue
if (latinChars >= 12 && latinChars > jpChars * 3 / 2) continue
if (cleanedJa.length >= 2) {
// 上限で切る場合は文の途中で切らず、最後の句点までで止める
val capped = if (cleanedJa.length > 280) trimIncompleteTail(cleanedJa.take(280)) else cleanedJa
if (capped.length >= 2) parsed += Segment(speaker, capped)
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
// 生成がトークン上限で切れると最後の行が文の途中で終わる（実機で「（ダイチとア」で
// 終了）。最後の行の不完全な末尾を切り捨て、断片しか残らなければ行ごと落とす。
if (segments.isNotEmpty()) {
val last = segments.last()
val trimmed = trimIncompleteTail(last.text)
if (trimmed.length < 10) {
segments.removeAt(segments.lastIndex)
} else if (trimmed != last.text) {
segments[segments.lastIndex] = Segment(last.speaker, trimmed)
}
}
// 実機では2〜3行・質問なしの短い掛け合いが返り、旧条件（4行以上・80文字以上・
// 質問→回答必須）で弾かれてテンプレート紹介に落ちていた。内容のある掛け合いなら
// 短くても台本として使う方がよいので、両話者がいて合計40文字以上あれば受け付ける。
val totalChars = segments.sumOf { it.text.length}
val hasBothSpeakers = segments.any { it.speaker == ScriptBuilder.HOST_M } &&
segments.any { it.speaker == ScriptBuilder.HOST_F }
return if (segments.size >= 2 && totalChars >= 40 && hasBothSpeakers) segments else null
}


/**
 * 文中の「検証対象の数字」を正規化して取り出す。
 * 小数・パーセント・2桁以上の整数が対象で、1桁の数え方は除く。
 * 全角数字と桁区切りカンマは半角・なしに寄せる。
 */
private fun numbersIn(text: String): List<String> {
val normalized = text.map { c -> if (c in '０'..'９') '0' + (c - '０') else c }.joinToString("")
return Regex("""\d[\d,]*(?:\.\d+)?%?""").findAll(normalized)
.map { it.value.replace(",", "").trimEnd('%') }
.filter { it.length >= 2 }
.toList()
}

/** 記事本文側の数字集合（照合用）。 */
private fun normalizedNumbers(sourceText: String): Set<String> = numbersIn(sourceText).toSet()

/**
 * 台本がその記事の話題を話しているかの検証。
 * タイトルから漢字・カタカナ・英字の語（2文字以上）を取り、
 * どれか1つでも台本に出れば一致とみなす。タイトルから語が取れない
 * 場合は検証不能として通す。
 */
private fun dialogueMatchesTitle(segments: List<Segment>, title: String): Boolean {
val generic = setOf("ニュース", "記事", "速報", "最新", "話題", "注目")
val keywords = Regex("[一-鿿]{2,}|[ァ-ヶー]{2,}|[A-Za-z]{2,}")
.findAll(title).map { it.value }.filter { it !in generic }.toList()
if (keywords.isEmpty()) return true
val joined = segments.joinToString("") { it.text }
return keywords.any { it in joined }
}

/**
 * 括弧書きを整理する。ト書き（（笑顔で）（うなずきながら）等）だけ除去し、
 * 台詞の続きや補足など内容を含む括弧書きは、括弧だけ外して台詞として残す。
 * 一律に除去すると意味が欠けて歯抜けになるため（実機指摘）。
 * 読み上げ側（RadioEngine）でも同じ判定を使う。
 */
private fun stripStageDirections(text: String): String = RadioParentheses.clean(text)

/**
 * 閉じ括弧のないまま終わる末尾を整理する。
 * 短い断片（生成が途中で切れたト書き「（ダイチとア」等）は切り捨てるが、
 * 台詞の内容らしい長い末尾は括弧だけ外して残す（歯抜け防止）。
 * 文の途中で切れている場合は trimIncompleteTail が句点までで止める。
 */
private fun cutUnclosedParenthesis(text: String): String {
val open = maxOf(text.lastIndexOf('（'), text.lastIndexOf('('))
if (open < 0) return text
val closeAfter = text.indexOfAny(charArrayOf('）', ')'), open)
if (closeAfter >= 0) return text
val tail = text.substring(open + 1).trim()
// 短くても述語・数字を含む末尾は台詞の内容なので残す。
// ト書きらしいものと、話者名だけの切れた断片（「ダイチとア」等）だけ落とす。
val looksLikeFragment = RadioParentheses.isStageDirection(tail) ||
(tail.length < 12 && ("ダイチ" in tail || "アカリ" in tail) &&
!tail.endsWith("です") && !tail.endsWith("ます"))
return if (looksLikeFragment) {
text.substring(0, open).trimEnd()
} else {
text.substring(0, open) + tail
}
}

/**
 * 文の途中で切れた末尾を切り捨てる。末尾が句点・疑問符等で終わっていなければ、
 * 最後の文の終わりまでで止める。文の終わりが無く短い断片なら空を返す
 * （呼び出し側で行ごと落とす）。句読点なしでも長い場合は完結した文とみなして残す。
 */
private fun trimIncompleteTail(text: String): String {
var t = cutUnclosedParenthesis(text).trim()
if (t.isNotEmpty() && t.last() !in "。！？…」』") {
val cut = t.lastIndexOfAny(charArrayOf('。', '！', '？'))
t = when {
cut >= 10 -> t.substring(0, cut + 1)
t.length < 25 -> ""
else -> t
}
}
return t.trim()
}

/**
 * 台詞に混ざった外国語断片を除去・言い換える。
 * 実機で「加入するんですever」「eerie な事件」「news1 として」に加え、
 * 「復讐の炎 by 過去の痛み」「柄 on は」「アニメで it go?」のような
 * 1〜2文字の英単語（前置詞・代名詞など）の混入も見られた。
 * さらに「影響ancialのでしょう」のように日本語へ直接くっついた英字断片、
 * 「Indeed,'」「Specifically,"",,'. It'.」のような大文字始まりの接続詞と
 * 記号だけの断片も残っていた。
 *
 * 注意: Androidの正規表現（ICU）では日本語の文字も単語文字扱いのため、
 * \b は日本語にくっついた英字断片の境界に一致しない。境界判定は
 * ASCII英数字の否定先読み・後読みで行う。
 * 固有名詞・型番・略称（大文字始まり、英数字混じり、許可リスト）は壊さない。
 * 連続した英単語もまとめて除去する。
 */
private fun cleanForeignFragments(text: String, sourceText: String = ""): String {
var s = text
// 記事本文に無い大文字始まりの英単語の並び（Consent Form など）は
// 外国語混入として除去する。記事にある固有名詞（Apple、GIGAZINE等）は残す。
s = Regex("[A-Z][A-Za-z]+(?:[ \\t　]+[A-Z][A-Za-z]+)+").replace(s) { m ->
if (m.value in sourceText) m.value else ""
}
s = Regex("(?<![A-Za-z0-9])[A-Z][a-z]{2,}(?![A-Za-z0-9])").replace(s) { m ->
if (m.value in sourceText) m.value else ""
}
// ハングル・キリル文字など日本語以外の文字体系が混ざった文は丸ごと落とす。
// そのまま残すと文字化けに見え、読み上げも飛ばされてしまう（実機で韓国語混入を確認）。
val foreignScript = Regex("[\\u1100-\\u11FF\\u3130-\\u318F\\uAC00-\\uD7AF\\u0400-\\u04FF\\u0600-\\u06FF\\u0E00-\\u0E7F]")
if (foreignScript.containsMatchIn(s)) {
s = s.split(Regex("(?<=[。！？])")).filterNot { foreignScript.containsMatchIn(it) }.joinToString("")
s = s.replace(foreignScript, "")
}
// よくある混入は意味のある日本語へ言い換える
s = s.replace(Regex("(?i)(?<![A-Za-z0-9])news\\d*(?![A-Za-z0-9])"), "ニュース")
s = s.replace(Regex("(?i)(?<![A-Za-z0-9])eerie(?![A-Za-z0-9])"), "不気味な")
s = s.replace("不気味なな", "不気味な")
// アクセント付きラテン文字を含む断片（rù など）は除去する
s = s.replace(Regex("[A-Za-z]*[\\u00C0-\\u024F][A-Za-z\\u00C0-\\u024F]*"), "")
// 大文字始まりでも、文頭の接続詞・代名詞的な英単語は外国語断片として除去する。
// Apple、GIGAZINE、Power Control のような固有名詞はこの一覧に無いので残る。
val connectives = listOf(
"indeed", "specifically", "however", "moreover", "furthermore",
"actually", "basically", "finally", "meanwhile", "overall",
"first", "second", "third", "then", "now", "well",
"but", "and", "or", "so", "it", "this", "that",
"there", "here", "yes", "really", "very", "just", "also"
).joinToString("|")
s = s.replace(
Regex("(?i)(?<![A-Za-z0-9])(?:$connectives)(?![A-Za-z0-9])"),
""
)
// 小文字だけの英単語は、1〜2文字のもの（by、on、it、go 等）も含めて
// 外国語断片として除去する。日本語に直接くっついた断片（影響ancialの）も対象。
// 単位・略称など正当なものは許可リストで残す。
// 大文字始まりの固有名詞（Apple の pple 部分など）や英数字混じりの型番は、
// 直前がASCII英数字であるため後読みで除外され、壊れない。
val allow = setOf(
"km", "kg", "cm", "mm", "mb", "gb", "tb",
"tv", "pc", "ai", "ev", "os", "id", "url",
"app", "web",
"usb", "hdmi", "wifi", "wi", "fi", "gps", "sns", "qr",
"led", "cpu", "gpu", "ram", "rom", "sim", "esim", "ok",
"hz", "khz", "mhz", "ghz", "kw", "mw"
)
// 連続する英単語（it go 等）は空白ごとまとめて除去する。
// ただし許可リストの語が混ざる場合は1語ずつ判定する。
s = Regex("(?<![A-Za-z0-9])[a-z]+(?:[ \\t　]+[a-z]+)+(?![A-Za-z0-9])").replace(s) { m ->
val words = m.value.split(Regex("[ \\t　]+"))
if (words.all { it !in allow }) "" else words.joinToString(" ") { if (it in allow) it else "" }
}
s = Regex("(?<![A-Za-z0-9])[a-z]+(?![A-Za-z0-9])").replace(s) { m ->
if (m.value in allow) m.value else ""
}
// 記号だけの断片を除去する（Indeed,' や Specifically,"",,'. It'. の残りなど）。
// 日本語の台詞にASCIIの引用符は不要。数字の間の小数点・カンマ・コロン
// （0.25、1,000、12:30）は残す。
s = s.replace(Regex("[\"'‘’“”`]+"), "")
s = s.replace(Regex("(?<!\\d)[,.](?!\\d)"), "")
s = s.replace(Regex("(?<![0-9])[:;](?![0-9])"), "")
// 除去で空になった括弧・鉤括弧を消す
s = s.replace(Regex("[（(【\\[「『]\\s*[）)】\\]」』]"), "")
// 除去で生じた余分な空白を整える。
// 日本語の文字同士の間の空白は不要なので詰め、句読点前の空白も消す。
s = s.replace(Regex("[ \\t　]+"), " ")
s = s.replace(Regex("(?<=[\\u3040-\\u30FF\\u4E00-\\u9FFF]) (?=[\\u3040-\\u30FF\\u4E00-\\u9FFF])"), "")
s = s.replace(Regex(" +([、。！？!?])"), "$1")
// 除去で浮いた句読点（文頭の読点・句点、重なった句読点）を整える
s = s.replace(Regex("^[、。！？!?・…]+"), "")
s = s.replace(Regex("([、。！？!?])\\1+"), "$1")
s = s.replace(Regex("、。"), "。")
s = s.replace(Regex("([。！？])、"), "$1")
// 空白を詰めたことで生じる「不気味なな」（eerie な の言い換え）も整える
s = s.replace("不気味なな", "不気味な")
return s.trim().trim('、', '・', ' ', '　')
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

/**
* エンジンを閉じる。生成中は engineLock を生成スレッドが保持しているため、
* ここで同期的に待つと呼び出し側（メインスレッド）が生成完了まで固まる。
* そのため実際のクローズは別スレッドで行い、呼び出し側は待たない。
* 進行中の生成は次の段階へ進まず、終わり次第エンジンが閉じられる。
*/
fun close() {
closed = true
cancelGeneration()
Thread({
synchronized(engineLock) {
try {
engine?.close()
} catch (e: Exception) {
// 二重クローズ等は無視する
}
engine = null
backendName = null
}
llmExecutor.shutdown()
}, "radio-llm-close").apply { isDaemon = true }.start()
}
}
