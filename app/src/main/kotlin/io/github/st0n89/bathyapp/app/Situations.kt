package io.github.st0n89.bathyapp.app

import android.content.SharedPreferences
import io.github.st0n89.bathyapp.core.seismic.FdtdReceiver
import io.github.st0n89.bathyapp.core.seismic.FdtdShot
import io.github.st0n89.bathyapp.core.seismic.FdtdWaveform
import org.json.JSONArray
import org.json.JSONObject

/** A local, restorable work situation. No account or remote sync is involved. */
data class SavedSituation(
    val id: String,
    val name: String,
    val updatedAt: Long,
    val source: DataSource,
    val coverageIndex: Int,
    val west: String,
    val south: String,
    val east: String,
    val north: String,
    val widthPx: String,
    val mode: MapMode,
    val pointA: DoubleArray?,
    val pointB: DoubleArray?,
    val surveyPointA: DoubleArray?,
    val surveyPointB: DoubleArray?,
    val shot: FdtdShot?,
    val receivers: List<FdtdReceiver>,
    val localUri: String?,
) {
    /** Identity used to deduplicate automatic recent areas, not named scenarios. */
    fun areaKey(): String = listOf(
        source.name,
        coverageIndex.toString(),
        west,
        south,
        east,
        north,
        widthPx,
        if (source == DataSource.LOCAL_FILE) localUri.orEmpty() else "",
    ).joinToString("|")
}

/** SharedPreferences-backed storage for recents, pinned situations, and Continue last. */
internal class SituationStore(private val prefs: SharedPreferences) {
    fun recents(): List<SavedSituation> = readList(KEY_RECENTS)
    fun pinned(): List<SavedSituation> = readList(KEY_PINNED)
    fun last(): SavedSituation? = prefs.getString(KEY_LAST, null)?.let { raw ->
        runCatching { decode(JSONObject(raw)) }.getOrNull()
    }

    fun saveRecents(items: List<SavedSituation>) = writeList(KEY_RECENTS, items)
    fun savePinned(items: List<SavedSituation>) = writeList(KEY_PINNED, items)

    fun saveLast(item: SavedSituation?) {
        if (item == null) prefs.edit().remove(KEY_LAST).apply()
        else prefs.edit().putString(KEY_LAST, encode(item).toString()).apply()
    }

    private fun readList(key: String): List<SavedSituation> {
        val raw = prefs.getString(key, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            val out = mutableListOf<SavedSituation>()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                decode(obj)?.let(out::add)
            }
            out
        }.getOrDefault(emptyList())
    }

    private fun writeList(key: String, items: List<SavedSituation>) {
        val array = JSONArray()
        items.forEach { array.put(encode(it)) }
        prefs.edit().putString(key, array.toString()).apply()
    }

    private fun encode(s: SavedSituation): JSONObject = JSONObject()
        .put("version", 1)
        .put("id", s.id)
        .put("name", s.name)
        .put("updatedAt", s.updatedAt)
        .put("source", s.source.name)
        .put("coverageIndex", s.coverageIndex)
        .put("west", s.west)
        .put("south", s.south)
        .put("east", s.east)
        .put("north", s.north)
        .put("widthPx", s.widthPx)
        .put("mode", s.mode.name)
        .put("pointA", s.pointA?.let(::encodePoint) ?: JSONObject.NULL)
        .put("pointB", s.pointB?.let(::encodePoint) ?: JSONObject.NULL)
        .put("surveyPointA", s.surveyPointA?.let(::encodePoint) ?: JSONObject.NULL)
        .put("surveyPointB", s.surveyPointB?.let(::encodePoint) ?: JSONObject.NULL)
        .put("shot", s.shot?.let(::encodeShot) ?: JSONObject.NULL)
        .put("receivers", JSONArray().also { array ->
            s.receivers.forEach { r ->
                array.put(JSONObject()
                    .put("lon", r.lon)
                    .put("lat", r.lat)
                    .put("depthM", r.depthM))
            }
        })
        .put("localUri", s.localUri ?: JSONObject.NULL)

    private fun decode(obj: JSONObject): SavedSituation? = runCatching {
        val shotObj = obj.optJSONObject("shot")
        val shot = shotObj?.let {
            FdtdShot(
                lon = it.getDouble("lon"),
                lat = it.getDouble("lat"),
                depthM = it.getDouble("depthM"),
                f0 = it.optDouble("f0", AppViewModel.DEFAULT_F0),
                waveform = FdtdWaveform.valueOf(it.optString("waveform", FdtdWaveform.HANN.name)),
                amp = it.optDouble("amp", AppViewModel.DEFAULT_AMP),
            )
        }
        val receiverArray = obj.optJSONArray("receivers")
        val receivers = mutableListOf<FdtdReceiver>()
        if (receiverArray != null) {
            for (i in 0 until receiverArray.length()) {
                val r = receiverArray.optJSONObject(i) ?: continue
                receivers.add(FdtdReceiver(r.getDouble("lon"), r.getDouble("lat"), r.getDouble("depthM")))
            }
        }
        SavedSituation(
            id = obj.optString("id", obj.optLong("updatedAt").toString()),
            name = obj.optString("name", "Saved situation"),
            updatedAt = obj.optLong("updatedAt", System.currentTimeMillis()),
            source = DataSource.valueOf(obj.optString("source", DataSource.GEBCO.name)),
            coverageIndex = obj.optInt("coverageIndex", 0).coerceAtLeast(0),
            west = obj.optString("west", "3.0"),
            south = obj.optString("south", "53.5"),
            east = obj.optString("east", "9.0"),
            north = obj.optString("north", "57.5"),
            widthPx = obj.optString("widthPx", "600"),
            mode = MapMode.valueOf(obj.optString("mode", MapMode.NAVIGATE.name)),
            pointA = decodePoint(obj.optJSONArray("pointA")),
            pointB = decodePoint(obj.optJSONArray("pointB")),
            surveyPointA = decodePoint(obj.optJSONArray("surveyPointA")),
            surveyPointB = decodePoint(obj.optJSONArray("surveyPointB")),
            shot = shot,
            receivers = receivers,
            localUri = obj.nullableString("localUri"),
        )
    }.getOrNull()

    private fun encodePoint(p: DoubleArray): JSONArray = JSONArray().put(p[0]).put(p[1])

    private fun decodePoint(array: JSONArray?): DoubleArray? {
        if (array == null || array.length() < 2) return null
        return doubleArrayOf(array.getDouble(0), array.getDouble(1))
    }

    private fun encodeShot(shot: FdtdShot): JSONObject = JSONObject()
        .put("lon", shot.lon)
        .put("lat", shot.lat)
        .put("depthM", shot.depthM)
        .put("f0", shot.f0)
        .put("waveform", shot.waveform.name)
        .put("amp", shot.amp)

    private fun JSONObject.nullableString(key: String): String? {
        if (isNull(key)) return null
        val value = optString(key, "")
        return if (value.isBlank()) null else value
    }

    companion object {
        private const val KEY_RECENTS = "situation_recents_v1"
        private const val KEY_PINNED = "situation_pinned_v1"
        private const val KEY_LAST = "situation_last_v1"
    }
}
