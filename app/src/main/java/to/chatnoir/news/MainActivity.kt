package to.chatnoir.news

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private val executor = Executors.newCachedThreadPool()
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var tabContainer: LinearLayout
    private lateinit var weatherCard: LinearLayout
    private lateinit var weatherSymbol: TextView
    private lateinit var weatherTitle: TextView
    private lateinit var weatherTemp: TextView
    private lateinit var weatherDetail: TextView
    private lateinit var weatherHours: TextView
    private lateinit var swipeRefresh: SwipeRefreshLayout
    private lateinit var listView: ListView
    private lateinit var statusText: TextView

    private var channels: List<Channel> = emptyList()
    private var currentChannel: Channel? = null
    private var appliedFontChoice: Prefs.FontChoice? = null
    private var appliedTextScale: Float? = null
    private val itemsByChannel = mutableMapOf<String, List<NewsItem>>()
    private val adapter = NewsAdapter()
    private var weatherLoaded = false
    private var savedLinks: Set<String> = emptySet()
    private var readLinks: Set<String> = emptySet()
    private var searchMode = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appliedFontChoice = Prefs.fontChoice(this)
        appliedTextScale = Prefs.textScale(this)
        setContentView(buildLayout())
        listView.adapter = adapter
        listView.setOnItemClickListener { _, _, position, _ ->
            val item = adapter.getItem(position)
            SavedArticles.markRead(this, item.link)
            readLinks = readLinks + item.link
            val intent = Intent(this, ReaderActivity::class.java).apply {
                putExtra(ReaderActivity.EXTRA_LINK, item.link)
                putExtra(ReaderActivity.EXTRA_TITLE, item.title)
                putExtra(ReaderActivity.EXTRA_SOURCE, item.source)
                putExtra(ReaderActivity.EXTRA_PUBDATE, item.pubDate)
            }
            startActivity(intent)
        }
        // 長押しで保存（ブックマーク）の切り替え（pureNews 統合）
        listView.setOnItemLongClickListener { _, _, position, _ ->
            val item = adapter.getItem(position)
            val saved = SavedArticles.toggle(this, item)
            savedLinks = SavedArticles.savedLinks(this)
            adapter.notifyDataSetChanged()
            android.widget.Toast.makeText(
                this, if (saved) "記事を保存しました" else "保存を解除しました",
                android.widget.Toast.LENGTH_SHORT
            ).show()
            true
        }
        swipeRefresh.setOnRefreshListener { searchMode = false; currentChannel?.let { loadChannel(it, force = true) } }
        reloadChannels()
    }

    override fun onResume() {
        super.onResume()
        savedLinks = SavedArticles.savedLinks(this)
        readLinks = SavedArticles.readLinks(this)
        adapter.notifyDataSetChanged()
        // フォント設定や文字サイズが変わっていたら、その場で反映する
        // （recreate() は画面がフラッシュするため使わない）
        val fontChoice = Prefs.fontChoice(this)
        val textScale = Prefs.textScale(this)
        if (appliedFontChoice != null &&
            (fontChoice != appliedFontChoice || textScale != appliedTextScale)
        ) {
            val ratio = textScale / (appliedTextScale ?: textScale)
            applyFontAndScaleToTree(window.decorView, ratio)
            appliedFontChoice = fontChoice
            appliedTextScale = textScale
            adapter.notifyDataSetChanged()
        }
        // 設定画面でチャンネル構成が変わっている可能性があるのでタブを作り直す
        val visible = Channels.visible(this)
        if (visible != channels) {
            reloadChannels()
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    /** 画面内の全TextViewへ現在のフォントと文字サイズ倍率を反映する（太字は維持）。 */
    private fun applyFontAndScaleToTree(view: View, ratio: Float) {
        if (view is TextView) {
            val wasBold = view.typeface?.isBold == true
            view.typeface = if (wasBold) AppFont.bold(this) else AppFont.regular(this)
            if (ratio != 1f) {
                view.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, view.textSize * ratio)
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) applyFontAndScaleToTree(view.getChildAt(i), ratio)
        }
    }

    private fun headerButton(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        Ui.setTextSize(this, 13f)
        typeface = AppFont.regular(this@MainActivity)
        setTextColor(Color.WHITE)
        setBackgroundColor(Color.TRANSPARENT)
        minWidth = 0
        setPadding(dp(6), dp(6), dp(6), dp(6))
        setOnClickListener { onClick() }
    }

    private fun buildLayout(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BACKGROUND)
        }
        // アプリ名ヘッダー（濃紺バー＋白文字）
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Ui.NAVY)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(8), dp(10))
        }
        // アプリアイコンの黒猫を、白い丸背景に載せてタイトルの左に表示する
        header.addView(ImageView(this).apply {
            setImageResource(R.mipmap.ic_launcher_foreground)
            scaleType = ImageView.ScaleType.FIT_CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
            }
            setPadding(dp(3), dp(3), dp(3), dp(3))
            contentDescription = null
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply {
                setMargins(0, 0, dp(10), 0)
            }
        })
        header.addView(TextView(this).apply {
            text = "CHATNOIRニュース"
            Ui.setTextSize(this, 20f)
            setTextColor(Color.WHITE)
            typeface = AppFont.bold(this@MainActivity)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        header.addView(headerButton("ラジオ") {
            startActivity(Intent(this@MainActivity, RadioActivity::class.java))
        })
        header.addView(headerButton("検索") { showSearchDialog() })
        header.addView(headerButton("保存") {
            startActivity(Intent(this@MainActivity, SavedActivity::class.java))
        })
        header.addView(headerButton("設定") {
            startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
        })
        root.addView(header)

        // チャンネルタブ（白背景、選択中はアクセント色のピル）
        tabContainer = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val tabScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(Ui.CARD)
            addView(tabContainer)
        }
        root.addView(tabScroll)
        root.addView(View(this).apply {
            setBackgroundColor(Ui.DIVIDER)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1))
        })

        // 天気カード（青系グラデーション）
        weatherSymbol = TextView(this).apply {
            Ui.setTextSize(this, 44f)
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 0, dp(14), 0) }
        }
        weatherTitle = TextView(this).apply {
            Ui.setTextSize(this, 15f)
            setTextColor(Color.WHITE)
            typeface = AppFont.bold(this@MainActivity)
        }
        weatherTemp = TextView(this).apply {
            Ui.setTextSize(this, 30f)
            setTextColor(Color.WHITE)
            typeface = AppFont.bold(this@MainActivity)
        }
        weatherDetail = TextView(this).apply {
            Ui.setTextSize(this, 13f)
            setTextColor(Ui.WEATHER_TEXT_SUB)
            typeface = AppFont.regular(this@MainActivity)
        }
        weatherHours = TextView(this).apply {
            Ui.setTextSize(this, 12f)
            setTextColor(Ui.WEATHER_TEXT_SUB)
            typeface = AppFont.regular(this@MainActivity)
            setPadding(0, dp(8), 0, 0)
        }
        val weatherTexts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(weatherTitle)
            addView(weatherTemp)
            addView(weatherDetail)
        }
        val weatherRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(weatherSymbol)
            addView(weatherTexts)
        }
        weatherCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.weatherGradient(this@MainActivity, 16)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(12), dp(12), dp(12), 0) }
            addView(weatherRow)
            addView(weatherHours)
        }
        root.addView(weatherCard)

        statusText = TextView(this).apply {
            Ui.setTextSize(this, 13f)
            setTextColor(Ui.TEXT_SUB)
            typeface = AppFont.regular(this@MainActivity)
            visibility = View.GONE
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        root.addView(statusText)

        listView = ListView(this).apply {
            divider = null
            dividerHeight = 0
        }
        swipeRefresh = SwipeRefreshLayout(this).apply {
            setColorSchemeColors(Ui.ACCENT, Ui.NAVY)
            addView(listView)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        root.addView(swipeRefresh)
        return root
    }

    private fun reloadChannels() {
        channels = Channels.visible(this)
        tabContainer.removeAllViews()
        if (channels.isEmpty()) {
            showStatus("表示できるチャンネルがありません。設定からチャンネルを有効にしてください。")
            currentChannel = null
            adapter.submit(emptyList())
            return
        }
        for (channel in channels) {
            val tab = TextView(this).apply {
                text = channel.name
                Ui.setTextSize(this, 15f)
                setPadding(dp(14), dp(6), dp(14), dp(6))
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(dp(4), dp(8), dp(4), dp(8)) }
                setOnClickListener { selectChannel(channel) }
                tag = channel.id
            }
            tabContainer.addView(tab)
        }
        val target = channels.firstOrNull { it.id == currentChannel?.id } ?: channels.first()
        selectChannel(target)
    }

    private fun selectChannel(channel: Channel) {
        searchMode = false
        currentChannel = channel
        for (i in 0 until tabContainer.childCount) {
            val tab = tabContainer.getChildAt(i) as TextView
            val selected = tab.tag == channel.id
            if (selected) {
                tab.background = Ui.roundedRect(this, Ui.ACCENT, 20)
                tab.setTextColor(Color.WHITE)
                tab.typeface = AppFont.bold(this)
            } else {
                tab.background = null
                tab.setTextColor(Ui.TEXT_SUB)
                tab.typeface = AppFont.regular(this)
            }
        }
        weatherCard.visibility = if (channel.id == "top") View.VISIBLE else View.GONE
        if (channel.id == "top" && !weatherLoaded) loadWeather()
        val cached = itemsByChannel[channel.id]
        if (cached != null) {
            adapter.submit(cached)
            hideStatus()
        } else {
            loadChannel(channel, force = false)
        }
    }

    private fun loadChannel(channel: Channel, force: Boolean) {
        if (!force && itemsByChannel.containsKey(channel.id)) {
            adapter.submit(itemsByChannel[channel.id].orEmpty())
            return
        }
        swipeRefresh.isRefreshing = true
        showStatus("読み込み中…")
        executor.execute {
            // 強制更新でなければ、まずディスクキャッシュを表示してから裏で最新を取り直す
            var showedCache = false
            if (!force) {
                val diskItems = NewsCache.loadList(this, channel.id)
                if (!diskItems.isNullOrEmpty()) {
                    showedCache = true
                    mainHandler.post {
                        if (currentChannel?.id != channel.id) return@post
                        itemsByChannel[channel.id] = diskItems
                        adapter.submit(diskItems)
                        hideStatus()
                    }
                }
            }
            val items = try {
                RssFetcher.fetch(this, channel)
            } catch (e: Exception) {
                null
            }
            if (items != null) {
                NewsCache.saveList(this, channel.id, items)
            }
            mainHandler.post {
                if (currentChannel?.id != channel.id) {
                    swipeRefresh.isRefreshing = false
                    return@post
                }
                swipeRefresh.isRefreshing = false
                if (items == null) {
                    // キャッシュを表示済みならそのまま見せ続け、エラー表示にはしない
                    if (!showedCache) {
                        showStatus("ニュースを取得できませんでした。通信状態を確認して、下に引っ張って更新してください。")
                        adapter.submit(itemsByChannel[channel.id].orEmpty())
                    }
                } else {
                    itemsByChannel[channel.id] = items
                    adapter.submit(items)
                    hideStatus()
                }
            }
        }
    }

    private fun showStatus(text: String) {
        statusText.text = text
        statusText.visibility = View.VISIBLE
    }

    private fun hideStatus() {
        statusText.visibility = View.GONE
    }

    // ---- 記事検索（pureNews 統合: キャッシュ済み一覧＋保存記事から検索） ----

    private fun showSearchDialog() {
        val input = EditText(this).apply {
            hint = "キーワード"
            setSingleLine(true)
        }
        AlertDialog.Builder(this)
            .setTitle("記事を検索")
            .setView(input)
            .setPositiveButton("検索") { _, _ ->
                val query = input.text.toString().trim()
                if (query.isNotEmpty()) runSearch(query)
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun runSearch(query: String) {
        executor.execute {
            val pool = LinkedHashMap<String, NewsItem>()
            for (channel in Channels.ALL) {
                NewsCache.loadList(this, channel.id)?.forEach { pool[it.link] = it }
            }
            itemsByChannel.values.flatten().forEach { pool[it.link] = it }
            SavedArticles.list(this).forEach { pool[it.link] = it.toNewsItem() }
            val q = query.lowercase()
            val results = pool.values.filter {
                it.title.lowercase().contains(q) || it.source.lowercase().contains(q)
            }.sortedByDescending { RssFetcher.parsePubDateMillis(it.pubDate) }
            mainHandler.post {
                searchMode = true
                weatherCard.visibility = View.GONE
                adapter.submit(results)
                showStatus("「$query」の検索結果: ${results.size}件（タブを押すと通常表示に戻ります）")
            }
        }
    }

    // ---- 天気カード（トップチャンネルのみ） ----

    private fun loadWeather() {
        weatherLoaded = true
        weatherTitle.text = "天気"
        weatherSymbol.text = ""
        weatherTemp.text = ""
        weatherDetail.text = "取得中…"
        weatherHours.text = ""
        val granted = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED || ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            locateAndFetchWeather()
        } else {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION),
                REQUEST_LOCATION
            )
            // 許可ダイアログの結果を待たず、まず千葉市で表示しておく
            fetchWeather(CHIBA_LAT, CHIBA_LON, "千葉市")
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_LOCATION) {
            if (grantResults.any { it == PackageManager.PERMISSION_GRANTED }) {
                locateAndFetchWeather()
            }
            // 拒否された場合は千葉市の表示のまま
        }
    }

    private fun locateAndFetchWeather() {
        val locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val lastKnown = try {
            listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
                .mapNotNull { provider ->
                    try {
                        @Suppress("DEPRECATION")
                        locationManager.getLastKnownLocation(provider)
                    } catch (e: Exception) {
                        null
                    }
                }
                .maxByOrNull { it.time }
        } catch (e: Exception) {
            null
        }
        if (lastKnown != null) {
            fetchWeatherForLocation(lastKnown)
            return
        }
        // 最終位置がなければ1回だけ現在地を取りにいく（8秒で諦めて千葉市）
        val provider = when {
            locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            else -> null
        }
        if (provider == null) {
            fetchWeather(CHIBA_LAT, CHIBA_LON, "千葉市")
            return
        }
        var done = false
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                if (done) return
                done = true
                try {
                    locationManager.removeUpdates(this)
                } catch (e: Exception) {
                    // 無視
                }
                fetchWeatherForLocation(location)
            }

            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

            override fun onProviderEnabled(provider: String) = Unit
            override fun onProviderDisabled(provider: String) = Unit
        }
        try {
            @Suppress("DEPRECATION")
            locationManager.requestSingleUpdate(provider, listener, Looper.getMainLooper())
            mainHandler.postDelayed({
                if (!done) {
                    done = true
                    try {
                        locationManager.removeUpdates(listener)
                    } catch (e: Exception) {
                        // 無視
                    }
                    fetchWeather(CHIBA_LAT, CHIBA_LON, "千葉市")
                }
            }, 8000)
        } catch (e: Exception) {
            fetchWeather(CHIBA_LAT, CHIBA_LON, "千葉市")
        }
    }

    private fun fetchWeatherForLocation(location: Location) {
        executor.execute {
            val placeName = reverseGeocode(location.latitude, location.longitude)
            mainHandler.post { fetchWeather(location.latitude, location.longitude, placeName) }
        }
    }

    private fun reverseGeocode(lat: Double, lon: Double): String {
        return try {
            @Suppress("DEPRECATION")
            val addresses = Geocoder(this, Locale.JAPAN).getFromLocation(lat, lon, 1)
            val address = addresses?.firstOrNull()
            address?.locality ?: address?.subAdminArea ?: address?.adminArea ?: "現在地"
        } catch (e: Exception) {
            "現在地"
        }
    }

    private fun fetchWeather(lat: Double, lon: Double, placeName: String) {
        executor.execute {
            val weather = WeatherFetcher.fetch(this, lat, lon)
            mainHandler.post {
                if (weather == null) {
                    weatherTitle.text = "$placeName の天気"
                    weatherSymbol.text = ""
                    weatherTemp.text = ""
                    weatherDetail.text = "天気を取得できませんでした"
                    weatherHours.text = ""
                    return@post
                }
                weatherTitle.text = "$placeName の天気"
                weatherSymbol.text = weatherSymbol(weather.condition)
                weatherTemp.text = "${WeatherFetcher.formatTemp(weather.temp)}℃"
                val precip = weather.precipProbMax?.let { "降水確率 最大${it}%" } ?: "降水確率 --"
                weatherDetail.text =
                    "${weather.condition}　" +
                        "最高 ${WeatherFetcher.formatTemp(weather.high)}℃ / 最低 ${WeatherFetcher.formatTemp(weather.low)}℃　$precip"
                weatherHours.text = weather.hours.joinToString("　") { hour ->
                    val prob = hour.precipProb?.let { " ${it}%" } ?: ""
                    "${hour.label} ${WeatherFetcher.formatTemp(hour.temp)}℃$prob"
                }
            }
        }
    }

    /** 天気の状態ラベルから大きな記号を選ぶ。 */
    private fun weatherSymbol(condition: String): String = when {
        condition.contains("雷") -> "⚡"
        condition.contains("雪") -> "❄"
        condition.contains("雨") -> "☂"
        condition.contains("晴") -> "☀"
        condition.contains("曇") -> "☁"
        else -> "☁"
    }

    // ---- 記事一覧アダプタ ----

    private inner class NewsAdapter : BaseAdapter() {
        private var items: List<NewsItem> = emptyList()

        fun submit(newItems: List<NewsItem>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun getCount(): Int = items.size
        override fun getItem(position: Int): NewsItem = items[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val row: LinearLayout
            val thumb: ImageView
            val titleView: TextView
            val chipView: TextView
            val dateView: TextView
            if (convertView is LinearLayout && convertView.tag is RowHolder) {
                row = convertView
                val holder = convertView.tag as RowHolder
                thumb = holder.thumb
                titleView = holder.title
                chipView = holder.chip
                dateView = holder.date
            } else {
                val context = this@MainActivity
                thumb = ImageView(context).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(96), dp(96)).apply {
                        setMargins(0, 0, dp(12), 0)
                    }
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    visibility = View.GONE
                    Ui.applyRoundedClip(this, 10)
                }
                titleView = TextView(context).apply {
                    Ui.setTextSize(this, 16f)
                    setTextColor(Ui.TEXT_MAIN)
                    typeface = AppFont.bold(context)
                    maxLines = 3
                }
                chipView = TextView(context).apply { Ui.styleChip(this) }
                dateView = TextView(context).apply {
                    Ui.setTextSize(this, 12f)
                    setTextColor(Ui.TEXT_SUB)
                    typeface = AppFont.regular(context)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { setMargins(dp(8), 0, 0, 0) }
                }
                val metaRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(8), 0, 0)
                    addView(chipView)
                    addView(dateView)
                }
                val texts = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    addView(titleView)
                    addView(metaRow)
                }
                val card = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    background = Ui.roundedRect(context, Ui.CARD, 12, Ui.DIVIDER)
                    elevation = dp(2).toFloat()
                    setPadding(dp(12), dp(12), dp(12), dp(12))
                    addView(thumb)
                    addView(texts)
                }
                row = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12), dp(6), dp(12), dp(6))
                    addView(card)
                    tag = RowHolder(thumb, titleView, chipView, dateView)
                }
            }
            val item = items[position]
            titleView.text = item.title
            // 既読は薄く、保存済みは日付欄に表示する
            titleView.setTextColor(
                if (item.link in readLinks) Ui.TEXT_SUB else Ui.TEXT_MAIN
            )
            if (item.source.isNotBlank()) {
                chipView.text = item.source
                chipView.visibility = View.VISIBLE
            } else {
                chipView.visibility = View.GONE
            }
            dateView.text = (if (item.link in savedLinks) "保存済み・" else "") +
                formatPubDate(item.pubDate)

            thumb.visibility = View.GONE
            thumb.setImageBitmap(null)
            thumb.tag = item.link
            ThumbnailLoader.load(this@MainActivity, item) { bitmap: Bitmap? ->
                if (bitmap != null && thumb.tag == item.link) {
                    thumb.setImageBitmap(bitmap)
                    thumb.visibility = View.VISIBLE
                }
            }
            return row
        }
    }

    private data class RowHolder(
        val thumb: ImageView,
        val title: TextView,
        val chip: TextView,
        val date: TextView
    )

    /** 相対時刻表示（pureNews の formatRelativeJapaneseTime 相当）。 */
    private fun formatPubDate(raw: String): String {
        if (raw.isBlank()) return ""
        val millis = RssFetcher.parsePubDateMillis(raw)
        if (millis <= 0L) return raw
        val diffMs = (System.currentTimeMillis() - millis).coerceAtLeast(0L)
        val minutes = diffMs / 60_000L
        val hours = diffMs / 3_600_000L
        val days = diffMs / 86_400_000L
        return when {
            minutes < 1 -> "たった今"
            minutes < 60 -> "${minutes}分前"
            hours < 24 -> "${hours}時間前"
            days == 1L -> "昨日"
            days < 7 -> "${days}日前"
            else -> SimpleDateFormat("M/d HH:mm", Locale.JAPAN)
                .format(java.util.Date(millis))
        }
    }

    companion object {
        private const val REQUEST_LOCATION = 1001
        private const val CHIBA_LAT = 35.6074
        private const val CHIBA_LON = 140.1061
    }
}
