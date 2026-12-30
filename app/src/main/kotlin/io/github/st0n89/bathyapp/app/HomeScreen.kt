package io.github.st0n89.bathyapp.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.st0n89.bathyapp.core.emodnet.EmodnetWcs
import io.github.st0n89.bathyapp.core.geo.Coastlines
import io.github.st0n89.bathyapp.core.geo.GlobeMath
import io.github.st0n89.bathyapp.core.geo.GlobeColors
import io.github.st0n89.bathyapp.core.geo.TileMath
import io.github.st0n89.bathyapp.core.geo.TileOverlay
import io.github.st0n89.bathyapp.core.geo.composeTileOverlay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

private val Accent = Color(0xFF3FA9D9)
private val GridBox = Color(0xFF7CFC9A)

/** Selection scale limits for the size slider (6° x 4° at k = 1). */
private const val K_MIN = 3.33e-4
private const val K_MAX = 20.0

/** Globe zoom bounds (0.8 fits the whole disc, 400 is enough for ~1 km areas). */
private const val ZOOM_MIN = 0.8f
private const val ZOOM_MAX = 400f

/** Pixel budget for the shaded-sphere bitmap (rendered each frame). */
private const val SHADE_PIXELS = 160_000

/**
 * Camera pixel budget for the idle high-detail redraw: after gestures/flings settle,
 * the visible window is re-rendered at screen resolution in the background.
 */
private const val DETAIL_PIXELS = 1_300_000L

/** Debounce before the idle detail render kicks in. */
private const val DETAIL_DELAY_MS = 220L

/**
 * Online satellite layer: debounce before tiles for the visible window are
 * fetched (same settle rule as the detail pass, so drags do not spam ESRI).
 */
private const val SAT_DELAY_MS = 260L

/**
 * Lowest tile zoom worth fetching: below z7 the local 16384px texture is at
 * least as sharp as ESRI's global mosaic, so overview views stay offline.
 */
private const val SAT_MIN_ZOOM = 6

@Composable
fun HomeScreen(vm: AppViewModel, state: AppUiState) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) vm.openLocalFile(context, uri) }

    // ---- selection bbox from state ----
    val w = state.west.toDoubleOrNull() ?: 3.0
    val s = state.south.toDoubleOrNull() ?: 53.5
    val e = state.east.toDoubleOrNull() ?: 9.0
    val n = state.north.toDoubleOrNull() ?: 57.5
    val selCLon = GlobeMath.normLon((w + e) / 2.0)
    val selCLat = GlobeMath.normLat((s + n) / 2.0)
    val spanLon = (e - w).coerceAtLeast(0.002)
    val spanLat = (n - s).coerceAtLeast(0.002)

    // ---- globe view state ----
    var centerLon by remember { mutableStateOf(selCLon) }
    var centerLat by remember { mutableStateOf(selCLat) }
    var zoom by remember { mutableStateOf(1f) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var detailBmp by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    /** Disc-coord window [gx0, gy0, gx1, gy1] the detail bitmap was rendered for. */
    var detailWin by remember { mutableStateOf<FloatArray?>(null) }
    val detailAlpha = remember { Animatable(0f) }
    var interacting by remember { mutableStateOf(false) }
    var flingJob by remember { mutableStateOf<Job?>(null) }
    var showCoords by remember { mutableStateOf(false) }
    var showAdvanced by remember { mutableStateOf(false) }
    var showSaveSituation by remember { mutableStateOf(false) }
    var situationName by remember { mutableStateOf("") }
    var showGestureHint by remember { mutableStateOf(true) }
    var lastTapUp by remember { mutableStateOf(0L) }
    var lastTapPos by remember { mutableStateOf(Offset.Zero) }

    LaunchedEffect(interacting) {
        if (interacting) showGestureHint = false
    }

    // ---- optional online satellite layer (ESRI World Imagery tiles) ----
    val satSource = remember { EsriTileSource(context) }
    /** Geo-referenced high-res patch over the globe; sampled like the texture. */
    var satOverlay by remember { mutableStateOf<TileOverlay?>(null) }
    var satStatus by remember { mutableStateOf<String?>(null) }
    val satelliteOn = state.satelliteOnline
    LaunchedEffect(satelliteOn) {
        if (!satelliteOn) {
            satOverlay = null
            satStatus = null
        }
    }

    // Live snapshots for the gesture handler: pointerInput keeps the closure
    // it was created with, but MutableState reads always see current values.
    var snapW by remember { mutableStateOf(w) }
    var snapS by remember { mutableStateOf(s) }
    var snapE by remember { mutableStateOf(e) }
    var snapN by remember { mutableStateOf(n) }
    var snapCLat by remember { mutableStateOf(selCLat) }
    var snapCLon by remember { mutableStateOf(selCLon) }
    var loadingActive by remember { mutableStateOf(state.loading) }
    LaunchedEffect(state.west, state.east, state.south, state.north, state.loading) {
        snapW = w; snapS = s; snapE = e; snapN = n
        snapCLat = selCLat; snapCLon = selCLon
        loadingActive = state.loading
    }

    val coasts = remember {
        runCatching { context.assets.open("coast_50m.txt").use { Coastlines.read(it) } }.getOrNull()
    }
    // The 21600x10800 texture parses and builds its mip pyramid in several
    // seconds; doing that inside remember() would freeze composition (input
    // dispatch timeout risk). Load it off the main thread instead; until it
    // arrives the globe draws vectors only, same as the missing-asset path.
    var globeTex by remember { mutableStateOf<GlobeColors?>(null) }
    LaunchedEffect(Unit) {
        globeTex = withContext(Dispatchers.Default) {
            runCatching { GlobeColors.read("ne1_50m.txt") { p -> context.assets.open(p) } }.getOrNull()
        }
    }

    // Online satellite layer: once the view settles, determine the visible
    // geographic bbox, pick a mercator tile zoom that beats the local
    // texture there, and compose the tiles into one geo-referenced overlay
    // bitmap. The overlay is sampled per-pixel by BOTH render passes, so it
    // stays perfectly aligned with the coastlines while the globe moves; a
    // cancelled fetch (view changed again) never publishes its result.
    LaunchedEffect(satelliteOn, centerLat, centerLon, zoom, canvasSize) {
        if (!satelliteOn || canvasSize.width < 2 || canvasSize.height < 2) return@LaunchedEffect
        delay(SAT_DELAY_MS)
        val rPx = min(canvasSize.width, canvasSize.height) * 0.44f * zoom
        val win = visibleWindow(canvasSize.width, canvasSize.height, rPx)
        val cLat0 = centerLat
        val cLon0 = centerLon
        var latMin = 90.0
        var latMax = -90.0
        var lonMin = 1.0
        var lonMax = -1.0
        for (jy in 0..6) {
            for (ix in 0..6) {
                var gx = win[0] + (win[2] - win[0]) * ix / 6.0
                var gy = win[1] + (win[3] - win[1]) * jy / 6.0
                val rho = sqrt(gx * gx + gy * gy)
                if (rho > 0.999) {
                    val f = 0.999 / rho
                    gx *= f
                    gy *= f
                }
                val ll = GlobeMath.unprojectUnit(gx, gy, cLat0, cLon0) ?: continue
                latMin = min(latMin, ll.first)
                latMax = max(latMax, ll.first)
                val rel = shortestLonDelta(cLon0, ll.second)
                lonMin = min(lonMin, rel)
                lonMax = max(lonMax, rel)
            }
        }
        if (lonMax <= lonMin || latMax <= latMin) return@LaunchedEffect
        val lonPad = 0.05 * (lonMax - lonMin)
        val west = cLon0 + lonMin - lonPad
        val east = cLon0 + lonMax + lonPad
        val latPad = 0.05 * (latMax - latMin)
        val south = (latMin - latPad).coerceIn(-TileMath.LAT_LIMIT, TileMath.LAT_LIMIT)
        val north = (latMax + latPad).coerceIn(-TileMath.LAT_LIMIT, TileMath.LAT_LIMIT)
        val tw = TileMath.chooseWindow(west, south, east, north, minZoom = SAT_MIN_ZOOM)
        if (tw == null) return@LaunchedEffect // overview: local texture is just as sharp
        val ovl = withContext(Dispatchers.IO) {
            composeTileOverlay(tw) { z, x, y -> satSource.tile(z, x, y) }
        }
        satStatus = if (ovl.filledFraction < 0.2) "Satellit offline" else null
        satOverlay = ovl
    }

    // Shaded sphere: half-resolution android bitmap redrawn when the view changes.
    val shadeBuf = remember(canvasSize) {
        if (canvasSize.width < 2 || canvasSize.height < 2) null
        else {
            var sw = canvasSize.width / 2
            var sh = canvasSize.height / 2
            val pxCount = sw * sh
            if (pxCount > SHADE_PIXELS) {
                val f = kotlin.math.sqrt(SHADE_PIXELS.toDouble() / pxCount)
                sw = (sw * f).toInt().coerceAtLeast(8)
                sh = (sh * f).toInt().coerceAtLeast(8)
            }
            ShadeBuffer(
                android.graphics.Bitmap.createBitmap(sw, sh, android.graphics.Bitmap.Config.ARGB_8888),
                IntArray(sw * sh),
            )
        }
    }
    remember(globeTex, shadeBuf, centerLat, centerLon, zoom, canvasSize, satOverlay) {
        // Any view change invalidates the windowed detail render: kill it in
        // the SAME frame, no fade-out. The quick render beneath is drawn from
        // the very same center, so it is aligned with the vectors by
        // construction; a fading stale bitmap, by contrast, lags behind the
        // moving globe and reads as ghost relief disaligned from the coastlines.
        detailBmp = null
        detailWin = null
        val b = shadeBuf
        val m = globeTex
        if (b != null && m != null && canvasSize.width > 0 && canvasSize.height > 0) {
            // zoomed in, only the visible window is rendered: buffer pixels then
            // cover a small part of the globe instead of stretching a whole-
            // hemisphere render across the screen
            val rPx = min(canvasSize.width, canvasSize.height) * 0.44f * zoom
            val qwin = visibleWindow(canvasSize.width, canvasSize.height, rPx)
            renderShadedSphere(b, m, centerLat, centerLon, qwin[0], qwin[1], qwin[2], qwin[3], ovl = satOverlay)
        }
    }

    // Idle high-detail pass: once the view settles for DETAIL_DELAY_MS (and no
    // finger is down), re-render the visible window at screen resolution (up to
    // DETAIL_PIXELS) off the UI thread, then crossfade it over the quick
    // buffer so the sharpening is not a visible pop. At high zoom the window
    // is a small patch of the globe, so the texture is sampled near source
    // resolution instead of blowing up a whole-hemisphere bitmap.
    LaunchedEffect(globeTex, centerLat, centerLon, zoom, canvasSize, interacting, satOverlay) {
        if (interacting) return@LaunchedEffect
        val m = globeTex
        if (m == null || canvasSize.width < 2 || canvasSize.height < 2) return@LaunchedEffect
        delay(DETAIL_DELAY_MS)
        val rPx = min(canvasSize.width, canvasSize.height) * 0.44f * zoom
        val win = visibleWindow(canvasSize.width, canvasSize.height, rPx)
        var bw = ((win[2] - win[0]) * rPx).toInt().coerceAtLeast(16)
        var bh = ((win[3] - win[1]) * rPx).toInt().coerceAtLeast(16)
        if (bw.toLong() * bh > DETAIL_PIXELS) {
            val f = kotlin.math.sqrt(DETAIL_PIXELS.toDouble() / (bw.toLong() * bh))
            bw = (bw * f).toInt().coerceAtLeast(16)
            bh = (bh * f).toInt().coerceAtLeast(16)
        }
        val cl = centerLat
        val co = centerLon
        val sv = satOverlay
        val g0 = win[0]; val g1 = win[1]; val g2 = win[2]; val g3 = win[3]
        val bmp = withContext(Dispatchers.Default) {
            android.graphics.Bitmap.createBitmap(bw, bh, android.graphics.Bitmap.Config.ARGB_8888).also {
                renderShadedSphere(ShadeBuffer(it, IntArray(bw * bh)), m, cl, co, g0, g1, g2, g3, ss = 2, ovl = sv)
            }
        }
        detailAlpha.snapTo(0f)
        detailBmp = bmp
        detailWin = floatArrayOf(g0.toFloat(), g1.toFloat(), g2.toFloat(), g3.toFloat())
        detailAlpha.animateTo(1f, tween(160, easing = LinearEasing))
    }

    fun applyDrag(dxPx: Float, dyPx: Float) {
        val rPx = min(canvasSize.width, canvasSize.height) * 0.44f * zoom
        if (rPx <= 1f || canvasSize.width == 0) return
        val dLat = Math.toDegrees(dyPx.toDouble() / rPx)
        centerLat = (centerLat + dLat).coerceIn(-89.0, 89.0)
        val cosLat = cos(Math.toRadians(centerLat)).coerceAtLeast(0.05)
        centerLon = GlobeMath.normLon(centerLon - Math.toDegrees(dxPx.toDouble() / (rPx * cosLat)))
    }

    /** Zooms the globe toward a screen position (drag the point halfway to the centre, then scale). */
    fun zoomToward(px: Float, py: Float, factor: Float) {
        if (canvasSize.width == 0) return
        applyDrag((canvasSize.width / 2f - px) * 0.45f, (canvasSize.height / 2f - py) * 0.45f)
        zoom = (zoom * factor).coerceIn(ZOOM_MIN, ZOOM_MAX)
    }

    /** Smoothly rotates and zooms the globe onto the selection centre. */
    fun spinToSelection() {
        val lat = selCLat
        val lon = selCLon
        val targetZoom = (65.0 / maxOf(spanLon, 0.004)).coerceIn(ZOOM_MIN.toDouble(), ZOOM_MAX.toDouble())
        flingJob?.cancel()
        flingJob = scope.launch {
            val startLat = centerLat
            val startLon = centerLon
            val startZoom = zoom.toDouble()
            val dLat = lat - startLat
            val dLon = shortestLonDelta(startLon, lon)
            var t = 0f
            while (t < 1f) {
                withFrameNanos { t = min(1f, t + 0.07f) }
                val ease = (t * t * (3f - 2f * t)).toDouble()
                centerLat = startLat + dLat * ease
                centerLon = startLon + dLon * ease
                zoom = (startZoom + (targetZoom - startZoom) * ease).toFloat()
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {

        // ================= globe =================
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .onSizeChanged { canvasSize = it }
                    .pointerInput(state.loading) {
                        val slop = viewConfiguration.touchSlop
                        awaitEachGesture {
                            flingJob?.cancel()
                            val down = awaitFirstDown(requireUnconsumed = false)
                            // finger down: keep the settled detail render as-is and
                            // suppress idle detail renders until the gesture ends
                            interacting = true

                            // ---- geometry for this gesture (rPx fixed at down time) ----
                            val rPx = min(canvasSize.width, canvasSize.height) * 0.44f * zoom
                            val ccx = canvasSize.width / 2f
                            val ccy = canvasSize.height / 2f

                            fun projToPx(lat: Double, lon: Double): Offset? {
                                if (rPx <= 1f) return null
                                return GlobeMath.projectUnit(lat, lon, centerLat, centerLon)?.let {
                                    Offset(ccx + (it.first * rPx).toFloat(), ccy - (it.second * rPx).toFloat())
                                }
                            }

                            /** Unprojects a screen point, clamped to the visible disc. */
                            fun unproj(x: Float, y: Float): Pair<Double, Double>? {
                                if (rPx <= 1f) return null
                                var gx = (x - ccx).toDouble() / rPx
                                var gy = -(y - ccy).toDouble() / rPx
                                val rho = sqrt(gx * gx + gy * gy)
                                if (rho > 0.999) {
                                    val f = 0.999 / rho
                                    gx *= f; gy *= f
                                }
                                return GlobeMath.unprojectUnit(gx, gy, centerLat, centerLon)
                            }

                            // ---- classify the down event: globe / move box / corner resize ----
                            var mode = 0 // 0 globe, 1 move box, 2 corner resize
                            var grabLat = 0.0
                            var grabLon = 0.0
                            if (!loadingActive) {
                                val cLat0 = snapCLat
                                val cLon0 = snapCLon
                                val span0 = (snapE - snapW).coerceAtLeast(0.02)
                                val grabPx = 24.dp.toPx()
                                val cornerPx = listOf(
                                    projToPx(snapN, snapW), projToPx(snapN, snapE),
                                    projToPx(snapS, snapW), projToPx(snapS, snapE),
                                )
                                var best = grabPx
                                var hitCorner = -1
                                cornerPx.forEachIndexed { i, o ->
                                    if (o != null) {
                                        val d = (o - down.position).getDistance()
                                        if (d < best) {
                                            best = d; hitCorner = i
                                        }
                                    }
                                }
                                if (hitCorner >= 0) {
                                    mode = 2
                                } else {
                                    val ll = unproj(down.position.x, down.position.y)
                                    if (ll != null &&
                                        ll.first >= snapS - 1e-9 && ll.first <= snapN + 1e-9 &&
                                        abs(shortestLonDelta(cLon0, ll.second)) <= span0 / 2 + 1e-9
                                    ) {
                                        mode = 1
                                        grabLat = cLat0 - ll.first
                                        grabLon = shortestLonDelta(ll.second, cLon0)
                                    }
                                }
                                if (mode != 0) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }

                            val primaryId = down.id
                            var last = down.position
                            var lastT = down.uptimeMillis
                            var vx = 0.0
                            var vy = 0.0
                            var moved = 0f
                            var pinch = false
                            var prevSpread = -1f
                            var spread0 = -1f
                            var twoDownUptime = 0L
                            var tapPos = down.position
                            var upUptime = 0L

                            while (true) {
                                val event = awaitPointerEvent()
                                val pressed = event.changes.filter { it.pressed }
                                if (pressed.isEmpty()) {
                                    tapPos = event.changes.firstOrNull()?.position ?: last
                                    upUptime = event.changes.firstOrNull()?.uptimeMillis ?: 0L
                                    break
                                }
                                if (loadingActive) continue
                                if (pressed.size >= 2 && mode == 0) {
                                    if (!pinch) {
                                        pinch = true
                                        twoDownUptime = pressed[0].uptimeMillis
                                    }
                                    val spread = (pressed[0].position - pressed[1].position).getDistance()
                                    if (spread0 < 0f) spread0 = spread
                                    if (prevSpread > 0f && spread > 0f) {
                                        zoom = (zoom * (spread / prevSpread)).coerceIn(ZOOM_MIN, ZOOM_MAX)
                                    }
                                    prevSpread = spread
                                } else if (pressed.size == 1 || mode != 0) {
                                    val pMove = event.changes.firstOrNull { it.id == primaryId && it.pressed }
                                        ?: break
                                    val p = pMove.position
                                    if (pinch) {
                                        prevSpread = -1f
                                    } else {
                                        val now = pMove.uptimeMillis
                                        val dx = p.x - last.x
                                        val dy = p.y - last.y
                                        moved += abs(dx) + abs(dy)
                                        when (mode) {
                                            0 -> applyDrag(dx, dy)
                                            1 -> unproj(p.x, p.y)?.let {
                                                vm.selectCenter(it.first + grabLat, it.second + grabLon)
                                            }
                                            2 -> unproj(p.x, p.y)?.let {
                                                val dLat = it.first - snapCLat
                                                val dLon = shortestLonDelta(snapCLon, it.second)
                                                vm.setSpans(2 * abs(dLon), 2 * abs(dLat))
                                            }
                                        }
                                        val dt = (now - lastT).coerceAtLeast(1)
                                        vx = 0.75 * vx + 0.25 * (dx / dt)
                                        vy = 0.75 * vy + 0.25 * (dy / dt)
                                        last = p
                                        lastT = now
                                    }
                                }
                            }

                            if (loadingActive || pinch) {
                                // quick two-finger tap with barely changed spread = zoom out
                                if (!loadingActive && pinch && spread0 > 0f && prevSpread > 0f &&
                                    abs(prevSpread - spread0) < 0.06f * spread0 &&
                                    upUptime - twoDownUptime in 1..350 && moved < slop * 2
                                ) {
                                    zoom = (zoom / 1.6f).coerceIn(ZOOM_MIN, ZOOM_MAX)
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                interacting = false
                                return@awaitEachGesture
                            }

                            if (moved < slop && upUptime > 0L) {
                                if (upUptime - lastTapUp < 280L && (tapPos - lastTapPos).getDistance() < 80f) {
                                    // double tap: zoom toward the tapped point
                                    zoomToward(tapPos.x, tapPos.y, 1.55f)
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                } else if (mode == 0) {
                                    // single tap on the globe: move the selection centre there
                                    val ll = unproj(tapPos.x, tapPos.y)
                                    if (ll != null) {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        vm.selectCenter(ll.first, ll.second)
                                    }
                                }
                                lastTapUp = upUptime
                                lastTapPos = tapPos
                            } else if (mode == 0) {
                                // inertia fling
                                flingJob?.cancel()
                                flingJob = scope.launch {
                                    var ivx = vx
                                    var ivy = vy
                                    var lastNanos = withFrameNanos { it }
                                    while (abs(ivx) + abs(ivy) > 0.002) {
                                        val t = withFrameNanos { it }
                                        val dt = (t - lastNanos) / 1_000_000.0
                                        lastNanos = t
                                        if (dt in 0.1..100.0) {
                                            applyDrag((ivx * dt).toFloat(), (ivy * dt).toFloat())
                                            val f = 0.995.pow(dt / 16.7)
                                            ivx *= f
                                            ivy *= f
                                        }
                                    }
                                }
                            }
                            // gesture finished: idle detail renders may fire again
                            interacting = false
                        }
                    },
            ) {
                val cw = size.width
                val ch = size.height
                if (cw <= 0f || ch <= 0f) return@Canvas
                val cx = cw / 2f
                val cy = ch / 2f
                val r = min(cw, ch) * 0.44f * zoom
                val cLat = centerLat
                val cLon = centerLon

                fun px(lat: Double, lon: Double): Offset? {
                    val p = GlobeMath.projectUnit(lat, lon, cLat, cLon) ?: return null
                    val o = Offset(cx + (p.first * r).toFloat(), cy - (p.second * r).toFloat())
                    return if (o.x.isFinite() && o.y.isFinite()) o else null
                }

                // atmosphere glow
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0x663FA9D9), Color(0x003FA9D9)),
                        center = Offset(cx, cy),
                        radius = r * 1.28f,
                    ),
                    radius = r * 1.28f,
                    center = Offset(cx, cy),
                )
                // ocean
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0xFF12466E), Color(0xFF07131F)),
                        center = Offset(cx, cy - r * 0.25f),
                        radius = r,
                    ),
                    radius = r,
                    center = Offset(cx, cy),
                )
                // limb
                drawCircle(
                    color = Color(0xFF3FA9D9).copy(alpha = 0.4f),
                    radius = r,
                    center = Offset(cx, cy),
                    style = Stroke(width = 1.dp.toPx()),
                )

                // ---- shaded land/sea sphere (stretched onto the disc) ----
                // quick interaction buffer always underneath...
                shadeBuf?.bmp?.let {
                    val qwin = visibleWindow(canvasSize.width, canvasSize.height, r)
                    val (qo, qs) = windowDst(qwin, cx, cy, r)
                    drawImage(
                        image = it.asImageBitmap(),
                        srcOffset = IntOffset.Zero,
                        srcSize = IntSize(it.width, it.height),
                        dstOffset = qo,
                        dstSize = qs,
                        filterQuality = FilterQuality.Medium,
                    )
                }
                // ...and the idle high-detail render crossfading in over it
                val dAlpha = detailAlpha.value
                val dbmp = detailBmp
                val dwin = detailWin
                if (dbmp != null && dAlpha > 0f && dwin != null) {
                    val (do_, ds) = windowDst(
                        doubleArrayOf(dwin[0].toDouble(), dwin[1].toDouble(), dwin[2].toDouble(), dwin[3].toDouble()),
                        cx, cy, r,
                    )
                    drawImage(
                        image = dbmp.asImageBitmap(),
                        srcOffset = IntOffset.Zero,
                        srcSize = IntSize(dbmp.width, dbmp.height),
                        dstOffset = do_,
                        dstSize = ds,
                        alpha = dAlpha,
                        filterQuality = FilterQuality.Medium,
                    )
                }

                // ---- graticule ----
                val gridPath = Path()
                val majorPath = Path()
                fun parallel(lat: Double, path: Path) {
                    var drawing = false
                    var lon = -180.0
                    while (lon <= 180.0) {
                        val o = px(lat, lon)
                        if (o == null) drawing = false
                        else if (drawing) path.lineTo(o.x, o.y)
                        else { path.moveTo(o.x, o.y); drawing = true }
                        lon += 3.0
                    }
                }
                fun meridian(lon: Double, path: Path) {
                    var drawing = false
                    var lat = -90.0
                    while (lat <= 90.0) {
                        val o = px(lat, lon)
                        if (o == null) drawing = false
                        else if (drawing) path.lineTo(o.x, o.y)
                        else { path.moveTo(o.x, o.y); drawing = true }
                        lat += 3.0
                    }
                }
                for (lat in -75..75 step 15) {
                    val d = lat.toDouble()
                    parallel(d, if (lat == 0) majorPath else gridPath)
                }
                for (lon in -180 until 180 step 15) {
                    val d = lon.toDouble()
                    meridian(d, if (lon == 0) majorPath else gridPath)
                }
                drawPath(gridPath, Color.White.copy(alpha = 0.13f), style = Stroke(0.8.dp.toPx()))
                drawPath(majorPath, Color.White.copy(alpha = 0.28f), style = Stroke(1.dp.toPx()))

                // ---- coastlines ----
                val coastPath = Path()
                for (lineArr in coasts?.polylines.orEmpty()) {
                    var drawing = false
                    var i = 0
                    while (i < lineArr.size) {
                        val lon = lineArr[i].toDouble()
                        val lat = lineArr[i + 1].toDouble()
                        val o = px(lat, lon)
                        if (o == null) drawing = false
                        else if (drawing) coastPath.lineTo(o.x, o.y)
                        else { coastPath.moveTo(o.x, o.y); drawing = true }
                        i += 2
                    }
                }
                drawPath(coastPath, Color(0xFFBFE3F5), style = Stroke(1.dp.toPx()))
                // limb darkening
                drawCircle(
                    brush = Brush.radialGradient(
                        0.0f to Color(0x00000000),
                        0.62f to Color(0x0010202A),
                        1.0f to Color(0x8810202A),
                        center = Offset(cx, cy),
                        radius = r,
                    ),
                    radius = r,
                    center = Offset(cx, cy),
                )

                // ---- loaded grid extent ----
                state.grid?.let { g ->
                    val boxPath = Path()
                    fun edge(fixed: Double, isLat: Boolean, from: Double, to: Double) {
                        var drawing = false
                        val steps = 24
                        for (i in 0..steps) {
                            val v = from + (to - from) * i / steps
                            val o = if (isLat) px(fixed, v) else px(v, fixed)
                            if (o == null) drawing = false
                            else if (drawing) boxPath.lineTo(o.x, o.y)
                            else { boxPath.moveTo(o.x, o.y); drawing = true }
                        }
                    }
                    edge(g.north, true, g.west, g.east)
                    edge(g.south, true, g.west, g.east)
                    edge(g.west, false, g.south, g.north)
                    edge(g.east, false, g.south, g.north)
                    drawPath(boxPath, GridBox, style = Stroke(1.5.dp.toPx()))
                }

                // ---- selection bbox ----
                val selPath = Path()
                fun selEdge(fixed: Double, isLat: Boolean, from: Double, to: Double) {
                    var drawing = false
                    val steps = 24
                    for (i in 0..steps) {
                        val v = from + (to - from) * i / steps
                        val o = if (isLat) px(fixed, v) else px(v, fixed)
                        if (o == null) drawing = false
                        else if (drawing) selPath.lineTo(o.x, o.y)
                        else { selPath.moveTo(o.x, o.y); drawing = true }
                    }
                }
                selEdge(n, true, w, e)
                selEdge(s, true, w, e)
                selEdge(w, false, s, n)
                selEdge(e, false, s, n)
                // faint fill while the whole box is on the visible side
                val fillCorners = listOf(px(n, w), px(n, e), px(s, e), px(s, w))
                if (fillCorners.all { it != null }) {
                    val fillPath = Path()
                    fillPath.moveTo(fillCorners[0]!!.x, fillCorners[0]!!.y)
                    for (i in 1..3) fillPath.lineTo(fillCorners[i]!!.x, fillCorners[i]!!.y)
                    fillPath.close()
                    drawPath(fillPath, Accent.copy(alpha = 0.10f))
                }
                drawPath(selPath, Accent, style = Stroke(2.dp.toPx()))
                // corner handles (draggable)
                for (corner in fillCorners) {
                    corner?.let {
                        drawCircle(Accent.copy(alpha = 0.35f), radius = 11.dp.toPx(), center = it)
                        drawCircle(Color.White, radius = 3.5.dp.toPx(), center = it)
                    }
                }
                // centre crosshair
                px(selCLat, selCLon)?.let { c ->
                    drawCircle(Color.White, radius = 5.dp.toPx(), center = c)
                    drawCircle(Accent, radius = 3.dp.toPx(), center = c)
                }
            }

            // recentre button + active data source label
            val sourceLabel = when (state.source) {
                DataSource.EMODNET -> "Quelle: EMODnet (${EmodnetWcs.COVERAGES[state.coverageIndex].id})"
                DataSource.GEBCO -> "Quelle: ${(state.gebcoInfo ?: "GEBCO 2026 (online)").substringBefore(',')}"
                DataSource.LOCAL_FILE -> "Quelle: ${state.localFileName ?: "NetCDF/GeoTIFF"}"
            }
            Column(modifier = Modifier.align(Alignment.TopStart).statusBarsPadding()) {
                TextButton(
                    onClick = { spinToSelection() },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                ) {
                    Text("Zur Auswahl", style = MaterialTheme.typography.labelSmall)
                }
                Text(
                    sourceLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                    modifier = Modifier.padding(start = 10.dp, end = 4.dp),
                )
            }

            // centre readout
            val kmLon = spanLon * 111.32 * cos(Math.toRadians(selCLat))
            val kmLat = spanLat * 110.574
            val kmFmt = if (maxOf(kmLon, kmLat) < 10.0) "%.2f × %.2f km" else "%.0f × %.0f km"
            Text(
                "%.4f°, %.4f°\n".format(selCLon, selCLat) + kmFmt.format(kmLon, kmLat),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                textAlign = TextAlign.End,
                modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(10.dp),
            )

            // First-use hint disappears after interaction; help remains available on demand.
            Column(
                modifier = Modifier.align(Alignment.BottomCenter).padding(6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (showGestureHint) {
                    Text(
                        "Drag: rotate Earth · Drag box: move · Drag corners: resize\n" +
                            "Tap: select area · Double-tap: zoom in · Two-finger tap: zoom out",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                        textAlign = TextAlign.Center,
                    )
                }
                TextButton(onClick = { showGestureHint = !showGestureHint }) {
                    Text(if (showGestureHint) "Hide gesture help" else "Gesture help")
                }
            }

            if (state.loading) {
                Box(
                    modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background.copy(alpha = 0.75f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator()
                        Text(state.loadingNote ?: "Lade Daten …", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        // ================= control panel =================
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            state.lastSituation?.let { last ->
                Button(
                    onClick = { vm.continueLast() },
                    enabled = !state.loading,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        "Continue: ${last.name}",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Text("Start a task", style = MaterialTheme.typography.titleMedium)
            Button(
                onClick = {
                    if (state.grid == null) showAdvanced = true
                    vm.startTool(MapMode.PROFILE)
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (state.grid == null) "New depth profile: choose area" else "New depth profile")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        if (state.grid == null) showAdvanced = true
                        vm.startTool(MapMode.SECTION)
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("2D seismic section") }
                OutlinedButton(
                    onClick = {
                        if (state.grid == null) showAdvanced = true
                        vm.startTool(MapMode.NAVIGATE)
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("Explore bathymetry") }
            }
            OutlinedButton(
                onClick = { filePicker.launch(arrayOf("*/*")) },
                enabled = !state.loading,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (state.reattachRequired) "Reattach local file" else "Open local file") }
            OutlinedButton(
                onClick = {
                    situationName = vm.defaultSituationName()
                    showSaveSituation = true
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Pin current situation") }

            if (state.pinnedSituations.isNotEmpty()) {
                Text("Pinned situations", style = MaterialTheme.typography.titleSmall)
                state.pinnedSituations.forEach { situation ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            onClick = { vm.restoreSituation(situation) },
                            enabled = !state.loading,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                situation.name,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextButton(onClick = { vm.deletePinnedSituation(situation.id) }) {
                            Text("Remove")
                        }
                    }
                }
            }

            if (state.recentAreas.isNotEmpty()) {
                Text("Recent areas", style = MaterialTheme.typography.titleSmall)
                state.recentAreas.forEach { recent ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(
                            onClick = { vm.restoreSituation(recent) },
                            enabled = !state.loading,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                recent.name,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextButton(onClick = { vm.pinRecentSituation(recent) }) { Text("Pin") }
                    }
                }
            }

            state.error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
            }

            TextButton(
                onClick = { showAdvanced = !showAdvanced },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (showAdvanced) "Hide advanced settings" else "Data, area, and resolution settings")
            }
            if (showAdvanced) {
                Text("Advanced data and area settings", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = state.source == DataSource.EMODNET,
                        onClick = { vm.setSource(DataSource.EMODNET) },
                        label = { Text("EMODnet") },
                    )
                    FilterChip(
                        selected = state.source == DataSource.GEBCO,
                        onClick = { vm.setSource(DataSource.GEBCO) },
                        label = { Text("GEBCO") },
                    )
                    FilterChip(
                        selected = state.source == DataSource.LOCAL_FILE,
                        onClick = { vm.setSource(DataSource.LOCAL_FILE) },
                        label = { Text("Datei") },
                    )
                    FilterChip(
                        selected = state.satelliteOnline,
                        onClick = { vm.setSatelliteOnline(!state.satelliteOnline) },
                        label = { Text("Satellit HD") },
                    )
                }

                if (state.satelliteOnline) {
                    // Esri requires attribution while their imagery is displayed.
                    Text(
                        (satStatus?.let { "$it · " } ?: "") + "Luftbild: ${EsriTileSource.ATTRIBUTION}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(
                            alpha = if (satStatus != null) 0.95f else 0.55f
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                when (state.source) {
                    DataSource.EMODNET -> {
                        OutlinedButton(
                            onClick = { vm.setCoverageIndex(state.coverageIndex + 1) },
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        ) {
                            Text(
                                "Datensatz: ${EmodnetWcs.COVERAGES[state.coverageIndex].label}",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                            )
                        }
                        if (selCLat < 10.8 || selCLat > 84.6 || selCLon < -70.5 || selCLon > 43.0) {
                            Text(
                                "Mittelpunkt liegt außerhalb des EMODnet-Gebiets (Europa/Atlantik). Für Weltgebiete GEBCO wählen.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                    DataSource.GEBCO -> Text(
                        (state.gebcoInfo ?: "Weltweite Abdeckung, 15″: der Server schneidet das Gebiet zu."),
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 2,
                    )
                    DataSource.LOCAL_FILE -> {
                        OutlinedButton(
                        onClick = { filePicker.launch(arrayOf("*/*")) },
                        enabled = !state.loading,
                    ) {
                            Text(
                            if (state.reattachRequired) {
                                "Reattach local file"
                            } else if (state.localReady) {
                                "Choose another file"
                            } else {
                                "Choose NetCDF/GeoTIFF"
                            },
                            style = MaterialTheme.typography.labelMedium,
                        )
                        }
                        if (state.localInfo != null) {
                            Text(state.localInfo!!, style = MaterialTheme.typography.labelSmall, maxLines = 2)
                        }
                    }
                }

                // size slider (log scale)
                val k = (spanLon / 6.0).coerceIn(K_MIN, K_MAX)
                val sliderPos = ((log10(k) - log10(K_MIN)) / (log10(K_MAX) - log10(K_MIN))).toFloat()
                val spanTxt = when {
                    spanLon < 0.01 -> "%.4f°×%.4f°".format(spanLon, spanLat)
                    spanLon < 1.0 -> "%.3f°×%.3f°".format(spanLon, spanLat)
                    else -> "%.2f°×%.2f°".format(spanLon, spanLat)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Gebiet", style = MaterialTheme.typography.labelMedium)
                    Slider(
                        value = sliderPos,
                        onValueChange = { p ->
                            val kk = 10.0.pow(log10(K_MIN) + p * (log10(K_MAX) - log10(K_MIN)))
                            vm.scaleSelection(kk)
                        },
                        onValueChangeFinished = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) },
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        spanTxt,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.size(width = 96.dp, height = 20.dp),
                    )
                }

                // resolution slider
                val widthPx = state.widthPx.toIntOrNull() ?: 600
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Pixel", style = MaterialTheme.typography.labelMedium)
                    Slider(
                        value = widthPx.toFloat().coerceIn(100f, 2048f),
                        onValueChange = { vm.setWidthPx(it.toInt().coerceIn(100, 2048).toString()) },
                        onValueChangeFinished = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) },
                        valueRange = 100f..2048f,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        "$widthPx px",
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.size(width = 64.dp, height = 20.dp),
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        onClick = {
                            vm.cancelPendingRestore()
                            vm.loadGrid()
                        },
                        enabled = !state.loading,
                        modifier = Modifier.weight(1f),
                    ) { Text("Load grid") }
                    OutlinedButton(onClick = { showCoords = true }) { Text("Coordinates") }
                }
            }
            Spacer(Modifier.height(10.dp))
        }
    }

    if (showSaveSituation) {
        AlertDialog(
            onDismissRequest = { showSaveSituation = false },
            title = { Text("Pin current situation") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Stores the area, resolution, task, lines, source, and receivers on this device.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        value = situationName,
                        onValueChange = { situationName = it },
                        label = { Text("Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (vm.savePinnedSituation(situationName)) showSaveSituation = false
                    }
                ) { Text("Pin") }
            },
            dismissButton = {
                TextButton(onClick = { showSaveSituation = false }) { Text("Cancel") }
            },
        )
    }

    if (showCoords) {
        AlertDialog(
            onDismissRequest = { showCoords = false },
            title = { Text("Area and resolution") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        NumberField("West (°)", state.west, 8, Modifier.weight(1f), vm::setWest)
                        NumberField("East (°)", state.east, 8, Modifier.weight(1f), vm::setEast)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        NumberField("South (°)", state.south, 8, Modifier.weight(1f), vm::setSouth)
                        NumberField("North (°)", state.north, 8, Modifier.weight(1f), vm::setNorth)
                    }
                    NumberField("Grid width (px)", state.widthPx, 4, Modifier.fillMaxWidth(), vm::setWidthPx)
                }
            },
            confirmButton = {
                TextButton(onClick = { showCoords = false }) { Text("OK") }
            },
        )
    }
}

/** Offscreen bitmap + pixel scratch for the shaded globe. */
private class ShadeBuffer(val bmp: android.graphics.Bitmap, val px: IntArray)

/**
 * Software-renders the given window of the visible hemisphere with per-pixel inverse orthographic
 * projection onto the Natural Earth I palette texture (land cover + shaded
 * relief + water), with a gentle day-side sphere shading on top (upper left).
 */
private fun renderShadedSphere(
    buf: ShadeBuffer,
    tex: GlobeColors,
    lat0: Double,
    lon0: Double,
    gx0: Double = -1.0,
    gy0: Double = -1.0,
    gx1: Double = 1.0,
    gy1: Double = 1.0,
    ss: Int = 1,
    /** Optional online satellite patch, sampled where it covers, geo-locked. */
    ovl: TileOverlay? = null,
) {
    val w = buf.bmp.width
    val h = buf.bmp.height
    val px = buf.px
    val p0 = lat0 * PI / 180.0
    val l0 = lon0 * PI / 180.0
    val sinP0 = sin(p0)
    val cosP0 = cos(p0)
    // Diffuse light direction in view space (unit): upper left, slightly toward viewer.
    val lx = -0.38
    val ly = 0.42
    val lz = 0.82
    val maskW = tex.w
    val maskH = tex.h
    // Mip selection: one buffer pixel spans about this many texture texels near
    // the window centre (the full disc spans maskW/2 texels over gx in [-1, 1]).
    // buffer aliases (the baked relief shimmers while the view moves), so pick
    // the mip level whose texels are about one buffer pixel; one level finer
    // near the limb, where the orthographic footprint stretches by 1/nz.
    val maxLod = tex.lodCount - 1
    var lod = 0
    var foot = (gx1 - gx0) * maskW / 4.0 / w
    // With ss-times supersampling each buffer pixel box-averages an ss x ss
    // subpixel grid, so a level with up to ss texels per buffer pixel is safe
    // and yields genuinely more texture detail than the single-sample pick.
    while (foot > ss && lod < maxLod) { foot *= 0.5; lod++ }
    val gxSpan = gx1 - gx0
    val gySpan = gy1 - gy0
    var i = 0
    if (ss <= 1) {
        for (jy in 0 until h) {
            // Window row jy: top edge is gy1, bottom edge is gy0, y pointing north.
            val gy = gy1 - gySpan * (jy + 0.5) / h
            for (ix in 0 until w) {
                val gx = gx0 + gxSpan * (ix + 0.5) / w
                val rr = gx * gx + gy * gy
                if (rr > 1.0) {
                    px[i++] = 0 // transparent space
                    continue
                }
                // Inverse orthographic in the (east, north, centre) view frame:
                // P = gx*E + gy*N + nz*C, hence the surface point has
                // sin(lat) = nz*sin(lat0) + gy*cos(lat0) and
                // dlon = atan2(gx, cos(lat0)*nz - sin(lat0)*gy). Exact at the centre too.
                val nz = sqrt((1.0 - rr).coerceAtLeast(0.0))
                val sinPhi = nz * sinP0 + gy * cosP0
                val phi = asin(sinPhi.coerceIn(-1.0, 1.0))
                val lam = l0 + atan2(gx, cosP0 * nz - sinP0 * gy)
                val latD = phi * 180.0 / PI
                val lonD = (lam * 180.0 / PI).let { x -> ((x + 540.0) % 360.0) - 180.0 }
                var argb = 0
                if (ovl != null) {
                    val oLon = lon0 + shortestLonDelta(lon0, lonD)
                    if (latD >= ovl.south && latD <= ovl.north && oLon >= ovl.west && oLon <= ovl.east) {
                        argb = sampleOverlayBilinear(ovl, oLon, latD)
                    }
                }
                if (argb == 0) {
                    // Fractional mask coords (pixel centres at integers): bilinear lookup
                    // keeps coastlines and relief smooth when the texture is magnified.
                    val mx = ((lonD + 180.0) / 360.0) * maskW - 0.5
                    val my = ((90.0 - latD) / 180.0) * maskH - 0.5
                    val lvl = if (rr > 0.72 && lod < maxLod) lod + 1 else lod
                    argb = tex.sampleBilinear(mx, my, lvl)
                }
                // Gentle sphere shading; the texture already carries its own relief.
                val diff = (gx * lx + gy * ly + nz * lz).coerceAtLeast(0.0)
                val k = 0.72 + 0.28 * diff
                val r = (((argb shr 16) and 0xFF) * k).toInt().coerceIn(0, 255)
                val g = (((argb shr 8) and 0xFF) * k).toInt().coerceIn(0, 255)
                val b = ((argb and 0xFF) * k).toInt().coerceIn(0, 255)
                px[i++] = 0xFF000000.toInt() or (r shl 16) or (g shl 8) or b
            }
        }
    } else {
        // Supersampled idle-detail path: ss x ss subpixels per buffer pixel,
        // each bilinear on the finer mip level chosen above; the per-pixel
        // subpixel average is an approximate box filter, so magnified texture
        // detail stays crisp without the single-sample mip mush.
        for (jy in 0 until h) {
            for (ix in 0 until w) {
                var rAcc = 0.0
                var gAcc = 0.0
                var bAcc = 0.0
                var nAcc = 0
                for (sj in 0 until ss) {
                    val gy = gy1 - gySpan * (jy + (sj + 0.5) / ss) / h
                    for (si in 0 until ss) {
                        val gx = gx0 + gxSpan * (ix + (si + 0.5) / ss) / w
                        val rr = gx * gx + gy * gy
                        if (rr > 1.0) continue
                        val nz = sqrt((1.0 - rr).coerceAtLeast(0.0))
                        val sinPhi = nz * sinP0 + gy * cosP0
                        val phi = asin(sinPhi.coerceIn(-1.0, 1.0))
                        val lam = l0 + atan2(gx, cosP0 * nz - sinP0 * gy)
                        val latD = phi * 180.0 / PI
                        val lonD = (lam * 180.0 / PI).let { x -> ((x + 540.0) % 360.0) - 180.0 }
                        var argb = 0
                        if (ovl != null) {
                            val oLon = lon0 + shortestLonDelta(lon0, lonD)
                            if (latD >= ovl.south && latD <= ovl.north && oLon >= ovl.west && oLon <= ovl.east) {
                                argb = sampleOverlayBilinear(ovl, oLon, latD)
                            }
                        }
                        if (argb == 0) {
                            val mx = ((lonD + 180.0) / 360.0) * maskW - 0.5
                            val my = ((90.0 - latD) / 180.0) * maskH - 0.5
                            val lvl = if (rr > 0.72 && lod < maxLod) lod + 1 else lod
                            argb = tex.sampleBilinear(mx, my, lvl)
                        }
                        val diff = (gx * lx + gy * ly + nz * lz).coerceAtLeast(0.0)
                        val k = 0.72 + 0.28 * diff
                        rAcc += ((argb shr 16) and 0xFF) * k
                        gAcc += ((argb shr 8) and 0xFF) * k
                        bAcc += (argb and 0xFF) * k
                        nAcc++
                    }
                }
                if (nAcc == 0) {
                    px[i++] = 0 // transparent space
                } else {
                    val r = (rAcc / nAcc + 0.5).toInt().coerceIn(0, 255)
                    val g = (gAcc / nAcc + 0.5).toInt().coerceIn(0, 255)
                    val b = (bAcc / nAcc + 0.5).toInt().coerceIn(0, 255)
                    px[i++] = 0xFF000000.toInt() or (r shl 16) or (g shl 8) or b
                }
            }
        }
    }
    buf.bmp.setPixels(px, 0, w, 0, 0, w, h)
}

/**
 * Visible part of the disc in normalized disc coordinates [gx0, gy0, gx1, gy1]
 * (gx grows right, gy grows up, the disc is the unit circle). The screen is
 * centred on the disc, so the window is symmetric; at low zoom the whole disc
 * is visible and the window is [-1, 1] x [-1, 1].
 */
private fun visibleWindow(canvasW: Int, canvasH: Int, rPx: Float): DoubleArray {
    val kx = if (rPx <= 1f) 1.0 else (canvasW / (2.0 * rPx)).coerceAtMost(1.0)
    val ky = if (rPx <= 1f) 1.0 else (canvasH / (2.0 * rPx)).coerceAtMost(1.0)
    return doubleArrayOf(-kx, -ky, kx, ky)
}

/** Screen rect (dst rect for drawImage) of a disc-coord window at the current view. */
private fun windowDst(win: DoubleArray, cx: Float, cy: Float, r: Float): Pair<IntOffset, IntSize> {
    val x = (cx + win[0].toFloat() * r).toInt()
    val y = (cy - win[3].toFloat() * r).toInt()
    val w = ((win[2] - win[0]).toFloat() * r).toInt().coerceAtLeast(1)
    val h = ((win[3] - win[1]).toFloat() * r).toInt().coerceAtLeast(1)
    return Pair(IntOffset(x, y), IntSize(w, h))
}

/**
 * Bilinear ARGB sample from the satellite overlay (pixel centres at
 * integers). Returns 0 (treated as "no data") when any corner of the sample
 * footprint is a tile gap, so gaps fall back to the baked texture.
 */
private fun sampleOverlayBilinear(ovl: TileOverlay, lon: Double, lat: Double): Int {
    val w = ovl.width
    val h = ovl.height
    val ox = ovl.toX(lon)
    val oy = ovl.toY(lat)
    if (ox < -0.5 || oy < -0.5 || ox > w - 0.5 || oy > h - 0.5) return 0
    // floor, not truncation: ox/oy can be slightly negative at the west/north
    // overlay edge, and toInt() would give x0 = 0 with a negative weight.
    val x0 = floor(ox).toInt().coerceIn(0, w - 1)
    val y0 = floor(oy).toInt().coerceIn(0, h - 1)
    val x1 = if (x0 + 1 <= w - 1) x0 + 1 else x0
    val y1 = if (y0 + 1 <= h - 1) y0 + 1 else y0
    val fx = ox - x0
    val fy = oy - y0
    val px = ovl.px
    val i00 = px[y0 * w + x0]
    val i10 = px[y0 * w + x1]
    val i01 = px[y1 * w + x0]
    val i11 = px[y1 * w + x1]
    if (i00 == 0 || i10 == 0 || i01 == 0 || i11 == 0) return 0
    val w00 = (1 - fx) * (1 - fy)
    val w10 = fx * (1 - fy)
    val w01 = (1 - fx) * fy
    val w11 = fx * fy
    val r = ((i00 shr 16 and 0xFF) * w00 + (i10 shr 16 and 0xFF) * w10 +
        (i01 shr 16 and 0xFF) * w01 + (i11 shr 16 and 0xFF) * w11 + 0.5).toInt().coerceIn(0, 255)
    val g = ((i00 shr 8 and 0xFF) * w00 + (i10 shr 8 and 0xFF) * w10 +
        (i01 shr 8 and 0xFF) * w01 + (i11 shr 8 and 0xFF) * w11 + 0.5).toInt().coerceIn(0, 255)
    val b = ((i00 and 0xFF) * w00 + (i10 and 0xFF) * w10 +
        (i01 and 0xFF) * w01 + (i11 and 0xFF) * w11 + 0.5).toInt().coerceIn(0, 255)
    return 0xFF000000.toInt() or (r shl 16) or (g shl 8) or b
}

/** Shortest signed longitude delta from [from] to [to]. */
private fun shortestLonDelta(from: Double, to: Double): Double {
    var d = to - from
    while (d > 180.0) d -= 360.0
    while (d < -180.0) d += 360.0
    return d
}

@Composable
private fun NumberField(
    label: String,
    value: String,
    maxChars: Int,
    modifier: Modifier = Modifier,
    onChange: (String) -> Unit,
) {
    var text by remember(value) { mutableStateOf(value) }
    OutlinedTextField(
        value = text,
        onValueChange = { s ->
            text = s.take(maxChars)
            onChange(text)
        },
        label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        singleLine = true,
        modifier = modifier,
    )
}
