package io.github.st0n89.bathyapp.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import io.github.st0n89.bathyapp.core.profile.ProfilePoint
import io.github.st0n89.bathyapp.core.profile.ProfileStats
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** Zoomable profile chart with an accessible slider alternative to touch scrubbing. */
@Composable
internal fun ProfileChart(
    pts: List<ProfilePoint>,
    stats: ProfileStats,
    modifier: Modifier = Modifier,
) {
    var selectedIndex by remember(pts) { mutableStateOf<Int?>(null) }
    var chartZoom by remember(pts) { mutableFloatStateOf(1f) }
    val selected = selectedIndex?.let { pts.getOrNull(it) }

    val visibleCount = (pts.size / chartZoom).toInt().coerceIn(2, pts.size)
    val centerIndex = selectedIndex ?: (pts.size - 1) / 2
    val windowStart = (centerIndex - visibleCount / 2).coerceIn(0, pts.size - visibleCount)
    val windowEnd = windowStart + visibleCount
    val visiblePts = pts.subList(windowStart, windowEnd)
    val xOffset = visiblePts.first().distKm

    val waterColor = Color(0xFF3FA9D9)
    val lineColor = MaterialTheme.colorScheme.primary
    val gridColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f)
    val axisColor = MaterialTheme.colorScheme.onSurfaceVariant
    val labelColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f).toArgb()

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Canvas(modifier = Modifier.fillMaxWidth().weight(1f)) {
            val n = visiblePts.size
            if (n < 2) return@Canvas

            val labelPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = labelColor
                textSize = 10.5.dp.toPx()
                textAlign = android.graphics.Paint.Align.RIGHT
            }
            val mt = 14.dp.toPx()
            val mr = 12.dp.toPx()
            val mb = 22.dp.toPx()
            val xMax = (visiblePts.last().distKm - xOffset).coerceAtLeast(1e-6)
            val vMin = if (stats.minElevation.isFinite()) stats.minElevation else -1.0
            val vMax = if (stats.maxElevation.isFinite()) stats.maxElevation else 1.0
            val pad = ((vMax - vMin).coerceAtLeast(1.0)) * 0.08
            val lo = vMin - pad
            val hi = vMax + pad

            val stepY = profileNiceStep(hi - lo, 5)
            val yTicks = mutableListOf<Double>()
            var ev = ceil(lo / stepY) * stepY
            while (ev <= hi + 1e-9) {
                yTicks.add(ev)
                ev += stepY
            }
            val yLabels = yTicks.map { "%.0f".format(it) }
            var labelW = 0f
            for (t in yLabels) labelW = max(labelW, labelPaint.measureText(t))
            val ml = labelW + 8.dp.toPx()

            val w = size.width - ml - mr
            val h = size.height - mt - mb
            if (w <= 0f || h <= 0f) return@Canvas

            fun X(d: Double): Float = (ml + ((d - xOffset) / xMax) * w).toFloat()
            fun Y(e: Double): Float = (mt + (hi - e) / (hi - lo) * h).toFloat()
            val y0 = Y(0.0)

            val halfText = labelPaint.textSize / 3f
            for (i in yTicks.indices) {
                val yc = Y(yTicks[i])
                drawLine(gridColor, Offset(ml, yc), Offset(ml + w, yc), strokeWidth = 1f)
                drawContext.canvas.nativeCanvas.drawText(yLabels[i], ml - 6.dp.toPx(), yc + halfText, labelPaint)
            }

            val stepX = profileNiceStep(xMax, 5)
            val xPaint = android.graphics.Paint(labelPaint).apply {
                textAlign = android.graphics.Paint.Align.CENTER
            }
            val yBase = mt + h + xPaint.textSize * 0.9f
            var dx = 0.0
            var lastLabelEnd = -1f
            while (dx <= xMax + 1e-9) {
                val distance = xOffset + dx
                val xc = X(distance)
                drawLine(gridColor, Offset(xc, mt), Offset(xc, mt + h), strokeWidth = 1f)
                val lab = if (stepX < 1.0) "%.1f".format(dx) else "%.0f".format(dx)
                val textW = xPaint.measureText(lab)
                if (xc - textW / 2f - 4f > lastLabelEnd) {
                    drawContext.canvas.nativeCanvas.drawText(lab, xc, yBase, xPaint)
                    lastLabelEnd = xc + textW / 2f
                }
                dx += stepX
            }

            drawLine(axisColor, Offset(ml, mt), Offset(ml, mt + h), strokeWidth = 1.5f)
            drawLine(axisColor, Offset(ml, mt + h), Offset(ml + w, mt + h), strokeWidth = 1.5f)

            val titlePaint = android.graphics.Paint(labelPaint).apply {
                textAlign = android.graphics.Paint.Align.LEFT
                textSize = 10.dp.toPx()
            }
            drawContext.canvas.nativeCanvas.drawText("Elevation [m]", ml, mt - 4.dp.toPx(), titlePaint)
            val rightTitlePaint = android.graphics.Paint(labelPaint).apply {
                textAlign = android.graphics.Paint.Align.RIGHT
                textSize = 10.dp.toPx()
            }
            drawContext.canvas.nativeCanvas.drawText("Distance [km]", ml + w, yBase, rightTitlePaint)

            if (visiblePts.all { it.elevation.isFinite() }) {
                val water = Path().apply {
                    moveTo(X(visiblePts[0].distKm), y0)
                    for (i in 1 until n) {
                        val e = min(visiblePts[i].elevation, 0.0)
                        lineTo(X(visiblePts[i].distKm), Y(e))
                    }
                    lineTo(X(visiblePts[n - 1].distKm), y0)
                    close()
                }
                drawPath(water, waterColor.copy(alpha = 0.35f))
            }

            drawLine(
                axisColor,
                Offset(ml, y0),
                Offset(ml + w, y0),
                strokeWidth = 1.5f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f)),
            )

            val curve = Path()
            var segmentOpen = false
            for (p in visiblePts) {
                if (!p.elevation.isFinite()) {
                    segmentOpen = false
                    continue
                }
                if (segmentOpen) curve.lineTo(X(p.distKm), Y(p.elevation))
                else curve.moveTo(X(p.distKm), Y(p.elevation))
                segmentOpen = true
            }
            drawPath(curve, lineColor, style = Stroke(width = 3.5f, cap = StrokeCap.Round))

            val sel = selectedIndex
            if (sel != null && sel in windowStart until windowEnd) {
                val p = pts[sel]
                val x = X(p.distKm)
                drawLine(
                    lineColor.copy(alpha = 0.55f),
                    Offset(x, mt),
                    Offset(x, mt + h),
                    strokeWidth = 1.5f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 5f)),
                )
                if (p.elevation.isFinite()) {
                    drawCircle(Color.White, radius = 7f, center = Offset(x, Y(p.elevation)))
                    drawCircle(lineColor, radius = 4.5f, center = Offset(x, Y(p.elevation)))
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                "Zoom ${chartZoom.toInt()}x",
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.weight(1f).padding(vertical = 12.dp),
            )
            TextButton(onClick = { chartZoom = (chartZoom / 2f).coerceAtLeast(1f) }) { Text("Out") }
            TextButton(onClick = { chartZoom = (chartZoom * 2f).coerceAtMost(16f) }) { Text("In") }
            TextButton(onClick = { chartZoom = 1f }) { Text("Reset") }
        }

        Text(
            selected?.let { p ->
                val elevation = if (p.elevation.isFinite()) "%.1f m".format(p.elevation) else "no data"
                "Distance %.2f km · Elevation %s\nLat %.5f° · Lon %.5f°".format(
                    p.distKm, elevation, p.lat, p.lon,
                )
            } ?: "Scrub to inspect distance, elevation, and geographic position",
            style = MaterialTheme.typography.labelSmall,
        )
        Slider(
            value = (selectedIndex ?: centerIndex).toFloat(),
            onValueChange = { selectedIndex = it.roundToInt().coerceIn(0, pts.lastIndex) },
            valueRange = 0f..pts.lastIndex.toFloat(),
            steps = (pts.size - 2).coerceAtLeast(0),
            modifier = Modifier.fillMaxWidth(),
        )

        LinkedLinePosition(
            pts = pts,
            selectedIndex = selectedIndex,
            modifier = Modifier.fillMaxWidth().height(58.dp),
        )
    }
}

/** Schematic geographic line view linked to the chart selection. */
@Composable
private fun LinkedLinePosition(
    pts: List<ProfilePoint>,
    selectedIndex: Int?,
    modifier: Modifier = Modifier,
) {
    val lineColor = MaterialTheme.colorScheme.primary
    val axisColor = MaterialTheme.colorScheme.onSurfaceVariant
    val endColor = MaterialTheme.colorScheme.tertiary
    val selectedColor = MaterialTheme.colorScheme.error
    val labelColor = MaterialTheme.colorScheme.onSurface.toArgb()
    Canvas(modifier = modifier) {
        val originLon = pts.first().lon
        fun relativeLon(lon: Double): Double {
            var d = lon - originLon
            while (d > 180.0) d -= 360.0
            while (d < -180.0) d += 360.0
            return d
        }
        val minLon = pts.minOf { relativeLon(it.lon) }
        val maxLon = pts.maxOf { relativeLon(it.lon) }
        val minLat = pts.minOf { it.lat }
        val maxLat = pts.maxOf { it.lat }
        val lonSpan = (maxLon - minLon).coerceAtLeast(1e-9)
        val latSpan = (maxLat - minLat).coerceAtLeast(1e-9)
        val pad = 14.dp.toPx()
        val w = (size.width - 2 * pad).coerceAtLeast(1f)
        val h = (size.height - 2 * pad).coerceAtLeast(1f)

        fun at(index: Int): Offset {
            val p = pts[index]
            return Offset(
                (pad + (relativeLon(p.lon) - minLon) / lonSpan * w).toFloat(),
                (pad + (maxLat - p.lat) / latSpan * h).toFloat(),
            )
        }

        val a = at(0)
        val b = at(pts.lastIndex)
        drawLine(axisColor, a, b, strokeWidth = 3f, cap = StrokeCap.Round)
        drawCircle(Color.White, radius = 8f, center = a)
        drawCircle(lineColor, radius = 5f, center = a)
        drawCircle(Color.White, radius = 8f, center = b)
        drawCircle(endColor, radius = 5f, center = b)
        selectedIndex?.let {
            val p = at(it)
            drawCircle(Color.White, radius = 9f, center = p)
            drawCircle(selectedColor, radius = 5.5f, center = p)
        }

        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = labelColor
            textSize = 10.dp.toPx()
        }
        drawContext.canvas.nativeCanvas.drawText("A", a.x + 9f, a.y - 7f, paint)
        drawContext.canvas.nativeCanvas.drawText("B", b.x + 9f, b.y - 7f, paint)
    }
}

/** Nice 1/2/5 x 10^k step covering [range] with roughly [target] ticks. */
private fun profileNiceStep(range: Double, target: Int): Double {
    val raw = range / target
    if (raw <= 0.0) return 1.0
    val mag = 10.0.pow(floor(log10(raw)))
    val norm = raw / mag
    val s = when {
        norm < 1.5 -> 1.0
        norm < 3.5 -> 2.0
        norm < 7.5 -> 5.0
        else -> 10.0
    }
    return s * mag
}
