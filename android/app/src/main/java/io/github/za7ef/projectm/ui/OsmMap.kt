// Copyright © 2026 za7ef
// 1.7.7: an in-house OpenStreetMap tile map (no map SDK, no third-party library).
// Raster tiles from tile.openstreetmap.org, fetched with HttpURLConnection, cached on the phone (memory + 14-day disk),
// drawn with Compose Canvas: pan, pinch, double-tap zoom, a pin and the user's dot.
// Only tile numbers go to OSM (like MapKit on iPhone sends them to Apple); the shared point itself stays E2E encrypted.
// Place search and reverse geocoding use the phone's own Geocoder; nearby places come from the OSM Overpass API.
package io.github.za7ef.projectm.ui

import io.github.za7ef.projectm.R
import io.github.za7ef.projectm.core.L

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.location.Geocoder
import android.location.Location
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.*

// MARK: tiles

object OsmTiles {
    const val TILE = 256.0
    const val MIN_Z = 2
    const val MAX_Z = 19
    private val mem = LruCache<String, ImageBitmap>(96)
    private val gate = Semaphore(4)                // OSM policy: few parallel connections
    private val loading = mutableSetOf<String>()
    private val failed = mutableMapOf<String, Long>()
    /** Bumped whenever a tile arrives, so maps redraw. */
    val tick = mutableIntStateOf(0)
    private val ua = "ProjectM-Android/1.7 (https://github.com/za7ef/project-m)"

    fun x(lon: Double, z: Int) = (lon + 180.0) / 360.0 * TILE * (1 shl z)
    fun y(lat: Double, z: Int): Double {
        val l = Math.toRadians(lat.coerceIn(-85.0511, 85.0511))
        return (1.0 - ln(tan(l) + 1.0 / cos(l)) / PI) / 2.0 * TILE * (1 shl z)
    }
    fun lon(x: Double, z: Int) = x / (TILE * (1 shl z)) * 360.0 - 180.0
    fun lat(y: Double, z: Int): Double {
        val n = PI - 2.0 * PI * y / (TILE * (1 shl z))
        return Math.toDegrees(atan(sinh(n)))
    }

    fun get(ctx: Context, z: Int, x: Int, y: Int, scope: kotlinx.coroutines.CoroutineScope): ImageBitmap? {
        val n = 1 shl z
        val xx = ((x % n) + n) % n
        if (y < 0 || y >= n) return null
        val key = "$z/$xx/$y"
        mem.get(key)?.let { return it }
        val now = System.currentTimeMillis()
        if ((failed[key] ?: 0L) > now - 20_000) return null
        synchronized(loading) { if (!loading.add(key)) return null }
        scope.launch(Dispatchers.IO) {
            try {
                val dir = File(ctx.cacheDir, "tiles").apply { mkdirs() }
                val f = File(dir, key.replace('/', '_') + ".png")
                var bytes: ByteArray? = if (f.exists() && now - f.lastModified() < 14L * 86_400_000) f.readBytes() else null
                if (bytes == null) bytes = gate.withPermit {
                    runCatching {
                        val c = URL("https://tile.openstreetmap.org/$key.png").openConnection() as HttpURLConnection
                        c.setRequestProperty("User-Agent", ua)
                        c.connectTimeout = 10_000; c.readTimeout = 15_000
                        try { if (c.responseCode == 200) c.inputStream.use { it.readBytes() } else null } finally { c.disconnect() }
                    }.getOrNull()
                }?.also { runCatching { f.writeBytes(it) } }
                val bmp = bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
                if (bmp != null) { mem.put(key, bmp); withContext(Dispatchers.Main) { tick.intValue++ } } else failed[key] = System.currentTimeMillis()
            } finally { synchronized(loading) { loading.remove(key) } }
        }
        return null
    }
}

/** Camera of one map: center and fractional zoom. */
class MapCamera(lat: Double, lon: Double, zoom: Double) {
    var lat by mutableDoubleStateOf(lat)
    var lon by mutableDoubleStateOf(lon)
    var zoom by mutableDoubleStateOf(zoom)
    fun moveTo(la: Double, lo: Double, z: Double? = null) { lat = la; lon = lo; if (z != null) zoom = z }
}

/**
 * The map. `pinAtCenter` draws the red center pin (picker); `pin` a fixed marker; `me` the blue dot.
 * `interactive = false` for the chat bubble card.
 */
@Composable
fun OsmMap(cam: MapCamera, modifier: Modifier = Modifier, interactive: Boolean = true, pin: Pair<Double, Double>? = null,
           me: Location? = null, onMoved: () -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current.density
    // tiles drawn a little larger than 1:1 px so street names stay readable on dense screens
    val tileScale = (density / 1.6f).coerceAtLeast(1f)
    @Suppress("UNUSED_VARIABLE") val t = OsmTiles.tick.intValue
    var size by remember { mutableStateOf(IntSize.Zero) }
    val g = if (!interactive) Modifier else Modifier
        .pointerInput(Unit) {
            detectTransformGestures { centroid, pan, zoomBy, _ ->
                val z0 = cam.zoom
                val iz = floor(z0).toInt()
                val px = tileScale * 2.0.pow(z0 - iz)
                // pan: move the center opposite to the finger
                var cx = OsmTiles.x(cam.lon, iz) - pan.x / px
                var cy = OsmTiles.y(cam.lat, iz) - pan.y / px
                if (zoomBy != 1f) {
                    val nz = (z0 + log2(zoomBy.toDouble())).coerceIn(OsmTiles.MIN_Z.toDouble(), OsmTiles.MAX_Z + 0.99)
                    // keep the point under the fingers still
                    val fx = cx + (centroid.x - size.width / 2f) / px
                    val fy = cy + (centroid.y - size.height / 2f) / px
                    val k = 2.0.pow(nz - z0)
                    cx = fx - (fx - cx) / k; cy = fy - (fy - cy) / k
                    val la = OsmTiles.lat(cy, iz); val lo = OsmTiles.lon(cx, iz)
                    cam.moveTo(la, lo, nz)
                } else cam.moveTo(OsmTiles.lat(cy, iz), OsmTiles.lon(cx, iz))
                onMoved()
            }
        }
        .pointerInput(Unit) {
            detectTapGestures(onDoubleTap = { cam.zoom = (cam.zoom + 1).coerceAtMost(OsmTiles.MAX_Z + 0.99); onMoved() })
        }
    Box(modifier.background(Color(0xFFE8E4DC)).onSizeChanged { size = it }.then(g)) {
        Canvas(Modifier.fillMaxSize()) {
            val iz = floor(cam.zoom).toInt().coerceIn(OsmTiles.MIN_Z, OsmTiles.MAX_Z)
            val px = (tileScale * 2.0.pow(cam.zoom - iz)).toFloat()
            val cx = OsmTiles.x(cam.lon, iz); val cy = OsmTiles.y(cam.lat, iz)
            val ts = (OsmTiles.TILE * px).toFloat()
            val left = cx - size.width / 2.0 / px; val top = cy - size.height / 2.0 / px
            val tx0 = floor(left / OsmTiles.TILE).toInt(); val ty0 = floor(top / OsmTiles.TILE).toInt()
            val tx1 = floor((left + size.width / px) / OsmTiles.TILE).toInt(); val ty1 = floor((top + size.height / px) / OsmTiles.TILE).toInt()
            for (ty in ty0..ty1) for (tx in tx0..tx1) {
                val sx = ((tx * OsmTiles.TILE - left) * px).toFloat(); val sy = ((ty * OsmTiles.TILE - top) * px).toFloat()
                val img = OsmTiles.get(ctx, iz, tx, ty, scope)
                if (img != null) drawImage(img, dstOffset = IntOffset(sx.roundToInt(), sy.roundToInt()),
                    dstSize = IntSize(ceil(ts).toInt() + 1, ceil(ts).toInt() + 1))
            }
            fun screen(la: Double, lo: Double) = Offset(((OsmTiles.x(lo, iz) - left) * px).toFloat(), ((OsmTiles.y(la, iz) - top) * px).toFloat())
            me?.let { l ->
                val p = screen(l.latitude, l.longitude)
                val mpp = 156543.03392 * cos(Math.toRadians(l.latitude)) / (1 shl iz) / px * tileScale   // metres per screen px
                val r = (l.accuracy / mpp * tileScale).toFloat()
                if (r > 14f) drawCircle(Color(0xFF0A84FF).copy(alpha = 0.15f), r, p)
                drawCircle(Color.White, 9.dp.toPx(), p)
                drawCircle(Color(0xFF0A84FF), 6.5.dp.toPx(), p)
            }
            pin?.let { (la, lo) -> drawPin(screen(la, lo)) }
        }
        Text("© OpenStreetMap", fontSize = 9.sp, color = Color(0xFF333333),
            modifier = Modifier.align(Alignment.BottomStart).background(Color.White.copy(alpha = 0.7f)).padding(horizontal = 4.dp, vertical = 1.dp))
    }
}


private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawPin(tip: Offset) {
    val r = 11.dp.toPx()
    val c = Offset(tip.x, tip.y - r * 2.2f)
    val path = androidx.compose.ui.graphics.Path().apply {
        moveTo(tip.x, tip.y); lineTo(c.x - r * 0.75f, c.y + r * 0.6f); lineTo(c.x + r * 0.75f, c.y + r * 0.6f); close()
    }
    drawPath(path, Color(0xFFFF3B30))
    drawCircle(Color(0xFFFF3B30), r, c)
    drawCircle(Color.White, r * 0.38f, c)
    drawCircle(Color.Black.copy(alpha = 0.2f), r, c, style = Stroke(1f))
}

// MARK: places

data class MapPlace(val name: String, val detail: String, val lat: Double, val lon: Double)

/** Place search on the phone's own geocoder (no third-party service from the app). */
suspend fun searchPlaces(ctx: Context, q: String, near: Pair<Double, Double>?): List<MapPlace> = withContext(Dispatchers.IO) {
    if (!Geocoder.isPresent()) return@withContext emptyList()
    runCatching {
        val g = Geocoder(ctx, io.github.za7ef.projectm.core.L.arLocale())
        @Suppress("DEPRECATION")
        val r = if (near != null) g.getFromLocationName(q, 20, near.first - 0.3, near.second - 0.3, near.first + 0.3, near.second + 0.3)
            ?.takeIf { it.isNotEmpty() } ?: g.getFromLocationName(q, 20) else g.getFromLocationName(q, 20)
        (r ?: emptyList()).map { a ->
            MapPlace(a.featureName ?: a.thoroughfare ?: q,
                listOfNotNull(a.thoroughfare, a.subLocality, a.locality).distinct().filter { it != a.featureName }.joinToString(L.s(R.string.s0064)),
                a.latitude, a.longitude)
        }
    }.getOrDefault(emptyList())
}

/** Named shops, cafés, restaurants, mosques… within 800 m, from the OSM Overpass API, nearest first. */
suspend fun nearbyPlaces(lat: Double, lon: Double): List<MapPlace> = withContext(Dispatchers.IO) {
    runCatching {
        val q = "[out:json][timeout:10];(node(around:800,$lat,$lon)[name][~\"^(amenity|shop|tourism|leisure)$\"~\".\"];);out 40;"
        val c = URL("https://overpass-api.de/api/interpreter?data=" + URLEncoder.encode(q, "UTF-8")).openConnection() as HttpURLConnection
        c.setRequestProperty("User-Agent", "ProjectM-Android/1.7 (https://github.com/za7ef/project-m)")
        c.connectTimeout = 10_000; c.readTimeout = 15_000
        val body = try { if (c.responseCode == 200) c.inputStream.bufferedReader().readText() else null } finally { c.disconnect() } ?: return@runCatching emptyList()
        val arr = JSONObject(body).optJSONArray("elements") ?: return@runCatching emptyList()
        (0 until arr.length()).mapNotNull { i ->
            val e = arr.getJSONObject(i); val tags = e.optJSONObject("tags") ?: return@mapNotNull null
            val name = tags.optString("name:ar").ifEmpty { tags.optString("name") }.ifEmpty { return@mapNotNull null }
            val kind = tags.optString("amenity").ifEmpty { tags.optString("shop") }.ifEmpty { tags.optString("tourism") }.ifEmpty { tags.optString("leisure") }
            MapPlace(name, placeKind(kind), e.optDouble("lat"), e.optDouble("lon"))
        }.sortedBy { dist(lat, lon, it.lat, it.lon) }.take(25)
    }.getOrDefault(emptyList())
}

private fun placeKind(k: String) = when (k) {
    "restaurant", "fast_food" -> L.s(R.string.s0949); "cafe" -> L.s(R.string.s0970); "place_of_worship" -> L.s(R.string.s0935); "pharmacy" -> L.s(R.string.s0746)
    "hospital", "clinic" -> L.s(R.string.s0933); "bank", "atm" -> L.s(R.string.s0472); "fuel" -> L.s(R.string.s0918); "school" -> L.s(R.string.s0921)
    "hotel" -> L.s(R.string.s0783); "park" -> L.s(R.string.s0652); "supermarket", "convenience" -> L.s(R.string.s0466); "bakery" -> L.s(R.string.s0919)
    else -> if (k.isEmpty()) "" else L.s(R.string.s0983)
}

fun dist(a: Double, b: Double, c: Double, d: Double): Double {
    val r = 6_371_000.0; val p1 = Math.toRadians(a); val p2 = Math.toRadians(c)
    val dp = p2 - p1; val dl = Math.toRadians(d - b)
    val h = sin(dp / 2).pow(2) + cos(p1) * cos(p2) * sin(dl / 2).pow(2)
    return 2 * r * asin(sqrt(h))
}

// MARK: picker (iOS LocationPickerSheet)

@Composable
fun LocationSheet(peerName: String, onSend: (Double, Double, String?) -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val cam = remember { MapCamera(21.4225, 39.8262, 5.0) }
    var me by remember { mutableStateOf<Location?>(null) }
    var state by remember { mutableStateOf("finding") }   // finding · ready · denied · off
    var attempt by remember { mutableIntStateOf(0) }
    var moved by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<MapPlace>>(emptyList()) }
    var nearby by remember { mutableStateOf<List<MapPlace>>(emptyList()) }
    var centered by remember { mutableStateOf(false) }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r.values.any { it }) attempt++ else state = "denied"
    }
    BackHandler(onBack = onDismiss)
    LaunchedEffect(attempt) {
        val granted = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!granted) { if (attempt == 0) perm.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) else state = "denied"; return@LaunchedEffect }
        state = "finding"
        val l = currentLocation(ctx)
        if (l == null) { state = "off"; return@LaunchedEffect }
        me = l; state = "ready"
        if (!centered) { cam.moveTo(l.latitude, l.longitude, 16.5); centered = true; moved = false }
        nearby = nearbyPlaces(l.latitude, l.longitude)
    }
    LaunchedEffect(query) {
        val q = query.trim()
        if (q.isEmpty()) { results = emptyList(); return@LaunchedEffect }
        delay(400)   // debounce typing
        results = searchPlaces(ctx, q, me?.let { it.latitude to it.longitude } ?: (cam.lat to cam.lon))
    }
    fun send(lat: Double, lon: Double, label: String?, reverse: Boolean = false) {
        if (label != null || !reverse) { onSend(lat, lon, label); onDismiss(); return }
        scope.launch { val n = placeName(ctx, lat, lon); onSend(lat, lon, n); onDismiss() }
    }
    FullScreen(onDismiss) {
        Column(Modifier.fillMaxSize().padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 56.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).glass(RoundedCornerShape(14.dp)).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Glyph(PMIcon.search, PM.secondary, Modifier.size(16.dp))
                Box(Modifier.weight(1f).padding(start = 8.dp)) {
                    if (query.isEmpty()) Text(L.s(R.string.s0175), color = PM.tertiary, fontSize = 17.sp)
                    BasicTextField(query, { query = it }, singleLine = true, cursorBrush = SolidColor(PM.accent),
                        textStyle = TextStyle(color = PM.text, fontSize = 17.sp), modifier = Modifier.fillMaxWidth())
                }
            }
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    OsmMap(cam, Modifier.fillMaxSize(), me = me, onMoved = {
                        val l = me
                        moved = l == null || dist(l.latitude, l.longitude, cam.lat, cam.lon) > 25
                    })
                    if (moved) Canvas(Modifier.fillMaxSize()) {
                        drawPinAt(Offset(size.width / 2, size.height / 2))
                    }
                    Box(Modifier.align(Alignment.BottomEnd).padding(12.dp)) {
                        GlassCircleButton(PMIcon.location, L.s(R.string.s0349), tint = PM.accent, size = 48.dp) {
                            me?.let { cam.moveTo(it.latitude, it.longitude, max(cam.zoom, 16.0)); moved = false } ?: run { attempt++ }
                        }
                    }
                }
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 30.dp)) {
                if (query.isNotBlank()) {
                    item { IOSHeader(L.s(R.string.s1008)) }
                    item {
                        IOSCard(top = 0) {
                            if (results.isEmpty()) IOSRow(L.s(R.string.s0848), color = PM.secondary)
                            results.forEach { p -> PlaceRow(PMIcon.pin, PM.accent, p.name, p.detail) { send(p.lat, p.lon, if (p.detail.isEmpty()) p.name else p.name + L.s(R.string.s0064) + p.detail) } }
                        }
                    }
                } else {
                    item {
                        IOSCard {
                            if (moved) PlaceRow(PMIcon.pin, PM.danger, L.s(R.string.s0121), L.s(R.string.s0435)) { send(cam.lat, cam.lon, null) }
                            val l = me
                            PlaceRow(PMIcon.location, Color(0xFF0A84FF), L.s(R.string.s0120), when (state) {
                                "denied" -> L.s(R.string.s0213)
                                "off" -> L.s(R.string.s0539)
                                "finding" -> L.s(R.string.s0642)
                                else -> L.s(R.string.s0699, l?.accuracy?.roundToInt() ?: 0)
                            }, enabled = l != null || state != "finding") {
                                when {
                                    l != null -> send(l.latitude, l.longitude, null, reverse = true)
                                    state == "denied" -> perm.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                                    else -> attempt++
                                }
                            }
                        }
                        IOSFooter(L.s(R.string.s1084, peerName))
                    }
                    if (nearby.isNotEmpty()) {
                        item { IOSHeader(L.s(R.string.s0096)) }
                        item {
                            IOSCard(top = 0) {
                                nearby.forEach { p -> PlaceRow(PMIcon.pin, PM.accent, p.name, p.detail) { send(p.lat, p.lon, if (p.detail.isEmpty()) p.name else p.name + L.s(R.string.s0064) + p.detail) } }
                            }
                        }
                    }
                }
            }
        }
        SoftTopBar(L.s(R.string.s0423), leading = { androidx.compose.material3.TextButton(onDismiss) { Text(L.s(R.string.s0152), color = PM.accent) } })
    }
}

@Composable
private fun PlaceRow(icon: PMIcon, tint: Color, title: String, sub: String, enabled: Boolean = true, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(horizontal = 16.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(38.dp).clip(CircleShape).background(tint), contentAlignment = Alignment.Center) { Glyph(icon, Color.White, Modifier.size(19.dp)) }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (sub.isNotEmpty()) Text(sub, fontSize = 13.sp, color = PM.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawPinAt(tip: Offset) = drawPin(tip)

// MARK: viewer (iOS LocationViewer)

@Composable
fun LocationViewer(lat: Double, lon: Double, place: String?, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val cam = remember { MapCamera(lat, lon, 16.0) }
    BackHandler(onBack = onClose)
    FullScreen(onClose) { Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            OsmMap(cam, Modifier.fillMaxSize(), pin = lat to lon)
        }
        Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(12.dp).fillMaxWidth()
            .glass(RoundedCornerShape(26.dp)).padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            place?.let { Text(it, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 2, textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.weight(1f).clip(RoundedCornerShape(50)).glass(RoundedCornerShape(50)).clickable { openMap(ctx, lat, lon, place) }.padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                    Text(L.s(R.string.s0781), fontSize = 15.sp, fontWeight = FontWeight.Medium)
                }
                Box(Modifier.weight(1f).clip(RoundedCornerShape(50)).background(PM.accent).clickable { openDirections(ctx, lat, lon) }.padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                    Text(L.s(R.string.s0263), fontSize = 15.sp, fontWeight = FontWeight.Medium, color = Color.White)
                }
            }
        }
        Box(Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(12.dp)) { GlassCircleButton(PMIcon.close, L.s(R.string.s0150)) { onClose() } }
    } }
}

fun openDirections(ctx: Context, lat: Double, lon: Double) {
    val i = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("google.navigation:q=$lat,$lon"))
    runCatching { ctx.startActivity(i) }.onFailure {
        runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
            android.net.Uri.parse("https://www.openstreetmap.org/directions?route=%3B$lat%2C$lon"))) }
    }
}
