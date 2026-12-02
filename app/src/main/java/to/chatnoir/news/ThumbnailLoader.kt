package to.chatnoir.news

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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

    private fun loadImageInternal(context: Context, key: String, imageUrl: String): Bitmap? {
        val cacheFile = File(cacheDir(context), hash(key) + ".img")
        if (cacheFile.isFile) {
            decodeFile(cacheFile)?.let { return it }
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
        return decodeBytes(bytes)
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

    private fun decodeFile(file: File): Bitmap? = try {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) {
            BitmapFactory.decodeFile(file.absolutePath)
        } else {
            opts.inSampleSize = sampleSize(opts.outWidth, opts.outHeight)
            opts.inJustDecodeBounds = false
            BitmapFactory.decodeFile(file.absolutePath, opts)
        }
    } catch (e: Exception) {
        null
    }

    /** フル解像度の写真をそのままデコードしないよう、長辺が MAX_EDGE 以下になるようダウンサンプルする。 */
    private fun decodeBytes(bytes: ByteArray): Bitmap? = try {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } else {
            opts.inSampleSize = sampleSize(opts.outWidth, opts.outHeight)
            opts.inJustDecodeBounds = false
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        }
    } catch (e: Exception) {
        null
    }

    private fun sampleSize(width: Int, height: Int): Int {
        var size = 1
        val longEdge = maxOf(width, height)
        while (longEdge / size > MAX_EDGE) size *= 2
        return size
    }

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
