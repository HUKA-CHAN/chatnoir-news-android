package to.chatnoir.news

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * 記事のサムネイル（og:image）を遅延取得する。
 * 配信元URLの解決結果・og:image・画像本体をキャッシュし、一覧表示はブロックしない。
 * 失敗した場合は何も表示しない（テキストのみの行になる）。
 */
object ThumbnailLoader {

    /** デコード後のビットマップの長辺の上限（px）。 */
    private const val MAX_EDGE = 1200

    /** 画像ビューア用デコードの長辺の上限（px）。拡大表示でも粗くならないよう大きめにする。 */
    private const val MAX_EDGE_LARGE = 2048

    private val executor = Executors.newFixedThreadPool(3)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val memCache = LruCache<String, Bitmap>(48)
    private val resolvedUrlCache = ConcurrentHashMap<String, String>()
    private val inFlight = ConcurrentHashMap.newKeySet<String>()

    fun load(context: Context, item: NewsItem, callback: (Bitmap?) -> Unit) {
        memCache.get(item.link)?.let { callback(it); return }
        if (!inFlight.add(item.link)) return // 取得中。完了時の再描画はアダプタ側の再バインドで拾う
        val appContext = context.applicationContext
        executor.execute {
            val bitmap = loadInternal(appContext, item)
            inFlight.remove(item.link)
            if (bitmap != null) {
                memCache.put(item.link, bitmap)
                mainHandler.post { callback(bitmap) }
            }
        }
    }

    /** 画像URLを直接読み込む（リーダー画面の本文画像用）。キャッシュはサムネイルと共用。 */
    fun loadImage(context: Context, imageUrl: String, callback: (Bitmap?) -> Unit) {
        val key = "url:$imageUrl"
        memCache.get(key)?.let { callback(it); return }
        if (!inFlight.add(key)) return // 取得中。完了時のコールバックは先行リクエスト側で呼ばれる
        val appContext = context.applicationContext
        executor.execute {
            val bitmap = loadImageInternal(appContext, key, imageUrl)
            inFlight.remove(key)
            if (bitmap != null) {
                memCache.put(key, bitmap)
                mainHandler.post { callback(bitmap) }
            }
        }
    }

    /**
     * 画像URLをビューア用に大きめに読み込む。
     * ディスクキャッシュ（生バイト）は loadImage と同じファイルを使い回し、
     * デコード時のダウンサンプルだけ長辺 MAX_EDGE_LARGE まで緩める。
     */
    fun loadImageLarge(context: Context, imageUrl: String, callback: (Bitmap?) -> Unit) {
        val memKey = "url-large:$imageUrl"
        memCache.get(memKey)?.let { callback(it); return }
        if (!inFlight.add(memKey)) return // 取得中。完了時のコールバックは先行リクエスト側で呼ばれる
        val appContext = context.applicationContext
        executor.execute {
            val bitmap = loadImageInternal(appContext, "url:$imageUrl", imageUrl, MAX_EDGE_LARGE)
            inFlight.remove(memKey)
            if (bitmap != null) {
                memCache.put(memKey, bitmap)
                mainHandler.post { callback(bitmap) }
            }
        }
    }

    private fun loadImageInternal(
        context: Context,
        key: String,
        imageUrl: String,
        maxEdge: Int = MAX_EDGE
    ): Bitmap? {
        val cacheFile = File(cacheDir(context), hash(key) + ".img")
        if (cacheFile.isFile) {
            decodeFile(cacheFile, maxEdge)?.let { return it }
        }
        val bytes = try {
            NetClient.getBytes(context, imageUrl, 6 * 1024 * 1024)
        } catch (e: Exception) {
            return null
        }
        try {
            cacheFile.writeBytes(bytes)
        } catch (e: Exception) {
            // キャッシュ保存の失敗は無視
        }
        return decodeBytes(bytes, maxEdge)
    }

    private fun loadInternal(context: Context, item: NewsItem): Bitmap? {
        // ディスクキャッシュ（画像バイト列そのまま）
        val cacheFile = File(cacheDir(context), hash(item.link) + ".img")
        if (cacheFile.isFile) {
            decodeFile(cacheFile)?.let { return it }
        }
        val pageUrl = resolvedUrlCache[item.link]
            ?: run {
                val resolved = if (GoogleNewsResolver.isGoogleNewsUrl(item.link)) {
                    GoogleNewsResolver.resolve(context, item.link)
                } else {
                    item.link
                } ?: item.link
                resolvedUrlCache[item.link] = resolved
                resolved
            }
        val imageUrl = try {
            ArticleFetcher.fetchOgImage(context, pageUrl)
        } catch (e: Exception) {
            null
        } ?: return null
        val bytes = try {
            NetClient.getBytes(context, imageUrl, 3 * 1024 * 1024)
        } catch (e: Exception) {
            return null
        }
        try {
            cacheFile.writeBytes(bytes)
        } catch (e: Exception) {
            // キャッシュ保存の失敗は無視
        }
        return decodeBytes(bytes)
    }

    private fun decodeFile(file: File, maxEdge: Int = MAX_EDGE): Bitmap? = try {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) {
            BitmapFactory.decodeFile(file.absolutePath)
        } else {
            opts.inSampleSize = sampleSize(opts.outWidth, opts.outHeight, maxEdge)
            opts.inJustDecodeBounds = false
            BitmapFactory.decodeFile(file.absolutePath, opts)
        }
    } catch (e: Exception) {
        null
    }

    /** フル解像度の写真をそのままデコードしないよう、長辺が maxEdge 以下になるようダウンサンプルする。 */
    private fun decodeBytes(bytes: ByteArray, maxEdge: Int = MAX_EDGE): Bitmap? = try {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } else {
            opts.inSampleSize = sampleSize(opts.outWidth, opts.outHeight, maxEdge)
            opts.inJustDecodeBounds = false
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        }
    } catch (e: Exception) {
        null
    }

    private fun sampleSize(width: Int, height: Int, maxEdge: Int = MAX_EDGE): Int {
        var size = 1
        val longEdge = maxOf(width, height)
        while (longEdge / size > maxEdge) size *= 2
        return size
    }

    /** aHash を計算する対象とする画像の長辺の下限（px）。これ未満の小さい画像は判定対象外。 */
    private const val MIN_HASH_EDGE = 100

    /**
     * 画像の知覚ハッシュ（average hash）を返す。
     * 8×8 のグレースケールへ縮小し、各画素の輝度を平均と比較して 64bit に畳む。
     * 同じ写真の別クロップ・別解像度・別CDN配信でも近い値になるため、
     * URL では判別できない内容ベースの重複判定に使える。
     * 長辺が [MIN_HASH_EDGE] 未満の小さい画像は null（判定対象外）。
     */
    fun aHash(bitmap: Bitmap): Long? {
        if (maxOf(bitmap.width, bitmap.height) < MIN_HASH_EDGE) return null
        val small = Bitmap.createScaledBitmap(bitmap, 8, 8, true)
        val pixels = IntArray(64)
        small.getPixels(pixels, 0, 8, 0, 0, 8, 8)
        small.recycle()
        val grays = DoubleArray(64)
        var sum = 0.0
        for (i in pixels.indices) {
            val p = pixels[i]
            val gray = 0.299 * Color.red(p) + 0.587 * Color.green(p) + 0.114 * Color.blue(p)
            grays[i] = gray
            sum += gray
        }
        val mean = sum / 64.0
        var result = 0L
        for (i in grays.indices) {
            if (grays[i] >= mean) result = result or (1L shl i)
        }
        return result
    }

    /** 2つの aHash のハミング距離（異なるビット数、0〜64）。 */
    fun hammingDistance(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)

    private fun cacheDir(context: Context): File {
        val dir = File(context.cacheDir, "thumbs")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun hash(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
