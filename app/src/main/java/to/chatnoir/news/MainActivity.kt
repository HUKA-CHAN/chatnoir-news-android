package to.chatnoir.news

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Typeface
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
import android.widget.ListView
import android.widget.TextView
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
    private lateinit var weatherTitle: TextView
    private lateinit var weatherDetail: TextView
    private lateinit var weatherHours: TextView
    private lateinit var swipeRefresh: SwipeRefreshLayout
    private lateinit var listView: ListView
    private lateinit var statusText: TextView

    private var channels: List<Channel> = emptyList()
    private var currentChannel: Channel? = null
    private val itemsByChannel = mutableMapOf<String, List<NewsItem>>()
    private val adapter = NewsAdapter()
    private var weatherLoaded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildLayout())
        listView.adapter = adapter
        listView.setOnItemClickListener { _, _, position, _ ->
            val item = adapter.getItem(position)
            val intent = Intent(this, ReaderActivity::class.java).apply {
                putExtra(ReaderActivity.EXTRA_LINK, item.link)
                putExtra(ReaderActivity.EXTRA_TITLE, item.title)
                putExtra(ReaderActivity.EXTRA_SOURCE, item.source)
                putExtra(ReaderActivity.EXTRA_PUBDATE, item.pubDate)
            }
            startActivity(intent)
        }
        swipeRefresh.setOnRefreshListener { currentChannel?.let { loadChannel(it, force = true) } }
        reloadChannels()
    }

    override fun onResume() {
        super.onResume()
        // 設定画面でチャンネル構成が変わっている可能性があるのでタブを作り直す
        val visible = Channels.visible(this)
        if (visible != channels) {
            reloadChannels()
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun buildLayout(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(0))
        }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        header.addView(TextView(this).apply {
            text = "CHATNOIRニュース"
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        header.addView(Button(this).apply {
            text = "更新"
            setOnClickListener { currentChannel?.let { loadChannel(it, force = true) } }
        })
        header.addView(Button(this).apply {
            text = "設定"
            setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
        })
        root.addView(header)

        tabContainer = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val tabScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(tabContainer)
        }
        root.addView(tabScroll)

        weatherTitle = TextView(this).apply { textSize = 16f; setTypeface(typeface, Typeface.BOLD) }
        weatherDetail = TextView(this).apply { textSize = 14f }
        weatherHours = TextView(this).apply { textSize = 12f }
        weatherCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            visibility = View.GONE
            addView(weatherTitle)
            addView(weatherDetail)
            addView(weatherHours)
        }
        root.addView(weatherCard)

        statusText = TextView(this).apply {
            textSize = 13f
            visibility = View.GONE
            setPadding(0, dp(8), 0, dp(8))
        }
        root.addView(statusText)

        listView = ListView(this)
        swipeRefresh = SwipeRefreshLayout(this).apply {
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
                textSize = 15f
                setPadding(dp(12), dp(10), dp(12), dp(10))
                gravity = Gravity.CENTER
                setOnClickListener { selectChannel(channel) }
                tag = channel.id
            }
            tabContainer.addView(tab)
        }
        val target = channels.firstOrNull { it.id == currentChannel?.id } ?: channels.first()
        selectChannel(target)
    }

    private fun selectChannel(channel: Channel) {
        currentChannel = channel
        for (i in 0 until tabContainer.childCount) {
            val tab = tabContainer.getChildAt(i) as TextView
            val selected = tab.tag == channel.id
            tab.setTypeface(tab.typeface, if (selected) Typeface.BOLD else Typeface.NORMAL)
            tab.setTextColor(
                ContextCompat.getColor(
                    this,
                    if (selected) android.R.color.holo_blue_dark else android.R.color.darker_gray
                )
            )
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
            val items = try {
                RssFetcher.fetch(this, channel)
            } catch (e: Exception) {
                null
            }
            mainHandler.post {
                if (currentChannel?.id != channel.id) {
                    swipeRefresh.isRefreshing = false
                    return@post
                }
                swipeRefresh.isRefreshing = false
                if (items == null) {
                    showStatus("ニュースを取得できませんでした。通信状態を確認して「更新」を押してください。")
                    adapter.submit(itemsByChannel[channel.id].orEmpty())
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

    // ---- 天気カード（トップチャンネルのみ） ----

    private fun loadWeather() {
        weatherLoaded = true
        weatherTitle.text = "天気"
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
                    weatherDetail.text = "天気を取得できませんでした"
                    weatherHours.text = ""
                    return@post
                }
                weatherTitle.text = "$placeName の天気"
                val precip = weather.precipProbMax?.let { "降水確率 最大${it}%" } ?: "降水確率 --"
                weatherDetail.text =
                    "${weather.condition} ${WeatherFetcher.formatTemp(weather.temp)}℃" +
                        "（最高 ${WeatherFetcher.formatTemp(weather.high)}℃ / 最低 ${WeatherFetcher.formatTemp(weather.low)}℃、$precip）"
                weatherHours.text = weather.hours.joinToString("　") { hour ->
                    val prob = hour.precipProb?.let { " ${it}%" } ?: ""
                    "${hour.label} ${WeatherFetcher.formatTemp(hour.temp)}℃$prob"
                }
            }
        }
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
            val metaView: TextView
            if (convertView is LinearLayout && convertView.tag is RowHolder) {
                row = convertView
                val holder = convertView.tag as RowHolder
                thumb = holder.thumb
                titleView = holder.title
                metaView = holder.meta
            } else {
                thumb = ImageView(this@MainActivity).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(84), dp(63)).apply {
                        setMargins(0, 0, dp(10), 0)
                    }
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    visibility = View.GONE
                }
                titleView = TextView(this@MainActivity).apply {
                    textSize = 15f
                    maxLines = 3
                }
                metaView = TextView(this@MainActivity).apply {
                    textSize = 12f
                    setTextColor(ContextCompat.getColor(this@MainActivity, android.R.color.darker_gray))
                }
                val texts = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    addView(titleView)
                    addView(metaView)
                }
                row = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(dp(4), dp(8), dp(4), dp(8))
                    addView(thumb)
                    addView(texts)
                    tag = RowHolder(thumb, titleView, metaView)
                }
            }
            val item = items[position]
            titleView.text = item.title
            val meta = listOf(item.source, formatPubDate(item.pubDate))
                .filter { it.isNotBlank() }.joinToString(" ・ ")
            metaView.text = meta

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

    private data class RowHolder(val thumb: ImageView, val title: TextView, val meta: TextView)

    private fun formatPubDate(raw: String): String {
        if (raw.isBlank()) return ""
        return try {
            val parser = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss z", Locale.US)
            val date = parser.parse(raw) ?: return raw
            SimpleDateFormat("M/d HH:mm", Locale.JAPAN).format(date)
        } catch (e: Exception) {
            raw
        }
    }

    companion object {
        private const val REQUEST_LOCATION = 1001
        private const val CHIBA_LAT = 35.6074
        private const val CHIBA_LON = 140.1061
    }
}
