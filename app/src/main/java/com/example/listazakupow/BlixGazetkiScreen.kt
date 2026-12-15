package com.example.listazakupow

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.net.HttpURLConnection
import java.net.URL

private const val BLIX_FLYERS_RSS = "https://blix.pl/rss/gazetki"
private const val BLIX_SHOPS_RSS = "https://blix.pl/rss/sklepy"

data class BlixShop(
    val name: String,
    val slug: String,
    val url: String
)

data class BlixFlyer(
    val title: String,
    val url: String,
    val publishedAt: String,
    val shopSlug: String,
    val shopName: String
)

private data class RssEntry(
    val title: String,
    val link: String,
    val publishedAt: String
)

private data class BlixFeedData(
    val shops: List<BlixShop>,
    val flyers: List<BlixFlyer>
)

private object BlixRssRepository {
    suspend fun load(): BlixFeedData = withContext(Dispatchers.IO) {
        val shops = runCatching { readRss(BLIX_SHOPS_RSS) }
            .getOrDefault(emptyList())
            .mapNotNull { entry ->
                val slug = Regex("/sklep/([^/]+)/?").find(entry.link)?.groupValues?.getOrNull(1)
                if (slug.isNullOrBlank()) null else BlixShop(entry.title.trim(), slug, entry.link)
            }
            .distinctBy { it.slug }

        val shopNames = shops.associate { it.slug to it.name }
        val flyers = readRss(BLIX_FLYERS_RSS).mapNotNull { entry ->
            val slug = Regex("/sklep/([^/]+)/gazetka/").find(entry.link)?.groupValues?.getOrNull(1)
                ?: return@mapNotNull null
            val shopName = shopNames[slug] ?: prettyShopName(slug)
            val title = entry.title.trim().ifBlank { "Gazetka $shopName" }
            BlixFlyer(title, entry.link, entry.publishedAt, slug, shopName)
        }
        BlixFeedData(shops.ifEmpty { fallbackShops() }, flyers)
    }

    private fun readRss(address: String): List<RssEntry> {
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = 12_000
        connection.readTimeout = 15_000
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", "ListaZakupow-Android")
        connection.setRequestProperty("Accept", "application/rss+xml, application/xml, text/xml, */*")
        try {
            if (connection.responseCode !in 200..299) {
                throw IllegalStateException("Serwer Blix zwrócił HTTP ${connection.responseCode}")
            }
            val parser = XmlPullParserFactory.newInstance().newPullParser()
            val xml = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            // Blix sometimes returns RSS with unescaped ampersands (for example in URLs).
            // Preserve valid XML entities and escape every other ampersand before parsing.
            parser.setInput(java.io.StringReader(escapeInvalidXmlEntities(xml)))

            val result = mutableListOf<RssEntry>()
            var event = parser.eventType
            var insideItem = false
            var title = ""
            var link = ""
            var date = ""

            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> when (parser.name.substringAfter(':').lowercase()) {
                        "item" -> {
                            insideItem = true
                            title = ""
                            link = ""
                            date = ""
                        }
                        "title" -> if (insideItem) title = parser.nextText().trim()
                        "link" -> if (insideItem) link = parser.nextText().trim()
                        "pubdate" -> if (insideItem) date = parser.nextText().trim()
                    }
                    XmlPullParser.END_TAG -> if (parser.name.substringAfter(':').equals("item", true)) {
                        if (insideItem && title.isNotBlank() && link.startsWith("https://")) {
                            result += RssEntry(title, link, date)
                        }
                        insideItem = false
                    }
                }
                event = parser.next()
            }
            return result
        } finally {
            connection.disconnect()
        }
    }

    private fun fallbackShops() = listOf(
        BlixShop("Biedronka", "biedronka", "https://blix.pl/sklep/biedronka/"),
        BlixShop("Lidl", "lidl", "https://blix.pl/sklep/lidl/"),
        BlixShop("Kaufland", "kaufland", "https://blix.pl/sklep/kaufland/"),
        BlixShop("Aldi", "aldi", "https://blix.pl/sklep/aldi/"),
        BlixShop("Dino", "dino", "https://blix.pl/sklep/dino/"),
        BlixShop("Netto", "netto", "https://blix.pl/sklep/netto/"),
        BlixShop("Carrefour", "carrefour", "https://blix.pl/sklep/carrefour/"),
        BlixShop("Rossmann", "rossmann", "https://blix.pl/sklep/rossmann/")
    )
}

private fun escapeInvalidXmlEntities(xml: String): String =
    xml.replace(Regex("""&(?!(amp|lt|gt|apos|quot|#\\d+|#x[0-9A-Fa-f]+);)"""), "&amp;")

private fun prettyShopName(slug: String): String =
    slug.split('-', '_').joinToString(" ") { word ->
        word.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
    }

@Composable
fun BlixGazetkiScreen(
    imie: String,
    sklepyListy: List<Sklep>,
    onViewerVisibilityChanged: (Boolean) -> Unit,
    onAddProduct: (String, String) -> Unit
) {
    var feed by remember { mutableStateOf(BlixFeedData(emptyList(), emptyList())) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var selectedShop by remember { mutableStateOf("all") }
    var shopSearch by remember { mutableStateOf("") }
    var selectedFlyer by remember { mutableStateOf<BlixFlyer?>(null) }
    var showAddDialog by remember { mutableStateOf(false) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    fun refresh() {
        scope.launch {
            loading = true
            error = null
            try {
                feed = BlixRssRepository.load()
                if (feed.flyers.isEmpty()) error = "Blix nie zwrócił teraz żadnych gazetek. Spróbuj ponownie później."
            } catch (e: Exception) {
                error = "Nie udało się pobrać gazetek: ${e.message ?: "błąd połączenia"}"
            } finally {
                loading = false
            }
        }
    }

    LaunchedEffect(Unit) { refresh() }
    DisposableEffect(selectedFlyer) {
        onViewerVisibilityChanged(selectedFlyer != null)
        onDispose { onViewerVisibilityChanged(false) }
    }

    val orderedShops = remember(feed.shops, shopSearch) {
        val priority = listOf("biedronka", "lidl", "kaufland", "aldi", "dino", "netto", "carrefour", "rossmann", "pepco", "action", "auchan", "zabka")
        val filtered = feed.shops.filter { it.name.contains(shopSearch, true) || it.slug.contains(shopSearch, true) }
        filtered.sortedWith(compareBy<BlixShop> {
            val index = priority.indexOf(it.slug)
            if (index < 0) Int.MAX_VALUE else index
        }.thenBy { if (priority.contains(it.slug)) "" else it.name.lowercase() })
    }

    val visibleFlyers = remember(feed.flyers, selectedShop) {
        if (selectedShop == "all") feed.flyers else feed.flyers.filter { it.shopSlug == selectedShop }
    }

    BackHandler(enabled = selectedFlyer != null) {
        val view = webView
        if (view?.canGoBack() == true) {
            view.goBack()
        } else {
            webView = null
            selectedFlyer = null
        }
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        if (selectedFlyer == null) {
            Column(
                Modifier.fillMaxSize().padding(start = 18.dp, top = 20.dp, end = 18.dp, bottom = 78.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("📰 Gazetki promocyjne", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        Text("Aktualne gazetki z Blix", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = { refresh() }, enabled = !loading) {
                        Text(if (loading) "Pobieranie…" else "⟳ Odśwież")
                    }
                }

                OutlinedTextField(
                    value = shopSearch,
                    onValueChange = { shopSearch = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    label = { Text("🔍 Szukaj sklepu") }
                )

                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterButton("Wszystkie", selectedShop == "all") { selectedShop = "all" }
                    orderedShops.forEach { shop ->
                        FilterButton(shop.name, selectedShop == shop.slug) { selectedShop = shop.slug }
                    }
                }

                if (loading && feed.flyers.isEmpty()) {
                    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                } else if (visibleFlyers.isEmpty()) {
                    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(if (error != null) "⚠️" else "🗞️", style = MaterialTheme.typography.displaySmall)
                            Text(error ?: "Brak gazetek dla tego sklepu.", style = MaterialTheme.typography.bodyMedium)
                            if (error != null) Button(onClick = { refresh() }) { Text("Spróbuj ponownie") }
                        }
                    }
                } else {
                    Text(
                        "Dostępne gazetki: ${visibleFlyers.size}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    LazyColumn(
                        Modifier.fillMaxWidth().weight(1f),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(visibleFlyers, key = { it.url }) { flyer ->
                            Card(
                                Modifier.fillMaxWidth().clickable { selectedFlyer = flyer },
                                shape = RoundedCornerShape(18.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                            ) {
                                Row(
                                    Modifier.fillMaxWidth().padding(15.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        Modifier.size(52.dp).background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(14.dp)),
                                        contentAlignment = Alignment.Center
                                    ) { Text("📰", style = MaterialTheme.typography.headlineSmall) }
                                    Column(Modifier.weight(1f).padding(start = 12.dp, end = 8.dp)) {
                                        Text(flyer.shopName, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                        Text(
                                            flyer.title.removePrefix("Gazetka ${flyer.shopName} - "),
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (flyer.publishedAt.isNotBlank()) {
                                            Text(flyer.publishedAt, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                                        }
                                    }
                                    Text("›", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                }
                Text(
                    "Gazetki są wyświetlane z serwisu Blix. Ich treść i grafiki pozostają na serwerach wydawcy.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = {
                        if (webView?.canGoBack() == true) webView?.goBack() else {
                            webView = null
                            selectedFlyer = null
                        }
                    }) { Text("←", style = MaterialTheme.typography.headlineSmall) }
                    Column(Modifier.weight(1f)) {
                        Text(selectedFlyer!!.shopName, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Text(selectedFlyer!!.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    TextButton(onClick = { showAddDialog = true }) { Text("＋ Produkt") }
                    IconButton(onClick = {
                        webView?.stopLoading()
                        webView = null
                        selectedFlyer = null
                    }) { Text("✕", style = MaterialTheme.typography.titleLarge) }
                }
                HorizontalDivider()
                BlixWebViewer(
                    url = selectedFlyer!!.url,
                    onWebViewCreated = { webView = it },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }

    if (showAddDialog) {
        var productName by remember { mutableStateOf("") }
        var category by remember { mutableStateOf("glowna") }
        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            title = { Text("Dodaj produkt do listy") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = productName,
                        onValueChange = { productName = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("Nazwa produktu") }
                    )
                    Text("Wybierz listę:", style = MaterialTheme.typography.labelLarge)
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterButton("🏠 Główna", category == "glowna") { category = "glowna" }
                        sklepyListy.forEach { shop ->
                            FilterButton("${shop.emoji} ${shop.nazwa}", category == shop.id) { category = shop.id }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (productName.isNotBlank()) {
                        onAddProduct(productName.trim(), category)
                        showAddDialog = false
                    }
                }, enabled = productName.isNotBlank()) { Text("DODAJ") }
            },
            dismissButton = { TextButton(onClick = { showAddDialog = false }) { Text("ANULUJ") } }
        )
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun BlixWebViewer(
    url: String,
    onWebViewCreated: (WebView) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    AndroidView(
        modifier = modifier,
        factory = {
            WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.useWideViewPort = true
                settings.loadWithOverviewMode = true
                settings.builtInZoomControls = true
                settings.displayZoomControls = false
                settings.javaScriptCanOpenWindowsAutomatically = false
                settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                webChromeClient = WebChromeClient()
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        val host = request.url.host.orEmpty().lowercase()
                        if (host == "blix.pl" || host.endsWith(".blix.pl")) return false
                        return try {
                            context.startActivity(Intent(Intent.ACTION_VIEW, request.url))
                            true
                        } catch (_: Exception) {
                            false
                        }
                    }
                }
                tag = url
                onWebViewCreated(this)
                loadUrl(url)
            }
        },
        update = { view ->
            if (view.tag != url) {
                view.tag = url
                view.loadUrl(url)
            }
            onWebViewCreated(view)
        },
        onRelease = { view ->
            view.stopLoading()
            view.destroy()
        }
    )
}
