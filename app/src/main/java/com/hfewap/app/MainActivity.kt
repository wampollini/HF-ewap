package com.hfewap.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration as DeviceConfiguration
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.TextView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.os.LocaleListCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.hfewap.app.data.PropagationSample
import com.hfewap.app.data.live.LiveDataException
import com.hfewap.app.data.live.PropagationRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.infowindow.MarkerInfoWindow
import org.osmdroid.views.overlay.Polygon
import java.text.DateFormat
import java.util.Date
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

private const val DEFAULT_LAT = 41.9028
private const val DEFAULT_LON = 12.4964
private const val LIVE_REFRESH_INTERVAL_MS = 180_000L

class MainActivity : AppCompatActivity() {
    private val repository = PropagationRepository()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Configuration.getInstance().userAgentValue = packageName

        setContent {
            MaterialTheme {
                PropagationHomeScreen(repository = repository)
            }
        }
    }
}

private enum class RadioMode {
    FT8, SSB
}

private enum class SignalQuality {
    POOR, MEDIUM, GOOD, EXCELLENT
}

private enum class RadioBand(val mhz: Int) {
    B26(26), B27(27), B28(28)
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun PropagationHomeScreen(repository: PropagationRepository) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == DeviceConfiguration.ORIENTATION_LANDSCAPE
    val scope = rememberCoroutineScope()
    var mode by remember { mutableStateOf(RadioMode.FT8) }
    var band by remember { mutableStateOf(RadioBand.B27) }
    var userLocation by remember { mutableStateOf<GeoPoint?>(null) }
    var locationStatusKey by remember { mutableStateOf(R.string.location_status_requesting) }
    var samples by remember { mutableStateOf(repository.getMockSamples(band.mhz)) }
    var isRefreshing by remember { mutableStateOf(false) }
    var dataStatusKey by remember { mutableStateOf(R.string.data_status_mock_initial) }
    var dataError by remember { mutableStateOf<String?>(null) }
    var lastUpdateMillis by remember { mutableStateOf<Long?>(null) }
    var showSettingsDialog by remember { mutableStateOf(false) }

    suspend fun refreshFromLive() {
        if (isRefreshing) return
        isRefreshing = true
        dataError = null

        try {
            val liveSamples = repository.getLiveSamples(
                userLatitude = userLocation?.latitude,
                userLongitude = userLocation?.longitude,
                selectedBandMhz = band.mhz
            )
            samples = liveSamples
            dataStatusKey = R.string.data_status_live
            lastUpdateMillis = System.currentTimeMillis()
        } catch (e: LiveDataException) {
            samples = repository.getMockSamples(band.mhz)
            dataStatusKey = R.string.data_status_fallback
            dataError = e.message ?: e.javaClass.simpleName
            lastUpdateMillis = System.currentTimeMillis()
        } finally {
            isRefreshing = false
        }
    }
    val bandSamples = samples.filter { it.bandMhz == band.mhz }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            scope.launch {
                locationStatusKey = R.string.location_status_fetching
                try {
                    userLocation = fetchCurrentLocation(context)?.let { GeoPoint(it.latitude, it.longitude) }
                    locationStatusKey = if (userLocation != null) {
                        R.string.location_status_ready
                    } else {
                        R.string.location_status_unavailable
                    }
                } catch (_: SecurityException) {
                    locationStatusKey = R.string.location_status_permission_denied
                } catch (_: IllegalStateException) {
                    locationStatusKey = R.string.location_status_unavailable
                }
            }
        } else {
            locationStatusKey = R.string.location_status_permission_denied
        }
    }

    LaunchedEffect(band) {
        refreshFromLive()
        while (true) {
            delay(LIVE_REFRESH_INTERVAL_MS)
            refreshFromLive()
        }
    }

    LaunchedEffect(Unit) {
        if (hasLocationPermission(context)) {
            scope.launch {
                locationStatusKey = R.string.location_status_fetching
                try {
                    userLocation = fetchCurrentLocation(context)?.let { GeoPoint(it.latitude, it.longitude) }
                    locationStatusKey = if (userLocation != null) {
                        R.string.location_status_ready
                    } else {
                        R.string.location_status_unavailable
                    }
                } catch (_: SecurityException) {
                    locationStatusKey = R.string.location_status_permission_denied
                } catch (_: IllegalStateException) {
                    locationStatusKey = R.string.location_status_unavailable
                }
            }
        } else {
            permissionLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    Scaffold(
        topBar = {
            if (!isLandscape) {
                TopAppBar(
                    title = { Text(text = stringResource(id = R.string.app_title)) },
                    actions = {
                        TextButton(onClick = { showSettingsDialog = true }) {
                            Text(text = stringResource(id = R.string.settings_title))
                        }
                    }
                )
            }
        }
    ) { padding ->
        if (isLandscape) {
            PropagationMap(
                samples = bandSamples,
                mode = mode,
                userLocation = userLocation,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                showNoOpeningsText = false
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    DataSourceCard(
                        dataStatus = stringResource(id = dataStatusKey),
                        selectedBandLabel = "${band.mhz} MHz",
                        lastUpdateMillis = lastUpdateMillis,
                        isRefreshing = isRefreshing,
                        errorMessage = dataError,
                        onManualRefresh = {
                            scope.launch {
                                refreshFromLive()
                            }
                        }
                    )
                }
                item {
                    BandSelector(
                        band = band,
                        onBandSelected = { band = it }
                    )
                }
                item {
                    ModeSelector(
                        mode = mode,
                        onModeSelected = { mode = it }
                    )
                }
                item {
                    LocalConditionsCard(
                        mode = mode,
                        userLocation = userLocation,
                        samples = bandSamples,
                        locationStatus = stringResource(id = locationStatusKey)
                    )
                }
                item {
                    PropagationMap(
                        samples = bandSamples,
                        mode = mode,
                        userLocation = userLocation
                    )
                }
                item {
                    HeatmapLegend()
                }
                item {
                    QuickGuideCard()
                }
                item {
                    DataOriginsCard()
                }
                item {
                    GlossaryCard()
                }
                item {
                    Text(
                        text = stringResource(id = R.string.education_blurb),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                items(bandSamples) { sample ->
                    SampleCard(sample = sample, mode = mode)
                }
                item {
                    Text(
                        text = stringResource(id = R.string.credits_message),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }

        if (showSettingsDialog) {
            SettingsDialog(
                hasLocationPermission = hasLocationPermission(context),
                onDismiss = { showSettingsDialog = false },
                onRequestLocationPermission = {
                    permissionLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
                },
                onOpenAppSettings = { openAppSettings(context) },
                onSelectLanguage = { langTag ->
                    if (langTag == "system") {
                        AppCompatDelegate.setApplicationLocales(LocaleListCompat.getEmptyLocaleList())
                    } else {
                        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(langTag))
                    }
                    (context as? AppCompatActivity)?.recreate()
                }
            )
        }
    }
}

@Composable
private fun SettingsDialog(
    hasLocationPermission: Boolean,
    onDismiss: () -> Unit,
    onRequestLocationPermission: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onSelectLanguage: (String) -> Unit
) {
    val currentTag = currentLanguageTag()
    var selectedLang by remember(currentTag) { mutableStateOf(currentTag) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(id = R.string.settings_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(id = R.string.settings_permissions_title),
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        text = if (hasLocationPermission) {
                            stringResource(id = R.string.permission_status_granted)
                        } else {
                            stringResource(id = R.string.permission_status_denied)
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = onRequestLocationPermission) {
                            Text(text = stringResource(id = R.string.request_permission))
                        }
                    }
                    Text(
                        text = stringResource(id = R.string.open_app_settings),
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.clickable { onOpenAppSettings() }
                    )
                    Text(
                        text = stringResource(id = R.string.open_app_settings_hint),
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(id = R.string.settings_language_title),
                        style = MaterialTheme.typography.titleSmall
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        LanguageChip(
                            label = stringResource(id = R.string.language_system),
                            selected = selectedLang == "system"
                        ) {
                            selectedLang = "system"
                            onSelectLanguage("system")
                        }
                        LanguageChip(
                            label = stringResource(id = R.string.language_it),
                            selected = selectedLang == "it"
                        ) {
                            selectedLang = "it"
                            onSelectLanguage("it")
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        LanguageChip(
                            label = stringResource(id = R.string.language_en),
                            selected = selectedLang == "en"
                        ) {
                            selectedLang = "en"
                            onSelectLanguage("en")
                        }
                        LanguageChip(
                            label = stringResource(id = R.string.language_es),
                            selected = selectedLang == "es"
                        ) {
                            selectedLang = "es"
                            onSelectLanguage("es")
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(id = R.string.close_settings))
            }
        }
    )
}

@Composable
private fun LanguageChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(text = label) }
    )
}

@Composable
private fun DataSourceCard(
    dataStatus: String,
    selectedBandLabel: String,
    lastUpdateMillis: Long?,
    isRefreshing: Boolean,
    errorMessage: String?,
    onManualRefresh: () -> Unit
) {
    Card {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(id = R.string.data_source_title),
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                text = stringResource(id = R.string.data_band_format, selectedBandLabel),
                style = MaterialTheme.typography.bodySmall
            )
            Text(text = dataStatus, style = MaterialTheme.typography.bodyMedium)
            val updateText = if (lastUpdateMillis == null) {
                stringResource(id = R.string.last_update_unknown)
            } else {
                stringResource(
                    id = R.string.last_update_format,
                    formatLastUpdateTime(lastUpdateMillis)
                )
            }
            Text(text = updateText, style = MaterialTheme.typography.bodySmall)

            if (isRefreshing) {
                Text(
                    text = stringResource(id = R.string.data_refreshing),
                    style = MaterialTheme.typography.bodySmall
                )
            }

            if (!errorMessage.isNullOrBlank()) {
                Text(
                    text = stringResource(id = R.string.data_error_format, errorMessage),
                    style = MaterialTheme.typography.bodySmall
                )
            }

            FilledTonalButton(
                onClick = onManualRefresh,
                enabled = !isRefreshing
            ) {
                Text(text = stringResource(id = R.string.refresh_now))
            }
        }
    }
}

@Composable
private fun BandSelector(band: RadioBand, onBandSelected: (RadioBand) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = band == RadioBand.B26,
            onClick = { onBandSelected(RadioBand.B26) },
            label = { Text(text = "26 MHz") }
        )
        FilterChip(
            selected = band == RadioBand.B27,
            onClick = { onBandSelected(RadioBand.B27) },
            label = { Text(text = "27 MHz") }
        )
        FilterChip(
            selected = band == RadioBand.B28,
            onClick = { onBandSelected(RadioBand.B28) },
            label = { Text(text = "28 MHz") }
        )
    }
}

@Composable
private fun ModeSelector(mode: RadioMode, onModeSelected: (RadioMode) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = mode == RadioMode.FT8,
            onClick = { onModeSelected(RadioMode.FT8) },
            label = { Text(text = stringResource(id = R.string.mode_ft8)) }
        )
        FilterChip(
            selected = mode == RadioMode.SSB,
            onClick = { onModeSelected(RadioMode.SSB) },
            label = { Text(text = stringResource(id = R.string.mode_ssb)) }
        )
    }
}

@Composable
private fun LocalConditionsCard(
    mode: RadioMode,
    userLocation: GeoPoint?,
    samples: List<PropagationSample>,
    locationStatus: String
) {
    Card {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(
                    id = R.string.local_conditions_title,
                    if (mode == RadioMode.FT8) stringResource(id = R.string.mode_ft8)
                    else stringResource(id = R.string.mode_ssb)
                ),
                style = MaterialTheme.typography.titleMedium
            )
            Text(text = locationStatus, style = MaterialTheme.typography.bodySmall)

            if (userLocation != null) {
                val nearest = nearestSample(userLocation, samples)
                if (nearest != null) {
                    Text(
                        text = stringResource(
                            id = R.string.local_conditions_region,
                            nearest.regionName
                        ),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = propagationSummary(nearest, mode),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = stringResource(
                            id = R.string.mode_recommended_format,
                            nearest.transmissionMode
                        ),
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        text = stringResource(
                            id = R.string.metrics_format,
                            nearest.snrDb,
                            nearest.foF2Mhz,
                            nearest.kpIndex
                        ),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
    }
}

@Composable
private fun PropagationMap(
    samples: List<PropagationSample>,
    mode: RadioMode,
    userLocation: GeoPoint?,
    modifier: Modifier = Modifier
        .fillMaxWidth()
        .height(360.dp),
    showNoOpeningsText: Boolean = true
) {
    val context = LocalContext.current
    var centeredOnUser by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        Configuration.getInstance().load(context, context.getSharedPreferences("osmdroid", 0))
    }

    Box(
        modifier = modifier.clipToBounds()
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                MapView(ctx).apply {
                    setTileSource(TileSourceFactory.MAPNIK)
                    setMultiTouchControls(true)
                    controller.setZoom(4.5)
                    controller.setCenter(GeoPoint(DEFAULT_LAT, DEFAULT_LON))
                }
            },
            update = { mapView ->
                mapView.overlays.clear()
                val visibleSamples = samples.filter { qualityForMode(it, mode) != SignalQuality.POOR }

                if (userLocation != null && !centeredOnUser) {
                    mapView.controller.setCenter(userLocation)
                    mapView.controller.setZoom(6.0)
                    centeredOnUser = true
                }

                visibleSamples.forEach { sample ->
                    val quality = qualityForMode(sample, mode)
                    val center = GeoPoint(sample.latitude, sample.longitude)
                    val fill = qualityFillColor(quality)
                    val stroke = qualityStrokeColor(quality)
                    val infoWindow = SampleMarkerInfoWindow(mapView)

                    val zone = Polygon(mapView).apply {
                        points = Polygon.pointsAsCircle(center, 70_000.0)
                        fillColor = fill
                        strokeColor = stroke
                        strokeWidth = 3f
                        setInfoWindow(null)
                        setOnClickListener { _, _, _ -> true }
                    }
                    mapView.overlays.add(zone)

                    Marker(mapView).apply {
                        position = center
                        title = sample.regionName
                        snippet = sample.transmissionMode
                        relatedObject = sample
                        this.infoWindow = infoWindow
                        setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                        mapView.overlays.add(this)
                    }
                }

                if (userLocation != null) {
                    Marker(mapView).apply {
                        position = userLocation
                        title = context.getString(R.string.user_position_marker)
                        snippet = context.getString(R.string.user_position_snippet)
                        setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                        mapView.overlays.add(this)
                    }
                }

                mapView.invalidate()
            }
        )
    }
    if (showNoOpeningsText && samples.none { qualityForMode(it, mode) != SignalQuality.POOR }) {
        Text(
            modifier = Modifier.padding(top = 8.dp),
            text = stringResource(id = R.string.no_openings_now),
            style = MaterialTheme.typography.bodySmall
        )
    }
}

@Composable
private fun QuickGuideCard() {
    Card {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(id = R.string.quick_guide_title),
                style = MaterialTheme.typography.titleSmall
            )
            Text(
                text = stringResource(id = R.string.quick_guide_body),
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@Composable
private fun DataOriginsCard() {
    Card {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(id = R.string.data_origins_title),
                style = MaterialTheme.typography.titleSmall
            )
            Text(
                text = stringResource(id = R.string.data_origins_body),
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@Composable
private fun GlossaryCard() {
    Card {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(id = R.string.glossary_title),
                style = MaterialTheme.typography.titleSmall
            )
            Text(
                text = stringResource(id = R.string.glossary_body),
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@Composable
private fun HeatmapLegend() {
    Card {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(id = R.string.legend_title),
                style = MaterialTheme.typography.titleSmall
            )
            Text(
                text = stringResource(id = R.string.legend_quality_section),
                style = MaterialTheme.typography.bodySmall
            )
            LegendRow(color = Color(0xFF1565C0), text = stringResource(id = R.string.quality_excellent))
            LegendRow(color = Color(0xFF2E7D32), text = stringResource(id = R.string.quality_good))
            LegendRow(color = Color(0xFFF9A825), text = stringResource(id = R.string.quality_medium))
            LegendRow(color = Color(0xFFC62828), text = stringResource(id = R.string.quality_poor))
            Text(
                text = stringResource(id = R.string.legend_mode_section),
                style = MaterialTheme.typography.bodySmall
            )
            LegendModeTextRow(color = Color(0xFF0D47A1), text = stringResource(id = R.string.mode_digital))
            LegendModeTextRow(color = Color(0xFF1B5E20), text = stringResource(id = R.string.mode_voice))
            LegendModeTextRow(color = Color(0xFF6A1B9A), text = stringResource(id = R.string.mode_am))
            LegendModeTextRow(color = Color(0xFFBF360C), text = stringResource(id = R.string.mode_cw))
        }
    }
}

@Composable
private fun LegendRow(color: Color, text: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(14.dp)
                .background(color = color)
        )
        Text(text = text, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun LegendModeTextRow(color: Color, text: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(14.dp)
                .background(color = color)
        )
        Text(text = text, color = color, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun SampleCard(sample: PropagationSample, mode: RadioMode) {
    Card {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(text = sample.regionName, style = MaterialTheme.typography.titleMedium)
            Text(
                text = propagationSummary(sample, mode),
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                text = stringResource(
                    id = R.string.mode_recommended_format,
                    sample.transmissionMode
                ),
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                text = stringResource(
                    id = R.string.metrics_format,
                    sample.snrDb,
                    sample.foF2Mhz,
                    sample.kpIndex
                ),
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@Composable
private fun propagationSummary(sample: PropagationSample, mode: RadioMode): String {
    val qualityText = when (qualityForMode(sample, mode)) {
        SignalQuality.EXCELLENT -> stringResource(id = R.string.quality_excellent)
        SignalQuality.GOOD -> stringResource(id = R.string.quality_good)
        SignalQuality.MEDIUM -> stringResource(id = R.string.quality_medium)
        SignalQuality.POOR -> stringResource(id = R.string.quality_poor)
    }

    return stringResource(
        id = R.string.summary_format,
        qualityText,
        sample.foF2Mhz,
        sample.kpIndex
    )
}

private fun qualityForMode(sample: PropagationSample, mode: RadioMode): SignalQuality {
    return when (mode) {
        RadioMode.FT8 -> when {
            sample.snrDb >= 18 && sample.kpIndex <= 3 && sample.foF2Mhz >= 5.8 -> SignalQuality.EXCELLENT
            sample.snrDb >= 12 && sample.kpIndex <= 4 && sample.foF2Mhz >= 5.0 -> SignalQuality.GOOD
            sample.snrDb >= 8 && sample.kpIndex <= 5 && sample.foF2Mhz >= 4.5 -> SignalQuality.MEDIUM
            else -> SignalQuality.POOR
        }

        RadioMode.SSB -> when {
            sample.snrDb >= 30 && sample.kpIndex <= 1 && sample.foF2Mhz >= 7.0 -> SignalQuality.EXCELLENT
            sample.snrDb >= 24 && sample.kpIndex <= 2 && sample.foF2Mhz >= 6.5 -> SignalQuality.GOOD
            sample.snrDb >= 18 && sample.kpIndex <= 3 && sample.foF2Mhz >= 5.5 -> SignalQuality.MEDIUM
            else -> SignalQuality.POOR
        }
    }
}

private fun qualityFillColor(quality: SignalQuality): Int {
    return when (quality) {
        SignalQuality.EXCELLENT -> AndroidColor.argb(95, 21, 101, 192)
        SignalQuality.GOOD -> AndroidColor.argb(95, 46, 125, 50)
        SignalQuality.MEDIUM -> AndroidColor.argb(95, 249, 168, 37)
        SignalQuality.POOR -> AndroidColor.argb(95, 198, 40, 40)
    }
}

private fun qualityStrokeColor(quality: SignalQuality): Int {
    return when (quality) {
        SignalQuality.EXCELLENT -> AndroidColor.rgb(21, 101, 192)
        SignalQuality.GOOD -> AndroidColor.rgb(46, 125, 50)
        SignalQuality.MEDIUM -> AndroidColor.rgb(249, 168, 37)
        SignalQuality.POOR -> AndroidColor.rgb(198, 40, 40)
    }
}

private class SampleMarkerInfoWindow(mapView: MapView) :
    MarkerInfoWindow(R.layout.marker_info_window, mapView) {
    override fun onOpen(item: Any?) {
        val marker = item as? Marker ?: return
        val sample = marker.relatedObject as? PropagationSample ?: return

        mView.findViewById<TextView>(R.id.markerTitle).text = sample.regionName

        val modeText = mView.findViewById<TextView>(R.id.markerMode)
        modeText.text = "Mode: ${sample.transmissionMode}"
        modeText.setTextColor(
            when (sample.transmissionMode.uppercase()) {
                "DIGITALE" -> AndroidColor.rgb(13, 71, 161)
                "FONIA" -> AndroidColor.rgb(27, 94, 32)
                "AM" -> AndroidColor.rgb(106, 27, 154)
                "CW" -> AndroidColor.rgb(191, 54, 12)
                else -> AndroidColor.rgb(66, 66, 66)
            }
        )

        mView.findViewById<TextView>(R.id.markerMetrics).text =
            "Band ${sample.bandMhz} MHz · SNR ${sample.snrDb} dB · foF2(i) ${"%.1f".format(sample.foF2Mhz)} · Kp ${sample.kpIndex}"
    }

    override fun onClose() = Unit
}

private fun hasLocationPermission(context: Context): Boolean {
    val fine = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.ACCESS_FINE_LOCATION
    ) == PackageManager.PERMISSION_GRANTED
    val coarse = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.ACCESS_COARSE_LOCATION
    ) == PackageManager.PERMISSION_GRANTED
    return fine || coarse
}

@SuppressLint("MissingPermission")
private suspend fun fetchCurrentLocation(context: Context): android.location.Location? {
    val fusedClient = LocationServices.getFusedLocationProviderClient(context)
    val cancellationTokenSource = CancellationTokenSource()

    return suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation {
            cancellationTokenSource.cancel()
        }

        fusedClient.getCurrentLocation(
            Priority.PRIORITY_BALANCED_POWER_ACCURACY,
            cancellationTokenSource.token
        ).addOnSuccessListener { location ->
            continuation.resume(location)
        }.addOnFailureListener { error ->
            continuation.resumeWithException(
                IllegalStateException("Failed to fetch current location", error)
            )
        }
    }
}

private fun nearestSample(userLocation: GeoPoint, samples: List<PropagationSample>): PropagationSample? {
    return samples.minByOrNull { sample ->
        haversineKm(
            userLocation.latitude,
            userLocation.longitude,
            sample.latitude,
            sample.longitude
        )
    }
}

private fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val earthRadiusKm = 6371.0
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)
    val a = sin(dLat / 2) * sin(dLat / 2) +
        cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
        sin(dLon / 2) * sin(dLon / 2)
    val c = 2 * atan2(sqrt(a), sqrt(1 - a))
    return earthRadiusKm * c
}

private fun currentLanguageTag(): String {
    val tags = AppCompatDelegate.getApplicationLocales().toLanguageTags()
    if (tags.isBlank()) return "system"
    val first = tags.split(',').first().lowercase()
    return when {
        first.startsWith("it") -> "it"
        first.startsWith("en") -> "en"
        first.startsWith("es") -> "es"
        else -> "system"
    }
}

private fun openAppSettings(context: Context) {
    val intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", context.packageName, null)
    )
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(intent)
}

private fun formatLastUpdateTime(timestampMillis: Long): String {
    return DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(timestampMillis))
}
