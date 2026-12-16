package com.hfewap.app.data.live

import com.hfewap.app.data.PropagationSample
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.pow

class HfDxViewLiveDataAdapter(
    private val dxViewRefreshUrl: String = "https://hf.dxview.org/map/refresh",
    private val pskReporterUrl: String = "https://retrieve.pskreporter.info/query",
    private val noaaKpUrl: String = "https://services.swpc.noaa.gov/products/noaa-planetary-k-index.json",
    private val bandMhz: Int = 28,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .callTimeout(20, TimeUnit.SECONDS)
        .build()
) : LiveDataAdapter {
    private val minAllowedFreqHz = 26_000_000L
    private val maxAllowedFreqHz = 28_999_999L

    override suspend fun fetchSamples(
        userLatitude: Double?,
        userLongitude: Double?,
        selectedBandMhz: Int
    ): List<PropagationSample> = withContext(Dispatchers.IO) {
        coroutineScope {
            val kpDeferred = async { fetchCurrentKp() }
            val dxDeferred = async {
                if (selectedBandMhz == 28) fetchDxViewSamples(userLatitude, userLongitude)
                else emptyList()
            }
            val pskDeferred = async { fetchPskReporterSamples(userLatitude, userLongitude, selectedBandMhz) }

            val kp = kpDeferred.await()
            val dxSamples = dxDeferred.await()
            val pskSamples = pskDeferred.await()

            val merged = mergeSamples(dxSamples, pskSamples, kp)
            if (merged.isEmpty()) {
                throw LiveDataException("No samples from DXView/PSKReporter after merge")
            }
            merged
        }
    }

    private fun fetchDxViewSamples(
        userLatitude: Double?,
        userLongitude: Double?
    ): List<PropagationSample> {
        val urlBuilder = dxViewRefreshUrl.toHttpUrl()
            .newBuilder()
            .addQueryParameter("band", bandMhz.toString())

        if (userLatitude != null && userLongitude != null) {
            urlBuilder.addQueryParameter("id", bucketId(userLatitude, userLongitude).toString())
        }

        val body = getBody(urlBuilder.build().toString(), "hf.dxview.org")
        val root = JSONObject(body)
        val zones = root.optJSONArray("zones")
            ?: throw LiveDataException("hf.dxview.org returned no zones")

        val samples = mutableListOf<PropagationSample>()
        for (i in 0 until zones.length()) {
            val zone = zones.optJSONObject(i) ?: continue
            sampleFromDxZone(zone)?.let { samples += it }
        }
        if (samples.isEmpty()) {
            throw LiveDataException("hf.dxview.org zones were not parseable")
        }
        return samples
    }

    private fun sampleFromDxZone(zone: JSONObject): PropagationSample? {
        val zoneId = zone.optString("id", "")
        val ssbPoints = collectPoints(zone.opt("ssb_perimeter"))
        val cwPoints = collectPoints(zone.opt("cw_perimeter"))
        val digitalPoints = collectPoints(zone.opt("digital_perimeter"))
        val points = when {
            ssbPoints.isNotEmpty() -> ssbPoints
            cwPoints.isNotEmpty() -> cwPoints
            digitalPoints.isNotEmpty() -> digitalPoints
            else -> emptyList()
        }
        if (points.isEmpty()) return null

        val avgLatRad = points.map { it.first }.average()
        val avgLonRad = points.map { it.second }.average()
        val latDeg = radiansToDegrees(avgLatRad)
        val lonDeg = radiansToDegrees(avgLonRad)
        val signalClass = when {
            ssbPoints.isNotEmpty() -> 3
            cwPoints.isNotEmpty() -> 2
            else -> 1
        }

        val (snr, fof2) = when (signalClass) {
            3 -> 27 to 7.0
            2 -> 19 to 6.1
            else -> 12 to 5.3
        }

        return PropagationSample(
            bandMhz = 28,
            regionName = "DXV Zone $zoneId",
            transmissionMode = when (signalClass) {
                3 -> "FONIA"
                2 -> "CW"
                else -> "DIGITALE"
            },
            latitude = latDeg,
            longitude = lonDeg,
            snrDb = snr,
            foF2Mhz = fof2,
            kpIndex = 3
        )
    }

    private fun fetchPskReporterSamples(
        userLatitude: Double?,
        userLongitude: Double?,
        selectedBandMhz: Int
    ): List<PropagationSample> {
        val freqLow = selectedBandMhz * 1_000_000
        val freqHigh = selectedBandMhz * 1_000_000 + 999_999
        val url = pskReporterUrl.toHttpUrl().newBuilder()
            .addQueryParameter("frange", "$freqLow-$freqHigh")
            .addQueryParameter("flowStartSeconds", "-1800")
            .addQueryParameter("rptlimit", "500")
            .addQueryParameter("noactive", "1")
            .build()
            .toString()

        val xml = getBody(url, "retrieve.pskreporter.info")
        val activityPoints = parsePskActiveReceivers(xml)
            .mapNotNull { receiver ->
                if (!isAllowedFrequency(receiver.frequencyHz, freqLow.toLong(), freqHigh.toLong())) return@mapNotNull null
                val latLon = maidenheadToLatLon(receiver.locator) ?: return@mapNotNull null
                PskPoint(
                    lat = latLon.first,
                    lon = latLon.second,
                    freqHz = receiver.frequencyHz,
                    modeRaw = receiver.modeRaw
                )
            }

        if (activityPoints.isEmpty()) {
            return emptyList()
        }

        val focusLat = userLatitude ?: activityPoints.map { it.lat }.average()
        val focusLon = userLongitude ?: activityPoints.map { it.lon }.average()
        val nearby = activityPoints
            .sortedBy { haversineKm(focusLat, focusLon, it.lat, it.lon) }
            .take(40)

        return nearby.mapIndexed { index, point ->
            val snr = estimateSNRFromPsk(point, focusLat, focusLon)
            val fof2 = 4.8 + ((point.freqHz / 1_000_000.0 - 26.9) * 0.9)
            val mhz = point.freqHz / 1_000_000
            PropagationSample(
                bandMhz = selectedBandMhz,
                regionName = "PSK ${mhz} MHz · RCV ${index + 1}",
                transmissionMode = modeCategoryFromRaw(point.modeRaw),
                latitude = point.lat,
                longitude = point.lon,
                snrDb = snr,
                foF2Mhz = fof2.coerceIn(4.5, 8.0),
                kpIndex = 3
            )
        }
    }

    private fun fetchCurrentKp(): Int {
        val body = getBody(noaaKpUrl, "NOAA SWPC")
        val arr = JSONArray(body)
        var latestKp = 3.0
        for (i in 0 until arr.length()) {
            val row = arr.optJSONObject(i) ?: continue
            val kp = row.optDouble("Kp", Double.NaN)
            if (!kp.isNaN()) {
                latestKp = kp
            }
        }
        return latestKp.roundToInt().coerceIn(0, 9)
    }

    private fun mergeSamples(
        dxSamples: List<PropagationSample>,
        pskSamples: List<PropagationSample>,
        kp: Int
    ): List<PropagationSample> {
        val adjustedDx = dxSamples.map {
            it.copy(
                kpIndex = kp,
                snrDb = adjustSnrWithKp(it.snrDb, kp)
            )
        }
        val adjustedPsk = pskSamples.map {
            it.copy(
                kpIndex = kp,
                snrDb = adjustSnrWithKp(it.snrDb, kp)
            )
        }

        val merged = (adjustedDx + adjustedPsk)
            .sortedByDescending { it.snrDb }
            .distinctBy { "${it.latitude.format4()}_${it.longitude.format4()}_${it.regionName.take(4)}" }

        return merged.take(60)
    }

    private fun adjustSnrWithKp(snrDb: Int, kp: Int): Int {
        val penalty = when {
            kp <= 2 -> 0
            kp <= 4 -> 2
            kp <= 6 -> 5
            else -> 8
        }
        return (snrDb - penalty).coerceIn(-20, 40)
    }

    private fun estimateSNRFromPsk(point: PskPoint, focusLat: Double, focusLon: Double): Int {
        val distanceKm = haversineKm(focusLat, focusLon, point.lat, point.lon)
        val base = 30.0 - min(20.0, distanceKm / 900.0 * 20.0)
        val freqBoost = (point.freqHz - 26_900_000.0) / 1_200_000.0 * 2.0
        return (base + freqBoost).roundToInt().coerceIn(-15, 35)
    }

    private fun parsePskActiveReceivers(xml: String): List<PskReceiver> {
        val regex = Regex("""<activeReceiver\b[^>]*>""")
        val attrRegex = Regex("""(\w+)="([^"]*)"""")
        val receivers = mutableListOf<PskReceiver>()

        regex.findAll(xml).forEach { match ->
            val attrs = attrRegex.findAll(match.value).associate { it.groupValues[1] to it.groupValues[2] }
            val locator = attrs["locator"]?.trim().orEmpty()
            if (locator.length < 4) return@forEach
            val frequencyHz = attrs["frequency"]?.toLongOrNull() ?: return@forEach
            if (!isAllowedFrequency(frequencyHz, minAllowedFreqHz, maxAllowedFreqHz)) return@forEach
            receivers += PskReceiver(
                locator = locator,
                frequencyHz = frequencyHz,
                modeRaw = attrs["mode"]?.trim().orEmpty()
            )
        }

        return receivers
    }

    private fun modeCategoryFromRaw(modeRaw: String): String {
        val mode = modeRaw.uppercase()
        return when {
            mode.contains("AM") -> "AM"
            mode.contains("SSB") || mode.contains("USB") || mode.contains("LSB") || mode.contains("VOICE") ->
                "FONIA"
            mode.contains("CW") -> "CW"
            mode.isBlank() -> "DIGITALE"
            else -> "DIGITALE"
        }
    }

    private fun isAllowedFrequency(frequencyHz: Long, minHz: Long, maxHz: Long): Boolean {
        return frequencyHz in minHz..maxHz
    }

    private fun collectPoints(raw: Any?): List<Pair<Double, Double>> {
        if (raw !is JSONArray || raw.length() == 0) return emptyList()
        val first = raw.optJSONArray(0) ?: return emptyList()
        if (first.length() == 0) return emptyList()

        return if (first.opt(0) is Number) {
            val points = mutableListOf<Pair<Double, Double>>()
            for (p in 0 until raw.length()) {
                val point = raw.optJSONArray(p) ?: continue
                val lat = point.optDouble(0, Double.NaN)
                val lon = point.optDouble(1, Double.NaN)
                if (!lat.isNaN() && !lon.isNaN()) {
                    points += lat to lon
                }
            }
            points
        } else {
            val points = mutableListOf<Pair<Double, Double>>()
            for (poly in 0 until raw.length()) {
                val polygon = raw.optJSONArray(poly) ?: continue
                for (p in 0 until polygon.length()) {
                    val point = polygon.optJSONArray(p) ?: continue
                    val lat = point.optDouble(0, Double.NaN)
                    val lon = point.optDouble(1, Double.NaN)
                    if (!lat.isNaN() && !lon.isNaN()) {
                        points += lat to lon
                    }
                }
            }
            points
        }
    }

    private fun maidenheadToLatLon(locatorRaw: String): Pair<Double, Double>? {
        val locator = locatorRaw.trim().uppercase()
        if (locator.length < 4) return null

        val chars = locator.toCharArray()
        if (chars[0] !in 'A'..'R' || chars[1] !in 'A'..'R') return null
        if (chars[2] !in '0'..'9' || chars[3] !in '0'..'9') return null

        var lon = (chars[0] - 'A') * 20.0 - 180.0
        var lat = (chars[1] - 'A') * 10.0 - 90.0
        var lonSize = 20.0
        var latSize = 10.0

        lon += (chars[2] - '0') * 2.0
        lat += (chars[3] - '0') * 1.0
        lonSize = 2.0
        latSize = 1.0

        if (locator.length >= 6) {
            val c4 = chars[4]
            val c5 = chars[5]
            if (c4 !in 'A'..'X' || c5 !in 'A'..'X') return null
            lon += (c4 - 'A') * (2.0 / 24.0)
            lat += (c5 - 'A') * (1.0 / 24.0)
            lonSize = 2.0 / 24.0
            latSize = 1.0 / 24.0
        }

        if (locator.length >= 8) {
            val c6 = chars[6]
            val c7 = chars[7]
            if (c6 !in '0'..'9' || c7 !in '0'..'9') return null
            lon += (c6 - '0') * (lonSize / 10.0)
            lat += (c7 - '0') * (latSize / 10.0)
            lonSize /= 10.0
            latSize /= 10.0
        }

        return (lat + latSize / 2.0) to (lon + lonSize / 2.0)
    }

    private fun bucketId(latitude: Double, longitude: Double): Int {
        val latBucket = floor((latitude + 90.0) / 4.0).toInt()
        val lonBucket = floor((longitude + 180.0) / 6.0).toInt()
        return latBucket * 1000 + lonBucket
    }

    private fun getBody(url: String, sourceName: String): String {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "HF-ewap/0.1 (+android)")
            .build()

        return try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw LiveDataException("$sourceName HTTP ${response.code}")
                }
                response.body?.string()
                    ?: throw LiveDataException("$sourceName returned an empty body")
            }
        } catch (ioe: IOException) {
            throw LiveDataException("Network error while loading $sourceName", ioe)
        }
    }

    private fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val earthRadiusKm = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = kotlin.math.sin(dLat / 2).pow(2) +
            kotlin.math.cos(Math.toRadians(lat1)) * kotlin.math.cos(Math.toRadians(lat2)) *
            kotlin.math.sin(dLon / 2).pow(2)
        val c = 2 * kotlin.math.atan2(kotlin.math.sqrt(a), kotlin.math.sqrt(1 - a))
        return earthRadiusKm * c
    }

    private fun radiansToDegrees(rad: Double): Double = rad * 180.0 / PI
    private fun Double.format4(): String = "%1$.4f".format(this)
    private fun Double.roundToInt(): Int = floor(this + 0.5).toInt()

    private data class PskReceiver(
        val locator: String,
        val frequencyHz: Long,
        val modeRaw: String
    )

    private data class PskPoint(
        val lat: Double,
        val lon: Double,
        val freqHz: Long,
        val modeRaw: String
    )
}
