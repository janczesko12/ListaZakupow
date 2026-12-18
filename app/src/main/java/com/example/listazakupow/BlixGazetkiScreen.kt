package com.example.listazakupow

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.graphics.Rect
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.input.pointer.pointerInput
import androidx.core.graphics.drawable.toBitmap
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text as MlKitText
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.math.max
import kotlin.math.sqrt
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.net.HttpURLConnection
import java.net.URL

private const val BLIX_FLYERS_RSS = "https://blix.pl/rss/gazetki"
private const val BLIX_SHOPS_RSS = "https://blix.pl/rss/sklepy"

private val POPULAR_SHOP_PRIORITY = listOf("lidl", "biedronka", "kaufland", "dino")
private val DEFAULT_POPULAR_SHOPS = setOf("lidl", "biedronka", "kaufland", "dino")
private val DEFAULT_POPULAR_SHOP_ENTRIES = listOf(
    BlixShop("Lidl", "lidl", "https://blix.pl/sklep/lidl/"),
    BlixShop("Biedronka", "biedronka", "https://blix.pl/sklep/biedronka/"),
    BlixShop("Kaufland", "kaufland", "https://blix.pl/sklep/kaufland/"),
    BlixShop("Dino", "dino", "https://blix.pl/sklep/dino/")
)

data class BlixShop(
    val name: String,
    val slug: String,
    val url: String
)

data class BlixFlyer(
    val title: String,
    val url: String,
    val validityLabel: String,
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
    val flyers: List<BlixFlyer>,
    val fromCache: Boolean = false
)

private object BlixRssRepository {
    suspend fun load(context: Context): BlixFeedData = withContext(Dispatchers.IO) {
        try {
            val shops = runCatching { readRss(BLIX_SHOPS_RSS) }
                .getOrDefault(emptyList())
                .mapNotNull { entry ->
                    val slug = Regex("/sklep/([^/]+)/?").find(entry.link)?.groupValues?.getOrNull(1)
                    if (slug.isNullOrBlank()) null else BlixShop(entry.title.trim(), slug, entry.link)
                }
                .distinctBy { it.slug }

            val shopNames = shops.associate { it.slug to it.name }
            val flyers = readRss(BLIX_FLYERS_RSS).mapNotNull { entry ->
                val dateRange = parseFlyerDateRange(entry.title) ?: return@mapNotNull null
                if (!dateRange.isCurrentWeek) return@mapNotNull null

                val slug = Regex("/sklep/([^/]+)/gazetka/").find(entry.link)?.groupValues?.getOrNull(1)
                    ?: return@mapNotNull null
                val shopName = shopNames[slug] ?: prettyShopName(slug)
                val title = entry.title.trim().ifBlank { "Gazetka " + shopName }
                BlixFlyer(title, entry.link, dateRange.label, slug, shopName)
            }.distinctBy { it.url }

            val fresh = BlixFeedData(shops.ifEmpty { fallbackShops() }, flyers)
            saveFeedCache(context, fresh)
            fresh
        } catch (e: Exception) {
            loadFeedCache(context)?.let { cached ->
                if (cached.flyers.isNotEmpty()) return@withContext cached.copy(fromCache = true)
            }
            throw e
        }
    }

    private const val FEED_CACHE_PREFS = "blix_feed_cache"
    private const val FEED_CACHE_KEY = "weekly_feed"

    private fun saveFeedCache(context: Context, feed: BlixFeedData) {
        runCatching {
            val root = org.json.JSONObject()
            val shops = org.json.JSONArray()
            feed.shops.forEach { shop ->
                shops.put(org.json.JSONObject().apply {
                    put("name", shop.name)
                    put("slug", shop.slug)
                    put("url", shop.url)
                })
            }
            val flyers = org.json.JSONArray()
            feed.flyers.forEach { flyer ->
                flyers.put(org.json.JSONObject().apply {
                    put("title", flyer.title)
                    put("url", flyer.url)
                    put("validityLabel", flyer.validityLabel)
                    put("shopSlug", flyer.shopSlug)
                    put("shopName", flyer.shopName)
                })
            }
            root.put("savedAt", System.currentTimeMillis())
            root.put("shops", shops)
            root.put("flyers", flyers)
            context.getSharedPreferences(FEED_CACHE_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(FEED_CACHE_KEY, root.toString())
                .apply()
        }
    }

    private fun loadFeedCache(context: Context): BlixFeedData? = runCatching {
        val raw = context.getSharedPreferences(FEED_CACHE_PREFS, Context.MODE_PRIVATE)
            .getString(FEED_CACHE_KEY, null) ?: return@runCatching null
        val root = org.json.JSONObject(raw)
        val savedAt = root.optLong("savedAt", 0L)
        val maxAge = 7L * 24L * 60L * 60L * 1000L
        if (savedAt <= 0L || System.currentTimeMillis() - savedAt > maxAge) return@runCatching null

        val shopsJson = root.optJSONArray("shops") ?: org.json.JSONArray()
        val shops = buildList {
            for (i in 0 until shopsJson.length()) {
                val item = shopsJson.optJSONObject(i) ?: continue
                add(BlixShop(item.optString("name"), item.optString("slug"), item.optString("url")))
            }
        }

        val flyersJson = root.optJSONArray("flyers") ?: org.json.JSONArray()
        val flyers = buildList {
            for (i in 0 until flyersJson.length()) {
                val item = flyersJson.optJSONObject(i) ?: continue
                val title = item.optString("title")
                val dateRange = parseFlyerDateRange(title) ?: continue
                if (!dateRange.isCurrentWeek) continue
                add(
                    BlixFlyer(
                        title = title,
                        url = item.optString("url"),
                        validityLabel = dateRange.label,
                        shopSlug = item.optString("shopSlug"),
                        shopName = item.optString("shopName")
                    )
                )
            }
        }
        if (flyers.isEmpty()) return@runCatching null
        BlixFeedData(shops.ifEmpty { fallbackShops() }, flyers, fromCache = true)
    }.getOrNull()



    suspend fun loadFlyerPages(address: String): List<String> = withContext(Dispatchers.IO) {
        // Keep the page URL list in memory: reopening the same flyer skips the HTML request.
        flyerPagesCache[address]?.let { return@withContext it }

        val html = readHtml(address).replace("\\/", "/")
        val matches = Regex("""(?i)(?:https?:)?//imgproxy\.blix\.pl/image/leaflet/[^"'\s<>]+""")
            .findAll(html)
            .map { it.value.replace("&amp;", "&").trimEnd(',', ')', ']', ';') }
            .filter { it.contains(".jpg", true) || it.contains(".jpeg", true) || it.contains(".webp", true) || it.contains(".png", true) }
            .toList()

        val byPage = linkedMapOf<String, String>()
        for (candidate in matches) {
            val absolute = if (candidate.startsWith("//")) "https:" + candidate else candidate
            val key = absolute.substringBefore('?')
            val previous = byPage[key]
            if (previous == null || bucketSize(absolute) > bucketSize(previous)) {
                byPage[key] = absolute
            }
        }
        val pages = byPage.values.toList()
        if (pages.isNotEmpty()) flyerPagesCache[address] = pages
        pages
    }

    suspend fun loadShopLogo(slug: String): String? = withContext(Dispatchers.IO) {
        shopLogoCache[slug]?.let { return@withContext it }
        val logo = runCatching {
            val html = readHtml("https://blix.pl/sklep/" + slug + "/").replace("\\/", "/")
            Regex("""(?i)(?:https?:)?//imgproxy\.blix\.pl/image/brand/[^"'\s<>]+""")
                .find(html)?.value
                ?.replace("&amp;", "&")
                ?.let { if (it.startsWith("//")) "https:" + it else it }
        }.getOrNull()
        if (!logo.isNullOrBlank()) shopLogoCache[slug] = logo
        logo
    }

    private val shopLogoCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val flyerPagesCache = java.util.concurrent.ConcurrentHashMap<String, List<String>>()

    private fun bucketSize(url: String): Int =
        Regex("""[?&]bucket=(\d+)""").find(url)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0

    private fun readHtml(address: String): String {
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = 12_000
        connection.readTimeout = 18_000
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36 ListaZakupow")
        connection.setRequestProperty("Accept", "text/html,application/xhtml+xml,*/*")
        try {
            if (connection.responseCode !in 200..299) {
                throw IllegalStateException("Blix zwrócił HTTP " + connection.responseCode)
            }
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun readRss(address: String): List<RssEntry> {
        var lastError: Exception? = null
        for (attempt in 0..2) {
            try {
                return readRssOnce(address)
            } catch (e: Exception) {
                lastError = e
                val retryable = e is java.io.IOException ||
                    e.message?.contains("HTTP 429", ignoreCase = true) == true ||
                    e.message?.contains("HTTP 5", ignoreCase = true) == true
                if (!retryable || attempt == 2) throw e
                Thread.sleep(700L * (attempt + 1))
            }
        }
        throw lastError ?: IllegalStateException("Nie udało się pobrać RSS Blix.")
    }

    private fun readRssOnce(address: String): List<RssEntry> {
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 20_000
        connection.instanceFollowRedirects = true
        connection.setRequestProperty(
            "User-Agent",
            "Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
        )
        connection.setRequestProperty("Accept", "application/rss+xml, application/xml, text/xml, */*")
        connection.setRequestProperty("Accept-Language", "pl-PL,pl;q=0.9,en-US;q=0.8")
        connection.setRequestProperty("Cache-Control", "no-cache")
        try {
            if (connection.responseCode !in 200..299) {
                throw java.io.IOException("Serwer Blix zwrócił HTTP " + connection.responseCode)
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
    xml.replace(Regex("""&(?!(amp|lt|gt|apos|quot|#\d+|#x[0-9A-Fa-f]+);)"""), "&amp;")


private data class FlyerDateRange(
    val label: String,
    val isCurrentWeek: Boolean
)

private fun parseFlyerDateRange(title: String): FlyerDateRange? {
    val match = Regex("""(?<!\d)(\d{1,2})[./](\d{1,2})\s*[-–]\s*(\d{1,2})[./](\d{1,2})(?!\d)""")
        .find(title) ?: return null

    val startDay = match.groupValues[1].toIntOrNull() ?: return null
    val startMonth = match.groupValues[2].toIntOrNull() ?: return null
    val endDay = match.groupValues[3].toIntOrNull() ?: return null
    val endMonth = match.groupValues[4].toIntOrNull() ?: return null

    val today = java.util.Calendar.getInstance()
    val utc = java.util.TimeZone.getTimeZone("UTC")
    val weekStart = java.util.GregorianCalendar(utc).apply {
        clear()
        set(today.get(java.util.Calendar.YEAR), today.get(java.util.Calendar.MONTH), today.get(java.util.Calendar.DAY_OF_MONTH))
    }
    val daysSinceMonday = (weekStart.get(java.util.Calendar.DAY_OF_WEEK) + 5) % 7
    weekStart.add(java.util.Calendar.DAY_OF_MONTH, -daysSinceMonday)
    val weekEndExclusive = (weekStart.clone() as java.util.Calendar).apply {
        add(java.util.Calendar.DAY_OF_MONTH, 7)
    }

    fun makeDate(year: Int, day: Int, month: Int): java.util.Calendar? {
        return try {
            java.util.GregorianCalendar(utc).apply {
                isLenient = false
                clear()
                set(year, month - 1, day)
                timeInMillis
            }
        } catch (_: Exception) {
            null
        }
    }

    val currentYear = today.get(java.util.Calendar.YEAR)
    for (year in (currentYear - 1)..(currentYear + 1)) {
        val start = makeDate(year, startDay, startMonth) ?: continue
        val endYear = if (endMonth < startMonth || (endMonth == startMonth && endDay < startDay)) year + 1 else year
        val end = makeDate(endYear, endDay, endMonth) ?: continue
        val durationDays = (end.timeInMillis - start.timeInMillis) / 86_400_000L
        val isShortWeeklyFlyer = durationDays in 0..6
        val overlapsCurrentWeek = !end.before(weekStart) && start.before(weekEndExclusive)
        if (isShortWeeklyFlyer && overlapsCurrentWeek) {
            return FlyerDateRange(match.value.replace('-', '–'), true)
        }
    }
    return null
}


private data class ProductOcrLine(
    val bounds: Rect,
    val cleanedText: String
)

private data class RankedProductOcrCluster(
    val lines: List<ProductOcrLine>,
    val distance: Float,
    val containsTouch: Boolean
)

private fun distanceToOcrLine(line: ProductOcrLine, x: Float, y: Float): Float {
    val rect = line.bounds
    val dx = max(max(rect.left.toFloat() - x, 0f), x - rect.right.toFloat())
    val dy = max(max(rect.top.toFloat() - y, 0f), y - rect.bottom.toFloat())
    return sqrt(dx * dx + dy * dy)
}

/**
 * Łączy wyłącznie fragmenty tekstu, które wyglądają na ten sam podpis produktu:
 * krótkie fragmenty w jednym wierszu albo kolejne linie o podobnym wyrównaniu.
 * Luźniejsze sąsiedztwo z innej kolumny nie wystarcza do połączenia.
 */
private fun areOcrLinesFromSameProduct(
    first: ProductOcrLine,
    second: ProductOcrLine,
    imageWidth: Int,
    imageHeight: Int
): Boolean {
    val a = first.bounds
    val b = second.bounds
    val minHeight = minOf(a.height(), b.height()).coerceAtLeast(1)

    val horizontalOverlap = max(0, minOf(a.right, b.right) - maxOf(a.left, b.left))
    val verticalOverlap = max(0, minOf(a.bottom, b.bottom) - maxOf(a.top, b.top))
    val horizontalOverlapRatio = horizontalOverlap.toFloat() /
        minOf(a.width(), b.width()).coerceAtLeast(1).toFloat()
    val verticalOverlapRatio = verticalOverlap.toFloat() /
        minOf(a.height(), b.height()).coerceAtLeast(1).toFloat()

    val horizontalGap = max(
        max(a.left - b.right, 0),
        max(b.left - a.right, 0)
    )
    val verticalGap = max(
        max(a.top - b.bottom, 0),
        max(b.top - a.bottom, 0)
    )

    // Fragmenty tego samego wiersza tekstu: muszą leżeć blisko siebie.
    if (verticalOverlapRatio >= 0.35f) {
        return horizontalOverlapRatio >= 0.25f ||
            horizontalGap <= max(minHeight * 1.1f, imageWidth * 0.008f)
    }

    // Kolejna linia nazwy: podobne wyrównanie i bardzo mała przerwa pionowa.
    val aligned = horizontalOverlapRatio >= 0.30f ||
        kotlin.math.abs(a.left - b.left) <= imageWidth * 0.025f
    val maxLineGap = max(minHeight * 0.85f, imageHeight * 0.006f)
    return aligned && verticalGap <= maxLineGap
}

private suspend fun recognizeProductAt(
    context: Context,
    imageUrl: String,
    touchX: Float,
    touchY: Float,
    viewWidth: Float,
    viewHeight: Float
): String? {
    if (viewWidth <= 0f || viewHeight <= 0f) return null

    val imageResult = context.imageLoader.execute(
        ImageRequest.Builder(context)
            .data(imageUrl)
            .allowHardware(false)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .diskCachePolicy(CachePolicy.ENABLED)
            .build()
    )
    val bitmap = imageResult.drawable?.toBitmap() ?: return null

    val image = InputImage.fromBitmap(bitmap, 0)
    val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    val recognizedText = try {
        suspendCancellableCoroutine<MlKitText> { continuation ->
            recognizer.process(image)
                .addOnSuccessListener { result ->
                    if (continuation.isActive) continuation.resume(result)
                }
                .addOnFailureListener { error ->
                    if (continuation.isActive) continuation.resumeWithException(error)
                }
        }
    } finally {
        recognizer.close()
    }

    // Przeliczenie punktu dotknięcia na piksele oryginalnej strony (ContentScale.Fit).
    val scale = minOf(viewWidth / bitmap.width.toFloat(), viewHeight / bitmap.height.toFloat())
    val renderedWidth = bitmap.width * scale
    val renderedHeight = bitmap.height * scale
    val imageLeft = (viewWidth - renderedWidth) / 2f
    val imageTop = (viewHeight - renderedHeight) / 2f
    val imageX = touchX - imageLeft
    val imageY = touchY - imageTop
    if (imageX !in 0f..renderedWidth || imageY !in 0f..renderedHeight) return null

    val x = (imageX / renderedWidth * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
    val y = (imageY / renderedHeight * bitmap.height).toInt().coerceIn(0, bitmap.height - 1)

    // Odrzucamy ceny, same liczby i krótkie etykiety promocyjne już przed wyborem
    // najbliższego podpisu — dzięki temu cena nie wygrywa z nazwą produktu.
    val ignoredLabels = setOf(
        "nowość", "nowosc", "promocja", "rabat", "bestseller",
        "hit", "hit cenowy", "super cena", "taniej", "gratis"
    )
    val lines = recognizedText.textBlocks
        .flatMap { it.lines }
        .mapNotNull { line ->
            val bounds = line.boundingBox ?: return@mapNotNull null
            val cleaned = cleanRecognizedProductName(line.text)
            val normalized = cleaned.lowercase().trim()
            if (cleaned.length < 3 ||
                cleaned.none { it.isLetter() } ||
                normalized in ignoredLabels
            ) {
                null
            } else {
                ProductOcrLine(Rect(bounds), cleaned)
            }
        }

    if (lines.isEmpty()) return null

    // Podział na lokalne grupy tekstu zamiast pobierania wszystkich linii z jednego
    // bloku ML Kit. Jeden blok może zawierać opisy kilku produktów obok siebie.
    val clusters = mutableListOf<MutableList<ProductOcrLine>>()
    lines.sortedWith(compareBy<ProductOcrLine> { it.bounds.top }.thenBy { it.bounds.left })
        .forEach { line ->
            val matchingClusters = clusters.indices.filter { index ->
                clusters[index].any { existing ->
                    areOcrLinesFromSameProduct(existing, line, bitmap.width, bitmap.height)
                }
            }

            if (matchingClusters.isEmpty()) {
                clusters += mutableListOf(line)
            } else {
                val targetIndex = matchingClusters.first()
                clusters[targetIndex] += line
                matchingClusters.drop(1).sortedDescending().forEach { otherIndex ->
                    clusters[targetIndex].addAll(clusters.removeAt(otherIndex))
                }
            }
        }

    val rankedClusters = clusters.map { cluster ->
        val distance = cluster.minOf { distanceToOcrLine(it, x.toFloat(), y.toFloat()) }
        val containsTouch = cluster.any { it.bounds.contains(x, y) }
        RankedProductOcrCluster(cluster, distance, containsTouch)
    }.sortedBy { it.distance }

    val best = rankedClusters.firstOrNull() ?: return null

    // Dotknięcie musi być blisko napisu produktu. Gdy palec wypada pomiędzy
    // dwoma różnymi podpisami w podobnej odległości, nie zgadujemy.
    val maxDistance = max(bitmap.width, bitmap.height) * 0.12f
    if (!best.containsTouch && best.distance > maxDistance) return null

    val ambiguityMargin = max(bitmap.width, bitmap.height) * 0.018f
    val secondBest = rankedClusters.getOrNull(1)
    if (!best.containsTouch &&
        secondBest != null &&
        secondBest.distance - best.distance < ambiguityMargin
    ) {
        return null
    }

    // Tylko ciasno połączone linie wybranego podpisu, posortowane w kolejności czytania.
    val titleText = best.lines
        .sortedWith(compareBy<ProductOcrLine> { it.bounds.top }.thenBy { it.bounds.left })
        .joinToString(" ") { it.cleanedText }
        .replace(Regex("""\s+"""), " ")
        .trim()

    return cleanRecognizedProductName(titleText).takeIf { it.isNotBlank() }
}

private fun cleanRecognizedProductName(raw: String): String {
    var value = raw
        .replace('\n', ' ')
        .replace('\r', ' ')
        .replace(Regex("""[•|]+"""), " ")
        .replace(Regex("""\s+"""), " ")
        .trim()

    // Remove prices, common promotion labels and technical measurements.
    value = value.replace(
        Regex("""(?i)\b(?:na\s+wagę|na\s+wadze|za\s+kg|cena\s+za\s+kg|promocja|hit\s+cenowy|super\s+cena|cena\s+regularna)\b"""),
        " "
    )
    value = value.replace(
        Regex("""(?i)\b\d+[,.]\d{2}\s*(?:zł|pln)?(?:\s*/\s*(?:kg|100\s*g|szt\.?))?"""),
        " "
    )
    value = value.replace(
        Regex("""(?i)\b\d+(?:[,.]\d+)?\s*(?:zł|pln)\b"""),
        " "
    )
    value = value.replace(
        Regex("""(?i)\b\d+(?:[,.]\d+)?\s*(?:mm|cm|m|w|kw|v|mah|ah|l|ml|kg|g|mg|bar|db|hz|rpm|obr\.?/min)\b"""),
        " "
    )
    value = value.replace(
        Regex("""(?i)\b\d+\s*(?:w|kw|v|mah|ah|bar|hz)\b"""),
        " "
    )
    value = value.replace(
        Regex("""(?i)\b(?:xxxl|xxl|xl|xs|s/m|m/l|one\s+size)\b"""),
        " "
    )
    value = value.replace(
        Regex("""(?i)\b\d+(?:[,.]\d+)?\s*(?:w\s+zestawie|szt\.?|elementów|elementy)\b"""),
        " "
    )

    // Cut technical / marketing suffixes that rarely belong to a shopping-list name.
    value = value.replace(
        Regex("""(?i)\s+(?:z\s+(?:otworem|wyświetlaczem|wyswietlaczem|akcesoriami|dodatkami|silnikiem|systemem|funkcją|funkcja|technologią|technologia)|o\s+mocy|o\s+pojemności|w\s+zestawie)\b.*$"""),
        " "
    )
    value = value.replace(Regex("""\([^)]*\d[^)]*\)"""), " ")
    value = value.replace(Regex("""\s*,\s*.*$"""), " ")
    value = value.replace(Regex("""\s+"""), " ").trim(' ', '•', '|', '-', '.', ',', ':', ';')

    if (value.isBlank()) return ""

    val lower = value.lowercase()

    // Normalize verbose catalogue labels to their useful product category.
    // Keep meaningful distinctions (for example, a blender type or a vacuum form).
    val canonicalNames = listOf(
        Regex("""\bwyciskark\w*""") to "Wyciskarka obrotowa",
        Regex("""\bsokowirówk\w*|\bsokowirowk\w*""") to "Sokowirówka",
        Regex("""\bblender\s+kielich\w*""") to "Blender kielichowy",
        Regex("""\bblender\s+ręczn\w*""") to "Blender ręczny",
        Regex("""\bblender\w*""") to "Blender",
        Regex("""\brobot\s+kuchenn\w*""") to "Robot kuchenny",
        Regex("""\b(?:mikser|mixer)\s+ręczn\w*|\bmikser\s+reczn\w*""") to "Mikser ręczny",
        Regex("""\b(?:mikser|mixer)\w*""") to "Mikser",
        Regex("""\bfrytkownic\w*""") to "Frytkownica beztłuszczowa",
        Regex("""\bekspres\w*""") to "Ekspres do kawy",
        Regex("""\b(?:odkurzacz)\s+pionow\w*""") to "Odkurzacz pionowy",
        Regex("""\brobot\s+sprzątając\w*|\brobot\s+sprzataj\w*""") to "Robot sprzątający",
        Regex("""\bczajnik\w*""") to "Czajnik elektryczny",
        Regex("""\bmaszynk\w*\s+do\s+mięs\w*|\bmaszynk\w*\s+do\s+mies\w*""") to "Maszynka do mięsa",
        Regex("""\bpateln\w*""") to "Patelnia",
        Regex("""\bgarn\w*""") to "Garnek",
        Regex("""\bgrill\w*""") to "Grill",
        Regex("""\btoster\w*""") to "Toster",
        Regex("""\bżelazk\w*|\bzelazk\w*""") to "Żelazko",
        Regex("""\bdeska\s+do\s+prasowani\w*""") to "Deska do prasowania",
        Regex("""\bsuszark\w*\s+do\s+włos\w*|\bsuszark\w*\s+do\s+wlos\w*""") to "Suszarka do włosów",
        Regex("""\bszczoteczk\w*\s+elektryczn\w*""") to "Szczoteczka elektryczna",
        Regex("""\bsmartfon\w*""") to "Smartfon",
        Regex("""\bsłuchawk\w*|\bsluchawk\w*""") to "Słuchawki"
    )
    canonicalNames.firstOrNull { (pattern, _) -> pattern.containsMatchIn(lower) }
        ?.let { return it.second }

    // For ordinary products keep the short leading product phrase; drop trailing
    // specifications and long advertising descriptions without changing the product.
    val words = value.split(Regex("""\s+""")).filter { it.isNotBlank() }
    val compact = words.take(7).joinToString(" ")
    return compact.take(56).trim()
}


private fun shopCategory(slug: String, name: String): String {
    val value = (slug + " " + name).lowercase()
    val grocery = listOf(
        "biedronka", "lidl", "kaufland", "aldi", "dino", "netto", "carrefour",
        "auchan", "zabka", "żabka", "stokrotka", "polo", "polomarket",
        "intermarche", "leclerc", "delikatesy", "lewian", "spolem", "społem",
        "topaz", "groszek", "abc", "chata-polska", "makro", "selgros",
        "frisco", "market", "spożyw", "spozyw"
    )
    val drugstore = listOf(
        "rossmann", "hebe", "natura", "super-pharm", "superpharm",
        "dm-drogerie", "droger", "doz"
    )
    return when {
        grocery.any { value.contains(it) } -> "grocery"
        drugstore.any { value.contains(it) } -> "drugstore"
        else -> "other"
    }
}

private fun shopCategoryOrder(slug: String, name: String): Int =
    when (shopCategory(slug, name)) {
        "grocery" -> 0
        "drugstore" -> 1
        else -> 2
    }

private fun shopCategoryLabel(category: String): String = when (category) {
    "grocery" -> "Spożywcze"
    "drugstore" -> "Drogerie"
    "other" -> "Pozostałe"
    else -> "Wszystkie"
}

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
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val readerPrefs = remember(context) {
        context.getSharedPreferences("blix_reader_settings", Context.MODE_PRIVATE)
    }

    var feed by remember { mutableStateOf(BlixFeedData(emptyList(), emptyList())) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var selectedShop by remember { mutableStateOf("all") }
    var popularShopSlugs by remember {
        mutableStateOf(
            readerPrefs.getStringSet("popular_shop_slugs", null)
                ?.toSet()
                ?.takeIf { it.isNotEmpty() }
                ?: DEFAULT_POPULAR_SHOPS
        )
    }
    var draftPopularShopSlugs by remember { mutableStateOf(popularShopSlugs) }
    var showPopularShopDialog by remember { mutableStateOf(false) }
    var selectedCategory by remember { mutableStateOf("all") }
    var sortMode by remember { mutableStateOf("recommended") }
    var sortMenuExpanded by remember { mutableStateOf(false) }
    var shopSearch by remember { mutableStateOf("") }
    var pagesPerView by remember {
        mutableIntStateOf(readerPrefs.getInt("pages_per_view", 1).let { if (it in listOf(1, 2, 4)) it else 1 })
    }
    var zoomedPageIndex by remember { mutableIntStateOf(-1) }
    var showPagePicker by remember { mutableStateOf(false) }
    var selectedFlyer by remember { mutableStateOf<BlixFlyer?>(null) }
    var flyerPages by remember { mutableStateOf<List<String>>(emptyList()) }
    var flyerPagesLoading by remember { mutableStateOf(false) }
    var flyerPagesError by remember { mutableStateOf<String?>(null) }
    var recognizingProduct by remember { mutableStateOf(false) }
    var draftProductName by remember { mutableStateOf("") }
    var showAddDialog by remember { mutableStateOf(false) }

    fun refresh() {
        scope.launch {
            loading = true
            error = null
            try {
                feed = BlixRssRepository.load(context)
                error = when {
                    feed.fromCache -> "Blix jest chwilowo niedostępny. Wyświetlam zapisane gazetki z tego tygodnia."
                    feed.flyers.isEmpty() -> "Blix nie zwrócił teraz żadnych gazetek. Spróbuj ponownie później."
                    else -> null
                }
            } catch (e: Exception) {
                error = "Nie udało się pobrać gazetek: ${e.message ?: "błąd połączenia"}"
            } finally {
                loading = false
            }
        }
    }


    fun recognizeProductFromPage(
        imageUrl: String,
        x: Float,
        y: Float,
        width: Float,
        height: Float
    ) {
        if (recognizingProduct) return
        recognizingProduct = true
        scope.launch {
            try {
                val productName = recognizeProductAt(
                    context = context,
                    imageUrl = imageUrl,
                    touchX = x,
                    touchY = y,
                    viewWidth = width,
                    viewHeight = height
                )
                if (productName.isNullOrBlank()) {
                    Toast.makeText(
                        context,
                        "Nie udało się pewnie przypisać nazwy. Przytrzymaj sam produkt lub jego nazwę bliżej środka.",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    draftProductName = productName
                    showAddDialog = true
                }
            } catch (e: Exception) {
                Toast.makeText(
                    context,
                    "Nie udało się rozpoznać tekstu: " + (e.message ?: "spróbuj ponownie"),
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                recognizingProduct = false
            }
        }
    }

    LaunchedEffect(Unit) { refresh() }
    LaunchedEffect(selectedFlyer?.url) {
        val flyer = selectedFlyer
        zoomedPageIndex = -1
        showPagePicker = false
        flyerPages = emptyList()
        flyerPagesError = null
        if (flyer != null) {
            flyerPagesLoading = true
            try {
                flyerPages = BlixRssRepository.loadFlyerPages(flyer.url)
                if (flyerPages.isEmpty()) {
                    flyerPagesError = "Nie udało się znaleźć stron tej gazetki."
                } else {
                    // Open the flyer in the normal reader first. Fullscreen is opened only
                    // when the user taps a specific page.
                    // Start downloading the first pages immediately, before the user scrolls.
                    // Coil performs these requests in the background and caches the result.
                    flyerPages.take(4).forEach { imageUrl ->
                        context.imageLoader.enqueue(
                            ImageRequest.Builder(context)
                                .data(imageUrl)
                                .memoryCachePolicy(CachePolicy.ENABLED)
                                .diskCachePolicy(CachePolicy.ENABLED)
                                .networkCachePolicy(CachePolicy.ENABLED)
                                .build()
                        )
                    }
                }
            } catch (e: Exception) {
                flyerPagesError = e.message ?: "Nie udało się pobrać stron gazetki."
            } finally {
                flyerPagesLoading = false
            }
        } else {
            flyerPagesLoading = false
        }
    }

    DisposableEffect(selectedFlyer) {
        onViewerVisibilityChanged(selectedFlyer != null)
        onDispose { onViewerVisibilityChanged(false) }
    }

    val popularShopOptions = remember(feed.shops) {
        (DEFAULT_POPULAR_SHOP_ENTRIES + feed.shops)
            .distinctBy { it.slug }
            .sortedWith(
                compareBy<BlixShop> {
                    val rank = POPULAR_SHOP_PRIORITY.indexOf(it.slug)
                    if (rank < 0) Int.MAX_VALUE else rank
                }.thenBy { it.name.lowercase() }
            )
    }

    val orderedShops = remember(feed.shops, shopSearch, popularShopSlugs, popularShopOptions) {
        val available = if (popularShopSlugs.isEmpty()) feed.shops else {
            popularShopOptions.filter { it.slug in popularShopSlugs }
        }
        available.filter {
            it.name.contains(shopSearch, true) || it.slug.contains(shopSearch, true)
        }.sortedWith(
            compareBy<BlixShop> {
                val rank = POPULAR_SHOP_PRIORITY.indexOf(it.slug)
                if (rank < 0) Int.MAX_VALUE else rank
            }.thenBy { shopCategoryOrder(it.slug, it.name) }
                .thenBy { it.name.lowercase() }
        )
    }

    val visibleFlyers = remember(
        feed.flyers, selectedShop, selectedCategory, sortMode, popularShopSlugs, shopSearch
    ) {
        val filtered = feed.flyers.filter { flyer ->
            (shopSearch.isNotBlank() || popularShopSlugs.isEmpty() || flyer.shopSlug in popularShopSlugs) &&
                (shopSearch.isBlank() || flyer.shopName.contains(shopSearch, true) || flyer.shopSlug.contains(shopSearch, true)) &&
                (selectedShop == "all" || flyer.shopSlug == selectedShop) &&
                (selectedCategory == "all" || shopCategory(flyer.shopSlug, flyer.shopName) == selectedCategory)
        }
        when (sortMode) {
            "az" -> filtered.sortedWith(compareBy<BlixFlyer> { it.shopName.lowercase() }.thenBy { it.title.lowercase() })
            "za" -> filtered.sortedWith(compareByDescending<BlixFlyer> { it.shopName.lowercase() }.thenBy { it.title.lowercase() })
            "title" -> filtered.sortedBy { it.title.lowercase() }
            else -> filtered.sortedWith(
                compareBy<BlixFlyer> {
                    val rank = POPULAR_SHOP_PRIORITY.indexOf(it.shopSlug)
                    if (rank < 0) Int.MAX_VALUE else rank
                }.thenBy { shopCategoryOrder(it.shopSlug, it.shopName) }
                    .thenBy { it.shopName.lowercase() }
                    .thenBy { it.title.lowercase() }
            )
        }
    }

    BackHandler(enabled = selectedFlyer != null) {
        when {
            showPagePicker -> showPagePicker = false
            zoomedPageIndex >= 0 -> zoomedPageIndex = -1
            else -> selectedFlyer = null
        }
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        if (selectedFlyer == null) {
            Column(
                Modifier.fillMaxSize().padding(start = 18.dp, top = 16.dp, end = 18.dp, bottom = 92.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("📰 Gazetki promocyjne", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        Text("Gazetki ważne w tym tygodniu • maks. 7 dni", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (feed.fromCache) {
                            Text(
                                "Tryb awaryjny: ostatnio zapisane gazetki",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                        }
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

                Text("Kategoria gazetek", style = MaterialTheme.typography.labelMedium)
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).animateContentSize(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    FilterButton("Wszystkie", selectedCategory == "all") { selectedCategory = "all"; selectedShop = "all" }
                    FilterButton("🛒 Spożywcze", selectedCategory == "grocery") { selectedCategory = "grocery"; selectedShop = "all" }
                    FilterButton("🧴 Drogerie", selectedCategory == "drugstore") { selectedCategory = "drugstore"; selectedShop = "all" }
                    FilterButton("Inne", selectedCategory == "other") { selectedCategory = "other"; selectedShop = "all" }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (popularShopSlugs.isEmpty()) "Wszystkie sklepy" else "Popularne sklepy",
                        style = MaterialTheme.typography.labelMedium
                    )
                    TextButton(
                        onClick = {
                            draftPopularShopSlugs = popularShopSlugs
                            showPopularShopDialog = true
                        },
                        modifier = Modifier.height(28.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                    ) { Text("Zmień ▾", style = MaterialTheme.typography.labelSmall) }
                    Spacer(Modifier.weight(1f))
                    Box {
                        TextButton(
                            onClick = { sortMenuExpanded = true },
                            modifier = Modifier.height(28.dp),
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                        ) {
                            Text(
                                "Sortuj: " + when (sortMode) {
                                    "az" -> "A–Z"
                                    "za" -> "Z–A"
                                    "title" -> "Nazwa gazetki"
                                    else -> "Polecane"
                                } + " ▾"
                            )
                        }
                        DropdownMenu(
                            expanded = sortMenuExpanded,
                            onDismissRequest = { sortMenuExpanded = false }
                        ) {
                            listOf(
                                "recommended" to "Polecane · Lidl, Biedronka, Kaufland, Dino",
                                "az" to "Sklep A–Z",
                                "za" to "Sklep Z–A",
                                "title" to "Nazwa gazetki A–Z"
                            ).forEach { (key, label) ->
                                DropdownMenuItem(
                                    text = { Text(label) },
                                    onClick = { sortMode = key; sortMenuExpanded = false }
                                )
                            }
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).animateContentSize(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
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
                            Text(error ?: "Brak krótkich gazetek obowiązujących w tym tygodniu.", style = MaterialTheme.typography.bodyMedium)
                            if (error != null) Button(onClick = { refresh() }) { Text("Spróbuj ponownie") }
                        }
                    }
                } else {
                    AnimatedContent(
                        targetState = visibleFlyers.size,
                        transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(100)) },
                        label = "flyer_count"
                    ) { count ->
                        Text(
                            "Dostępne gazetki: $count",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    LazyColumn(
                        Modifier.fillMaxWidth().weight(1f),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(visibleFlyers, key = { it.url }) { flyer ->
                            Card(
                                Modifier.fillMaxWidth().animateContentSize().clickable { selectedFlyer = flyer },
                                shape = RoundedCornerShape(18.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                            ) {
                                Row(
                                    Modifier.fillMaxWidth().padding(15.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    BlixShopLogo(
                                        slug = flyer.shopSlug,
                                        shopName = flyer.shopName,
                                        modifier = Modifier.size(58.dp)
                                    )
                                    Column(Modifier.weight(1f).padding(start = 12.dp, end = 8.dp)) {
                                        Text(flyer.shopName, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                        Text(
                                            flyer.title.removePrefix("Gazetka ${flyer.shopName} - "),
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            "Obowiązuje: " + flyer.validityLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1
                                        )
                                    }
                                    Text("›", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                }
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { selectedFlyer = null }) {
                        Text("←", style = MaterialTheme.typography.headlineSmall)
                    }
                    BlixShopLogo(
                        slug = selectedFlyer!!.shopSlug,
                        shopName = selectedFlyer!!.shopName,
                        modifier = Modifier.size(42.dp)
                    )
                    Column(Modifier.weight(1f).padding(start = 8.dp)) {
                        Text(selectedFlyer!!.shopName, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Text(selectedFlyer!!.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    TextButton(onClick = {
                        draftProductName = ""
                        showAddDialog = true
                    }) { Text("＋ Produkt") }
                    IconButton(onClick = { selectedFlyer = null }) {
                        Text("✕", style = MaterialTheme.typography.titleLarge)
                    }
                }
                HorizontalDivider()
                Text(
                    if (recognizingProduct) "Rozpoznaję nazwę produktu…"
                    else "Przytrzymaj produkt na stronie, aby rozpoznać jego nazwę i dodać go do listy.",
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    BlixViewModeMenu(
                        selectedPagesPerView = pagesPerView,
                        compact = true
                    ) { selectedMode ->
                        pagesPerView = selectedMode
                        readerPrefs.edit().putInt("pages_per_view", selectedMode).apply()
                    }
                }
                AnimatedContent(
                    targetState = pagesPerView,
                    transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(150)) },
                    label = "pages_per_view_label"
                ) { count ->
                    Text(
                        when (count) {
                            1 -> "Duży podgląd • jedna strona"
                            2 -> "Widok podwójny • dwie strony obok siebie"
                            else -> "Miniatury • cztery strony jednocześnie"
                        },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                when {
                    flyerPagesLoading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            CircularProgressIndicator()
                            Text("Pobieranie stron gazetki…")
                        }
                    }
                    flyerPages.isEmpty() -> Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(flyerPagesError ?: "Nie znaleziono stron gazetki.", style = MaterialTheme.typography.bodyMedium)
                            Button(onClick = {
                                try {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(selectedFlyer!!.url)))
                                } catch (_: Exception) {
                                }
                            }) { Text("Otwórz na stronie Blix") }
                        }
                    }
                    else -> AnimatedContent(
                        targetState = pagesPerView,
                        transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(150)) },
                        label = "flyer_page_layout"
                    ) { viewCount ->
                        if (viewCount == 1) {
                            LazyColumn(
                                Modifier.fillMaxSize(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                itemsIndexed(flyerPages, key = { _, url -> url }) { index, imageUrl ->
                                    FlyerPageTile(
                                        imageUrl = imageUrl,
                                        pageNumber = index + 1,
                                        pageCount = flyerPages.size,
                                        pageHeight = null,
                                        onTap = { zoomedPageIndex = index },
                                        onLongPress = { x, y, width, height ->
                                            recognizeProductFromPage(imageUrl, x, y, width, height)
                                        }
                                    )
                                }
                            }
                        } else {
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(2),
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(8.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                gridItemsIndexed(flyerPages, key = { _, url -> url }) { index, imageUrl ->
                                    FlyerPageTile(
                                        imageUrl = imageUrl,
                                        pageNumber = index + 1,
                                        pageCount = flyerPages.size,
                                        pageHeight = if (viewCount == 2) 340.dp else 205.dp,
                                        onTap = { zoomedPageIndex = index },
                                        onLongPress = { x, y, width, height ->
                                            recognizeProductFromPage(imageUrl, x, y, width, height)
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showPopularShopDialog) {
        AlertDialog(
            onDismissRequest = { showPopularShopDialog = false },
            title = { Text("Wybierz popularne sklepy") },
            text = {
                Column(
                    Modifier.fillMaxWidth()
                        .heightIn(max = 440.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        "Domyślnie zaznaczone są Lidl, Biedronka, Kaufland i Dino. Możesz zaznaczyć inne sklepy lub odznaczyć wszystkie, aby pokazywać pełną listę.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    popularShopOptions.forEach { shop ->
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                draftPopularShopSlugs = if (shop.slug in draftPopularShopSlugs) {
                                    draftPopularShopSlugs - shop.slug
                                } else {
                                    draftPopularShopSlugs + shop.slug
                                }
                            }.padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = shop.slug in draftPopularShopSlugs,
                                onCheckedChange = { checked ->
                                    draftPopularShopSlugs = if (checked) {
                                        draftPopularShopSlugs + shop.slug
                                    } else {
                                        draftPopularShopSlugs - shop.slug
                                    }
                                }
                            )
                            Text(shop.name, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    popularShopSlugs = draftPopularShopSlugs.toSet()
                    readerPrefs.edit().putStringSet("popular_shop_slugs", popularShopSlugs.toSet()).apply()
                    selectedShop = "all"
                    showPopularShopDialog = false
                }) { Text("ZAPISZ") }
            },
            dismissButton = {
                TextButton(onClick = { showPopularShopDialog = false }) { Text("ANULUJ") }
            }
        )
    }

    if (zoomedPageIndex in flyerPages.indices) {
        Dialog(
            onDismissRequest = { zoomedPageIndex = -1 },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.background,
                shape = RoundedCornerShape(0.dp)
            ) {
                Column(Modifier.fillMaxSize()) {
                    Row(
                        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        BlixViewModeMenu(
                            selectedPagesPerView = pagesPerView,
                            compact = true
                        ) { selectedMode ->
                            pagesPerView = selectedMode
                            readerPrefs.edit().putInt("pages_per_view", selectedMode).apply()
                            showPagePicker = false
                            if (selectedMode > 1) zoomedPageIndex = -1
                        }
                        Column(Modifier.weight(1f).padding(start = 6.dp)) {
                            Text(
                                selectedFlyer?.shopName.orEmpty(),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1
                            )
                            Text(
                                selectedFlyer?.title.orEmpty(),
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconButton(onClick = { showPagePicker = false; zoomedPageIndex = -1 }) {
                            Text("✕", style = MaterialTheme.typography.titleLarge)
                        }
                    }
                    Text(
                        "Przesuń w lewo lub prawo, aby zmienić stronę. Przytrzymaj produkt, aby rozpoznać jego nazwę i dodać go do listy.",
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Box(
                        Modifier.weight(1f).fillMaxWidth().pointerInput(zoomedPageIndex, flyerPages.size) {
                            var horizontalDistance = 0f
                            detectHorizontalDragGestures(
                                onHorizontalDrag = { change, dragAmount ->
                                    change.consume()
                                    horizontalDistance += dragAmount
                                },
                                onDragEnd = {
                                    when {
                                        horizontalDistance < -60f ->
                                            zoomedPageIndex = (zoomedPageIndex + 1).coerceAtMost(flyerPages.lastIndex)
                                        horizontalDistance > 60f ->
                                            zoomedPageIndex = (zoomedPageIndex - 1).coerceAtLeast(0)
                                    }
                                    horizontalDistance = 0f
                                },
                                onDragCancel = { horizontalDistance = 0f }
                            )
                        }
                    ) {
                        AnimatedContent(
                            targetState = zoomedPageIndex,
                            modifier = Modifier.fillMaxSize(),
                            transitionSpec = {
                                val movingForward = targetState > initialState
                                (slideInHorizontally(tween(320)) { width ->
                                    if (movingForward) width else -width
                                } + fadeIn(tween(250))) togetherWith
                                    (slideOutHorizontally(tween(320)) { width ->
                                        if (movingForward) -width else width
                                    } + fadeOut(tween(210)))
                            },
                            label = "smooth_flyer_page_transition"
                        ) { pageIndex ->
                            if (pageIndex in flyerPages.indices) {
                                LazyColumn(Modifier.fillMaxSize()) {
                                    item {
                                        FlyerPageTile(
                                            imageUrl = flyerPages[pageIndex],
                                            pageNumber = pageIndex + 1,
                                            pageCount = flyerPages.size,
                                            pageHeight = null,
                                            onTap = {},
                                            onLongPress = { x, y, width, height ->
                                                recognizeProductFromPage(flyerPages[pageIndex], x, y, width, height)
                                            }
                                        )
                                    }
                                }
                            }
                        }

                        FlyerPagePickerOverlay(
                            visible = showPagePicker,
                            pageCount = flyerPages.size,
                            pageUrls = flyerPages,
                            currentPage = zoomedPageIndex,
                            onDismiss = { showPagePicker = false },
                            onPageSelected = { pageIndex ->
                                zoomedPageIndex = pageIndex
                                showPagePicker = false
                            }
                        )
                    }
                    Column(
                        Modifier.fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surface)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(
                                enabled = zoomedPageIndex > 0,
                                onClick = { zoomedPageIndex = (zoomedPageIndex - 1).coerceAtLeast(0) }
                            ) { Text("‹", style = MaterialTheme.typography.headlineSmall) }
                            Spacer(Modifier.weight(1f))
                            TextButton(onClick = { showPagePicker = !showPagePicker }) {
                                Text(
                                    "Strona ${zoomedPageIndex + 1} / ${flyerPages.size}  ▾",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            Spacer(Modifier.weight(1f))
                            IconButton(
                                enabled = zoomedPageIndex < flyerPages.lastIndex,
                                onClick = { zoomedPageIndex = (zoomedPageIndex + 1).coerceAtMost(flyerPages.lastIndex) }
                            ) { Text("›", style = MaterialTheme.typography.headlineSmall) }
                        }
                        Box(
                            Modifier.fillMaxWidth().height(4.dp)
                                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(50))
                        ) {
                            Box(
                                Modifier.fillMaxWidth((zoomedPageIndex + 1).toFloat() / flyerPages.size.coerceAtLeast(1))
                                    .fillMaxHeight()
                                    .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(50))
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        var category by remember { mutableStateOf("glowna") }
        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            title = { Text("Dodaj produkt do listy") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = draftProductName,
                        onValueChange = { draftProductName = it },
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
                    if (draftProductName.isNotBlank()) {
                        onAddProduct(draftProductName.trim(), category)
                        draftProductName = ""
                        showAddDialog = false
                    }
                }, enabled = draftProductName.isNotBlank()) { Text("DODAJ") }
            },
            dismissButton = { TextButton(onClick = { showAddDialog = false }) { Text("ANULUJ") } }
        )
    }
}


@Composable
private fun FlyerPagePickerOverlay(
    visible: Boolean,
    pageCount: Int,
    pageUrls: List<String>,
    currentPage: Int,
    onDismiss: () -> Unit,
    onPageSelected: (Int) -> Unit
) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        AnimatedVisibility(
            visible = visible,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(tween(240)) { height -> height } + fadeIn(tween(180)),
            exit = slideOutVertically(tween(200)) { height -> height } + fadeOut(tween(150))
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
                tonalElevation = 8.dp,
                shadowElevation = 8.dp
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Wybierz stronę",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                "Podgląd każdej strony • ${currentPage + 1} z $pageCount",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        TextButton(onClick = onDismiss) { Text("Gotowe") }
                    }

                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        itemsIndexed(pageUrls, key = { index, url -> "$index-$url" }) { pageIndex, imageUrl ->
                            val isCurrent = pageIndex == currentPage
                            Column(
                                Modifier.width(104.dp)
                                    .clickable { onPageSelected(pageIndex) },
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Surface(
                                    modifier = Modifier.fillMaxWidth().height(142.dp)
                                        .then(
                                            if (isCurrent) Modifier.border(
                                                2.dp,
                                                MaterialTheme.colorScheme.primary,
                                                RoundedCornerShape(11.dp)
                                            ) else Modifier.border(
                                                1.dp,
                                                MaterialTheme.colorScheme.outlineVariant,
                                                RoundedCornerShape(11.dp)
                                            )
                                        ),
                                    shape = RoundedCornerShape(11.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant
                                ) {
                                    AsyncImage(
                                        model = imageUrl,
                                        contentDescription = "Podgląd strony ${pageIndex + 1}",
                                        modifier = Modifier.fillMaxSize().padding(3.dp),
                                        contentScale = ContentScale.Fit
                                    )
                                }
                                Text(
                                    "Strona ${pageIndex + 1}",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                    color = if (isCurrent) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BlixViewModeMenu(
    selectedPagesPerView: Int,
    compact: Boolean = false,
    onModeSelected: (Int) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(
            onClick = { expanded = true },
            contentPadding = PaddingValues(
                horizontal = if (compact) 4.dp else 8.dp,
                vertical = if (compact) 2.dp else 4.dp
            )
        ) {
            if (compact) {
                BlixViewModeHeading(iconSize = 23.dp, textStyle = MaterialTheme.typography.labelSmall)
            } else {
                BlixViewModeHeading()
            }
            Text("▾", style = MaterialTheme.typography.labelSmall)
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            listOf(
                1 to "1 strona na raz",
                2 to "2 strony obok siebie",
                4 to "4 strony jednocześnie"
            ).forEach { (count, label) ->
                DropdownMenuItem(
                    text = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(label)
                            if (selectedPagesPerView == count) {
                                Spacer(Modifier.width(10.dp))
                                Text("✓", color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    },
                    onClick = {
                        expanded = false
                        onModeSelected(count)
                    }
                )
            }
        }
    }
}

@Composable
private fun BlixViewModeHeading(
    iconSize: androidx.compose.ui.unit.Dp = 34.dp,
    textStyle: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.titleSmall
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            Modifier.size(iconSize)
                .border(2.dp, MaterialTheme.colorScheme.onSurface, RoundedCornerShape(9.dp))
                .padding(5.dp)
        ) {
            Column(
                Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                repeat(2) {
                    Row(
                        Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        repeat(2) {
                            Box(
                                Modifier.weight(1f)
                                    .fillMaxHeight()
                                    .border(1.3.dp, MaterialTheme.colorScheme.onSurface, RoundedCornerShape(3.dp))
                            )
                        }
                    }
                }
            }
        }
        Text(
            "WIDOK",
            style = textStyle,
            fontWeight = FontWeight.Bold,
            letterSpacing = if (iconSize < 30.dp) 1.sp else 1.7.sp,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun FlyerPageTile(
    imageUrl: String,
    pageNumber: Int,
    pageCount: Int,
    pageHeight: androidx.compose.ui.unit.Dp?,
    onTap: () -> Unit,
    onLongPress: (Float, Float, Float, Float) -> Unit
) {
    Column(
        Modifier.fillMaxWidth().animateContentSize(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            "Strona " + pageNumber + " / " + pageCount,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Card(
            modifier = Modifier.fillMaxWidth().animateContentSize(),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        ) {
            AsyncImage(
                model = imageUrl,
                contentDescription = "Strona " + pageNumber + " gazetki. Kliknij, aby powiększyć; przytrzymaj tekst produktu, aby go dodać.",
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (pageHeight == null) Modifier else Modifier.height(pageHeight))
                    .pointerInput(imageUrl) {
                        detectTapGestures(
                            onTap = { onTap() },
                            onLongPress = { offset ->
                                onLongPress(
                                    offset.x,
                                    offset.y,
                                    size.width.toFloat(),
                                    size.height.toFloat()
                                )
                            }
                        )
                    },
                contentScale = if (pageHeight == null) ContentScale.FillWidth else ContentScale.Fit
            )
        }
    }
}

@Composable
private fun BlixShopLogo(
    slug: String,
    shopName: String,
    modifier: Modifier = Modifier
) {
    var logoUrl by remember(slug) { mutableStateOf<String?>(null) }
    LaunchedEffect(slug) {
        logoUrl = BlixRssRepository.loadShopLogo(slug)
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center
    ) {
        if (!logoUrl.isNullOrBlank()) {
            AsyncImage(
                model = logoUrl,
                contentDescription = "Logo " + shopName,
                modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(16.dp)),
                contentScale = ContentScale.Crop
            )
        } else {
            Text(
                shopName.take(1).uppercase(),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
        }
    }
}

