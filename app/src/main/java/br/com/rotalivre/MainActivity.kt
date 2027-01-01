package br.com.rotalivre

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.res.ColorStateList
import android.content.pm.PackageManager
import android.content.res.Resources
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import br.com.rotalivre.data.BlockedSegmentRepository
import br.com.rotalivre.data.FairRepository
import br.com.rotalivre.data.GeoOverlayRepository
import br.com.rotalivre.data.GeocodingClient
import br.com.rotalivre.data.FavoritesStore
import br.com.rotalivre.data.Place
import br.com.rotalivre.data.SearchBoxClient
import br.com.rotalivre.databinding.ActivityMainBinding
import br.com.rotalivre.diagnostics.DiagnosticsLog
import br.com.rotalivre.engine.CandidateLog
import br.com.rotalivre.engine.Fair
import br.com.rotalivre.engine.FairCalendar
import br.com.rotalivre.engine.GeoOverlay
import br.com.rotalivre.engine.LatLng
import br.com.rotalivre.engine.PlanAttempt
import br.com.rotalivre.engine.RouteAudit
import br.com.rotalivre.engine.ResolvedSegment
import br.com.rotalivre.engine.RouteRequest
import br.com.rotalivre.engine.SegmentCatalog
import br.com.rotalivre.engine.SegmentShadow
import br.com.rotalivre.monitor.FairMonitorService
import br.com.rotalivre.monitor.GoogleMapsHandoff
import br.com.rotalivre.monitor.HandoffStore
import br.com.rotalivre.monitor.ModeResult
import br.com.rotalivre.monitor.NavMode
import br.com.rotalivre.monitor.NavigationModeController
import br.com.rotalivre.monitor.SessionAction
import br.com.rotalivre.navigation.AuthorityDecision
import br.com.rotalivre.navigation.AuditingAuthority
import br.com.rotalivre.navigation.ConventionalAuthority
import br.com.rotalivre.navigation.FairEngineAuthority
import br.com.rotalivre.navigation.MapboxRouteProvider
import br.com.rotalivre.navigation.RouteAuthority
import br.com.rotalivre.ui.PlannerPanel
import com.mapbox.bindgen.Expected
import com.mapbox.common.location.Location
import com.mapbox.geojson.Feature
import com.mapbox.geojson.FeatureCollection
import com.mapbox.geojson.Point
import com.mapbox.maps.CameraOptions
import com.mapbox.maps.EdgeInsets
import com.mapbox.maps.ImageHolder
import com.mapbox.maps.Style
import com.mapbox.maps.extension.style.layers.addLayer
import com.mapbox.maps.extension.style.layers.generated.CircleLayer
import com.mapbox.maps.extension.style.sources.addSource
import com.mapbox.maps.extension.style.sources.generated.GeoJsonSource
import com.mapbox.maps.extension.style.sources.generated.geoJsonSource
import com.mapbox.maps.extension.style.sources.getSourceAs
import com.mapbox.maps.plugin.LocationPuck2D
import com.mapbox.maps.plugin.animation.camera
import com.mapbox.maps.plugin.gestures.gestures
import com.mapbox.maps.plugin.locationcomponent.OnIndicatorPositionChangedListener
import com.mapbox.maps.plugin.locationcomponent.location
import com.mapbox.maps.plugin.scalebar.scalebar
import com.mapbox.navigation.base.ExperimentalPreviewMapboxNavigationAPI
import com.mapbox.navigation.base.TimeFormat
import com.mapbox.navigation.base.formatter.DistanceFormatterOptions
import com.mapbox.navigation.base.options.NavigationOptions
import com.mapbox.navigation.base.route.NavigationRoute
import com.mapbox.navigation.base.trip.model.RouteLegProgress
import com.mapbox.navigation.base.trip.model.RouteProgress
import com.mapbox.navigation.core.MapboxNavigation
import com.mapbox.navigation.core.arrival.ArrivalObserver
import com.mapbox.navigation.core.directions.session.RoutesExtra
import com.mapbox.navigation.core.directions.session.RoutesObserver
import com.mapbox.navigation.core.formatter.MapboxDistanceFormatter
import com.mapbox.navigation.core.lifecycle.MapboxNavigationApp
import com.mapbox.navigation.core.lifecycle.MapboxNavigationObserver
import com.mapbox.navigation.core.lifecycle.requireMapboxNavigation
import com.mapbox.navigation.core.replay.route.ReplayProgressObserver
import com.mapbox.navigation.core.replay.route.ReplayRouteMapper
import com.mapbox.navigation.core.trip.session.LocationMatcherResult
import com.mapbox.navigation.core.trip.session.LocationObserver
import com.mapbox.navigation.core.trip.session.OffRouteObserver
import com.mapbox.navigation.core.trip.session.RouteProgressObserver
import com.mapbox.navigation.core.trip.session.VoiceInstructionsObserver
import com.mapbox.navigation.tripdata.maneuver.api.MapboxManeuverApi
import com.mapbox.navigation.tripdata.progress.api.MapboxTripProgressApi
import com.mapbox.navigation.tripdata.progress.model.DistanceRemainingFormatter
import com.mapbox.navigation.tripdata.progress.model.EstimatedTimeToArrivalFormatter
import com.mapbox.navigation.tripdata.progress.model.PercentDistanceTraveledFormatter
import com.mapbox.navigation.tripdata.progress.model.TimeRemainingFormatter
import com.mapbox.navigation.tripdata.progress.model.TripProgressUpdateFormatter
import com.mapbox.navigation.ui.base.util.MapboxNavigationConsumer
import com.mapbox.navigation.ui.maps.NavigationStyles
import com.mapbox.navigation.ui.maps.camera.NavigationCamera
import com.mapbox.navigation.ui.maps.camera.data.MapboxNavigationViewportDataSource
import com.mapbox.navigation.ui.maps.camera.lifecycle.NavigationBasicGesturesHandler
import com.mapbox.navigation.ui.maps.camera.state.NavigationCameraState
import com.mapbox.navigation.ui.maps.location.NavigationLocationProvider
import com.mapbox.navigation.ui.maps.route.arrow.api.MapboxRouteArrowApi
import com.mapbox.navigation.ui.maps.route.arrow.api.MapboxRouteArrowView
import com.mapbox.navigation.ui.maps.route.arrow.model.RouteArrowOptions
import com.mapbox.navigation.ui.maps.route.line.api.MapboxRouteLineApi
import com.mapbox.navigation.ui.maps.route.line.api.MapboxRouteLineView
import com.mapbox.navigation.ui.maps.route.line.model.MapboxRouteLineApiOptions
import com.mapbox.navigation.ui.maps.route.line.model.MapboxRouteLineViewOptions
import com.mapbox.navigation.ui.maps.route.line.model.RouteLineColorResources
import com.mapbox.navigation.voice.api.MapboxSpeechApi
import com.mapbox.navigation.voice.api.MapboxVoiceInstructionsPlayer
import com.mapbox.navigation.voice.model.SpeechAnnouncement
import com.mapbox.navigation.voice.model.SpeechError
import com.mapbox.navigation.voice.model.SpeechValue
import com.mapbox.navigation.voice.model.SpeechVolume
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import java.util.Calendar
import kotlin.math.roundToInt

/**
 * Tela única do navegador.
 *
 * O recálculo e as alternativas automáticas do Navigation SDK ficam desligados. Toda rota, inicial
 * ou de recálculo, é pedida à [RouteAuthority] e só entra no SDK por [setActiveRoute].
 * Hoje a autoridade é a navegação convencional (Marco B); no Marco D passa a ser o motor de feiras,
 * trocando apenas [BuildConfig.FAIR_ENGINE_ENABLED].
 */
@OptIn(ExperimentalPreviewMapboxNavigationAPI::class) // simulação de trajeto (replay), como no exemplo oficial
class MainActivity : AppCompatActivity() {

    private enum class UiState { IDLE, PLANNING, PREVIEW, NAVIGATING }

    private lateinit var binding: ActivityMainBinding
    private lateinit var diagnostics: DiagnosticsLog
    private lateinit var geocoding: GeocodingClient

    private lateinit var navigationCamera: NavigationCamera
    private lateinit var viewportDataSource: MapboxNavigationViewportDataSource
    private lateinit var maneuverApi: MapboxManeuverApi
    private lateinit var tripProgressApi: MapboxTripProgressApi
    private lateinit var routeLineApi: MapboxRouteLineApi
    private lateinit var routeLineView: MapboxRouteLineView
    private val routeArrowApi = MapboxRouteArrowApi()
    private lateinit var routeArrowView: MapboxRouteArrowView
    private lateinit var speechApi: MapboxSpeechApi
    private lateinit var voiceInstructionsPlayer: MapboxVoiceInstructionsPlayer
    private val navigationLocationProvider = NavigationLocationProvider()
    private val replayRouteMapper = ReplayRouteMapper()
    private var replayProgressObserver: ReplayProgressObserver? = null

    private val routeProvider by lazy { MapboxRouteProvider(this, { mapboxNavigation }) }
    private val authority: RouteAuthority by lazy {
        val decider = if (BuildConfig.FAIR_ENGINE_ENABLED) FairEngineAuthority(routeProvider, ::activeFairsNow)
        else ConventionalAuthority(routeProvider)
        // Só diagnóstico: repassa a mesma decisão e registra o evento route_audit (plano e recálculo),
        // com as candidatas e a comparação observacional por trecho.
        AuditingAuthority(decider, ::activeFairsNow, diagnostics, segmentShadow)
    }

    private var allFairs: List<Fair> = emptyList()

    /** Interdição por trecho em modo observacional (só registro; não muda rotas). Null sem dados. */
    private var segmentShadow: SegmentShadow? = null

    /** Registros de trechos.json ligados à base (usados também na conferência da camada geográfica). */
    private var resolvedSegments: List<ResolvedSegment> = emptyList()
    private var uiState = UiState.IDLE
    private var destination: LatLng? = null
    private var destinationLabel: String = ""
    private var plannedRoute: NavigationRoute? = null
    private var activeRoute: NavigationRoute? = null
    private var simulating = false
    private var tripSessionStarted = false
    private var isMuted = false
    private var offRoute = false

    /** Cada plano/recálculo recebe um número; respostas de gerações antigas são descartadas (achado R3). */
    private var generation = 0
    private var planJob: Job? = null
    private var retryJob: Job? = null
    private lateinit var plannerPanel: PlannerPanel

    /** Origem usada na prévia atual: GPS (navegação real permitida) ou endereço digitado (só simulação). */
    private var planOriginIsGps = true
    private var planOriginLabel = ""

    /** Chegada já tratada nesta navegação: a mensagem e a limpeza acontecem uma vez só. */
    private var arrivalHandled = false
    private var arrivalToast: Toast? = null

    /** Posição do ícone do veículo: alimenta o trecho já percorrido (cinza) da linha da rota. */
    private val traveledLineListener = OnIndicatorPositionChangedListener { point ->
        if (uiState != UiState.NAVIGATING) return@OnIndicatorPositionChangedListener
        val style = binding.mapView.mapboxMap.style ?: return@OnIndicatorPositionChangedListener
        routeLineView.renderRouteLineUpdate(style, routeLineApi.updateTraveledRouteLine(point))
    }

    // Experimental (poc-google-maps): Google Maps externo + monitor de feiras.
    private lateinit var handoffStore: HandoffStore
    private var navMode = NavigationModeController()
    private var handoffDialog: AlertDialog? = null
    private var handoffJob: Job? = null

    private val pixelDensity = Resources.getSystem().displayMetrics.density
    private val overviewPadding by lazy { EdgeInsets(140.0 * pixelDensity, 40.0 * pixelDensity, 200.0 * pixelDensity, 40.0 * pixelDensity) }
    private val followingPadding by lazy { EdgeInsets(180.0 * pixelDensity, 40.0 * pixelDensity, 150.0 * pixelDensity, 40.0 * pixelDensity) }

    // ---------------------------------------------------------------- permissões

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (hasLocationPermission()) {
            startRealTripSessionIfPossible()
        } else {
            showBanner(getString(R.string.permission_needed), warning = true)
        }
    }

    private fun hasLocationPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun requestPermissionsIfNeeded() {
        val needed = buildList {
            if (!hasLocationPermission()) {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
                add(Manifest.permission.ACCESS_COARSE_LOCATION)
            }
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isNotEmpty()) permissionLauncher.launch(needed.toTypedArray())
    }

    // ---------------------------------------------------------------- observadores do SDK

    private var firstLocation = true

    private val locationObserver = object : LocationObserver {
        override fun onNewRawLocation(rawLocation: Location) {
            if (uiState == UiState.NAVIGATING) {
                diagnostics.event(
                    "gps_raw",
                    mapOf(
                        "lat" to rawLocation.latitude, "lng" to rawLocation.longitude,
                        "acc" to rawLocation.horizontalAccuracy, "spd" to rawLocation.speed, "brg" to rawLocation.bearing,
                    ),
                )
            }
        }

        override fun onNewLocationMatcherResult(locationMatcherResult: LocationMatcherResult) {
            val enhanced = locationMatcherResult.enhancedLocation
            navigationLocationProvider.changePosition(enhanced, locationMatcherResult.keyPoints)
            viewportDataSource.onLocationChanged(enhanced)
            viewportDataSource.evaluate()
            if (firstLocation) {
                firstLocation = false
                binding.mapView.mapboxMap.setCamera(
                    CameraOptions.Builder().center(Point.fromLngLat(enhanced.longitude, enhanced.latitude)).zoom(14.5).build(),
                )
            }
            if (uiState == UiState.NAVIGATING) {
                diagnostics.event(
                    "gps_matched",
                    mapOf(
                        "lat" to enhanced.latitude, "lng" to enhanced.longitude,
                        "brg" to enhanced.bearing, "spd" to enhanced.speed, "offRoad" to locationMatcherResult.isOffRoad,
                    ),
                )
            }
        }
    }

    private val routeProgressObserver = RouteProgressObserver { routeProgress ->
        viewportDataSource.onRouteProgressChanged(routeProgress)
        viewportDataSource.evaluate()
        binding.mapView.mapboxMap.style?.let { style ->
            routeArrowView.renderManeuverUpdate(style, routeArrowApi.addUpcomingManeuverArrow(routeProgress))
        }
        val maneuvers = maneuverApi.getManeuvers(routeProgress)
        maneuvers.fold(
            { error -> diagnostics.event("maneuver_error", mapOf("msg" to error.errorMessage)) },
            {
                if (!offRoute) binding.maneuverView.visibility = View.VISIBLE
                binding.maneuverView.renderManeuvers(maneuvers)
            },
        )
        // Trecho já percorrido em cinza: o SDK recorta a mesma linha, sem recalcular a rota.
        binding.mapView.mapboxMap.style?.let { style ->
            routeLineApi.updateWithRouteProgress(routeProgress) { result -> routeLineView.renderRouteLineUpdate(style, result) }
        }
        renderTripProgress(routeProgress)
        logProgress(routeProgress)
    }

    private var lastProgressLog = 0L
    private fun logProgress(progress: RouteProgress) {
        val now = System.currentTimeMillis()
        if (now - lastProgressLog < 1000) return
        lastProgressLog = now
        val step = progress.currentLegProgress?.currentStepProgress
        diagnostics.event(
            "progress",
            mapOf(
                "remain_m" to progress.distanceRemaining.toDouble(),
                "step_remain_m" to step?.distanceRemaining?.toDouble(),
                "step_index" to step?.stepIndex,
                "state" to progress.currentState.name,
            ),
        )
    }

    private val routesObserver = RoutesObserver { result ->
        val routes = result.navigationRoutes
        if (routes.isNotEmpty()) {
            routeLineApi.setNavigationRoutes(routes) { value ->
                binding.mapView.mapboxMap.style?.let { routeLineView.renderRouteDrawData(it, value) }
            }
            viewportDataSource.onRouteChanged(routes.first())
            viewportDataSource.evaluate()
            // Guarda: com recálculo e alternativas do SDK desligados, nenhuma rota deveria chegar por
            // outro caminho. Se chegar, não é aceita: a autoridade calcula a substituta.
            val external = result.reason == RoutesExtra.ROUTES_UPDATE_REASON_REROUTE ||
                result.reason == RoutesExtra.ROUTES_UPDATE_REASON_ALTERNATIVE
            if (external && routes.first().id != activeRoute?.id) {
                diagnostics.event("route_from_sdk_rejected", mapOf("reason" to result.reason))
                replanFromCurrentPosition("sdk_route")
            }
        } else {
            binding.mapView.mapboxMap.style?.let { style ->
                routeLineApi.clearRouteLine { value -> routeLineView.renderClearRouteLineValue(style, value) }
                routeArrowView.render(style, routeArrowApi.clearArrows())
            }
            viewportDataSource.clearRouteData()
            viewportDataSource.evaluate()
        }
    }

    private val offRouteObserver = OffRouteObserver { isOffRoute ->
        offRoute = isOffRoute
        diagnostics.event("off_route", mapOf("value" to isOffRoute))
        if (uiState != UiState.NAVIGATING) return@OffRouteObserver
        if (isOffRoute) {
            // Não manter instrução antiga como se fosse válida (achado R1).
            binding.maneuverView.visibility = View.INVISIBLE
            replanFromCurrentPosition("off_route")
        } else {
            binding.maneuverView.visibility = View.VISIBLE
            if (planJob?.isActive != true) hideBanner()
        }
    }

    private val arrivalObserver = object : ArrivalObserver {
        override fun onWaypointArrival(routeProgress: RouteProgress) = Unit
        override fun onNextRouteLegStart(routeLegProgress: RouteLegProgress) = Unit
        override fun onFinalDestinationArrival(routeProgress: RouteProgress) {
            // Uma vez por navegação: o SDK pode avisar de novo antes de a rota ser limpa.
            if (arrivalHandled || uiState != UiState.NAVIGATING) return
            arrivalHandled = true
            diagnostics.event("arrival")
            finishTripAtArrival()
        }
    }

    private val voiceInstructionsObserver = VoiceInstructionsObserver { voiceInstructions ->
        speechApi.generate(voiceInstructions, speechCallback)
    }

    private val speechCallback = MapboxNavigationConsumer<Expected<SpeechError, SpeechValue>> { expected ->
        expected.fold(
            { error -> voiceInstructionsPlayer.play(error.fallback, voicePlayerCallback) },
            { value -> voiceInstructionsPlayer.play(value.announcement, voicePlayerCallback) },
        )
    }

    private val voicePlayerCallback = MapboxNavigationConsumer<SpeechAnnouncement> { value -> speechApi.clean(value) }

    private val mapboxNavigation: MapboxNavigation by requireMapboxNavigation(
        // CREATED (e não RESUMED): os observadores continuam ativos com a tela bloqueada,
        // para voz, recálculo e chegada funcionarem em segundo plano.
        onCreatedObserver = object : MapboxNavigationObserver {
            override fun onAttached(mapboxNavigation: MapboxNavigation) {
                // O motor Rota Livre controla o trajeto: o SDK não recalcula nem troca de rota sozinho.
                mapboxNavigation.setRerouteEnabled(false)
                mapboxNavigation.setContinuousAlternativesEnabled(false)
                mapboxNavigation.registerRoutesObserver(routesObserver)
                mapboxNavigation.registerLocationObserver(locationObserver)
                mapboxNavigation.registerRouteProgressObserver(routeProgressObserver)
                mapboxNavigation.registerVoiceInstructionsObserver(voiceInstructionsObserver)
                mapboxNavigation.registerOffRouteObserver(offRouteObserver)
                mapboxNavigation.registerArrivalObserver(arrivalObserver)
                startRealTripSessionIfPossible()
            }

            override fun onDetached(mapboxNavigation: MapboxNavigation) {
                mapboxNavigation.unregisterRoutesObserver(routesObserver)
                mapboxNavigation.unregisterLocationObserver(locationObserver)
                mapboxNavigation.unregisterRouteProgressObserver(routeProgressObserver)
                mapboxNavigation.unregisterVoiceInstructionsObserver(voiceInstructionsObserver)
                mapboxNavigation.unregisterOffRouteObserver(offRouteObserver)
                mapboxNavigation.unregisterArrivalObserver(arrivalObserver)
                replayProgressObserver?.let { mapboxNavigation.unregisterRouteProgressObserver(it) }
            }
        },
        onInitialize = this::initNavigation,
    )

    // ---------------------------------------------------------------- ciclo de vida

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        diagnostics = DiagnosticsLog(this)
        diagnostics.startSession("app")
        diagnostics.event("app_start", mapOf("version" to BuildConfig.VERSION_NAME))

        val token = getString(R.string.mapbox_access_token)
        geocoding = GeocodingClient(token)
        if (token.isBlank()) {
            AlertDialog.Builder(this).setMessage(R.string.token_missing).setPositiveButton(android.R.string.ok, null).show()
        }

        allFairs = FairRepository.load(this)
        diagnostics.event("fairs_loaded", mapOf("count" to allFairs.size, "engine" to BuildConfig.FAIR_ENGINE_ENABLED))
        loadSegmentShadow()
        loadGeoOverlay()

        setupCamera()
        setupNavigationUi()
        setupMap()
        setupMapChrome()
        setupControls()
        setupPlannerPanel()
        setupGoogleMapsHandoff()
        setupTripPanel()
        requestPermissionsIfNeeded()
        render(UiState.IDLE)
    }

    override fun onDestroy() {
        super.onDestroy()
        binding.mapView.location.removeOnIndicatorPositionChangedListener(traveledLineListener)
        arrivalToast?.cancel()
        maneuverApi.cancel()
        routeLineApi.cancel()
        routeLineView.cancel()
        speechApi.cancel()
        voiceInstructionsPlayer.shutdown()
        diagnostics.close()
    }

    /**
     * Lê `trechos.json` e liga cada registro à feira da base pelo código oficial (endereço + dia).
     * Só diagnóstico: qualquer falha deixa [segmentShadow] nulo e o app segue como antes.
     */
    private fun loadSegmentShadow() {
        try {
            val loaded = BlockedSegmentRepository.load(this)
            val resolved = SegmentCatalog.resolve(loaded.records, allFairs)
            resolvedSegments = resolved
            segmentShadow = if (resolved.isEmpty()) null else SegmentShadow(resolved)
            diagnostics.event(
                "segments_loaded",
                mapOf(
                    "count" to resolved.size,
                    "error" to loaded.error,
                    "segments" to JSONArray(CandidateLog.segments(resolved)),
                ),
            )
        } catch (e: Exception) {
            segmentShadow = null
            diagnostics.event("segments_load_error", mapOf("error" to (e.message ?: e.javaClass.simpleName)))
        }
    }

    /**
     * Camada de inteligência geográfica (E1): lê `geo_inteligencia.json`, valida e registra no
     * diagnóstico o que aconteceria com cada registro. NÃO substitui [allFairs]: o motor continua
     * recebendo exatamente as coordenadas oficiais. Nenhuma correção é ativada nesta build.
     */
    private fun loadGeoOverlay() {
        try {
            val parsed = GeoOverlayRepository.load(this)
            val result = GeoOverlay.resolve(
                fairs = allFairs,
                records = parsed.records,
                activated = GEO_ACTIVATION,
                segments = resolvedSegments,
                parseErrors = parsed.errors,
            )
            diagnostics.event(
                "geo_overlay_loaded",
                GeoOverlay.summary(result) + mapOf(
                    "activation" to GEO_ACTIVATION.size,
                    "engine_input_unchanged" to true,
                    "resolved_equals_official" to (result.fairs == allFairs),
                    "lines" to JSONArray(GeoOverlay.logLines(result)),
                ),
            )
        } catch (e: Exception) {
            diagnostics.event(
                "geo_overlay_error",
                mapOf("error" to (e.message ?: e.javaClass.simpleName), "fallback" to "coordenadas oficiais (sem garantia de que estejam corretas)"),
            )
        }
    }

    private fun initNavigation() {
        MapboxNavigationApp.setup(NavigationOptions.Builder(this).build())
        binding.mapView.location.apply {
            setLocationProvider(navigationLocationProvider)
            locationPuck = LocationPuck2D(
                bearingImage = ImageHolder.from(com.mapbox.navigation.ui.components.R.drawable.mapbox_navigation_puck_icon),
            )
            puckBearingEnabled = true
            enabled = true
        }
    }

    @SuppressLint("MissingPermission")
    private fun startRealTripSessionIfPossible() {
        val nav = MapboxNavigationApp.current() ?: return
        if (!hasLocationPermission() || tripSessionStarted) return
        if (!navMode.mapboxSessionAllowed()) return // Google Maps em uso: nunca duas sessões ao mesmo tempo
        nav.startTripSession()
        tripSessionStarted = true
        simulating = false
        diagnostics.event("trip_session", mapOf("mode" to "real"))
    }

    // ---------------------------------------------------------------- configuração de UI

    private fun setupCamera() {
        viewportDataSource = MapboxNavigationViewportDataSource(binding.mapView.mapboxMap)
        viewportDataSource.overviewPadding = overviewPadding
        viewportDataSource.followingPadding = followingPadding
        navigationCamera = NavigationCamera(binding.mapView.mapboxMap, binding.mapView.camera, viewportDataSource)
        binding.mapView.camera.addCameraAnimationsLifecycleListener(NavigationBasicGesturesHandler(navigationCamera))
        navigationCamera.registerNavigationCameraStateChangeObserver { state ->
            val navigating = uiState == UiState.NAVIGATING
            binding.recenter.visibility = when (state) {
                NavigationCameraState.TRANSITION_TO_FOLLOWING, NavigationCameraState.FOLLOWING -> View.INVISIBLE
                else -> if (navigating) View.VISIBLE else View.INVISIBLE
            }
        }
    }

    private fun setupNavigationUi() {
        val distanceFormatterOptions = DistanceFormatterOptions.Builder(this).build()
        maneuverApi = MapboxManeuverApi(MapboxDistanceFormatter(distanceFormatterOptions))
        tripProgressApi = MapboxTripProgressApi(
            TripProgressUpdateFormatter.Builder(this)
                .distanceRemainingFormatter(DistanceRemainingFormatter(distanceFormatterOptions))
                .timeRemainingFormatter(TimeRemainingFormatter(this))
                .percentRouteTraveledFormatter(PercentDistanceTraveledFormatter())
                .estimatedTimeToArrivalFormatter(EstimatedTimeToArrivalFormatter(this, TimeFormat.TWENTY_FOUR_HOURS))
                .build(),
        )
        speechApi = MapboxSpeechApi(this, "pt-BR")
        voiceInstructionsPlayer = MapboxVoiceInstructionsPlayer(this, "pt-BR")
        // Linha "que some": o trecho atrás do veículo muda para cinza (o restante continua azul).
        routeLineApi = MapboxRouteLineApi(MapboxRouteLineApiOptions.Builder().vanishingRouteLineEnabled(true).build())
        routeLineView = MapboxRouteLineView(
            MapboxRouteLineViewOptions.Builder(this)
                .routeLineBelowLayerId("road-label-navigation")
                .routeLineColorResources(
                    RouteLineColorResources.Builder()
                        .routeLineTraveledColor(ContextCompat.getColor(this, R.color.rl_route_traveled))
                        .build(),
                )
                .build(),
        )
        routeArrowView = MapboxRouteArrowView(RouteArrowOptions.Builder(this).build())
    }

    private fun setupMap() {
        binding.mapView.mapboxMap.setCamera(
            CameraOptions.Builder().center(Point.fromLngLat(-46.6333, -23.5505)).zoom(11.0).build(),
        )
        binding.mapView.mapboxMap.loadStyle(NavigationStyles.NAVIGATION_DAY_STYLE) { style ->
            routeLineView.initializeLayers(style)
            if (BuildConfig.FAIR_ENGINE_ENABLED) addFairsLayer(style)
            binding.mapView.gestures.addOnMapLongClickListener { point ->
                if (uiState == UiState.IDLE || uiState == UiState.PREVIEW) {
                    plannerPanel.setDestinationFromMap(
                        Place("Ponto escolhido no mapa", "", LatLng(point.latitude(), point.longitude())),
                    )
                }
                true
            }
        }
    }

    /**
     * Ajustes visuais da tela, sem tocar na câmera:
     * - a escala gráfica do Mapbox (barra preta com distâncias no canto superior esquerdo) é desligada;
     * - os componentes superiores (manobras, avisos, som, recentralizar) começam abaixo da barra de status,
     *   pelo espaçador statusBarSpacer. O mapa continua ocupando a tela toda.
     */
    private fun setupMapChrome() {
        binding.mapView.scalebar.enabled = false
        val spacer = binding.statusBarSpacer
        ViewCompat.setOnApplyWindowInsetsListener(spacer) { view, insets ->
            val top = insets.getInsets(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout()).top
            val params = view.layoutParams
            if (params.height != top) {
                params.height = top
                view.layoutParams = params
            }
            insets
        }
        ViewCompat.requestApplyInsets(spacer)
    }

    /** Feiras ativas hoje como pontos laranja (só as ativas, como na versão web). */
    private fun addFairsLayer(style: Style) {
        style.addSource(geoJsonSource(FAIRS_SOURCE) {}.featureCollection(activeFairsCollection()))
        style.addLayer(
            CircleLayer(FAIRS_LAYER, FAIRS_SOURCE).apply {
                circleRadius(6.0)
                circleColor(Color.parseColor("#F59B3C"))
                circleStrokeColor(Color.parseColor("#12181E"))
                circleStrokeWidth(1.5)
            },
        )
    }

    private fun refreshFairsLayer() {
        binding.mapView.mapboxMap.style?.getSourceAs<GeoJsonSource>(FAIRS_SOURCE)?.featureCollection(activeFairsCollection())
    }

    private fun activeFairsCollection(): FeatureCollection =
        FeatureCollection.fromFeatures(
            activeFairsNow().mapNotNull { fair ->
                fair.location?.let { Feature.fromGeometry(Point.fromLngLat(it.lng, it.lat)) }
            },
        )

    private fun activeFairsNow(): List<Fair> {
        val now = Calendar.getInstance()
        return FairCalendar.activeFairs(allFairs, FairCalendar.weekdayOf(now), FairCalendar.minutesOf(now))
    }

    private fun setupControls() {
        binding.startButton.setOnClickListener { startNavigation() }
        binding.simulateCheck.setOnCheckedChangeListener { _, _ -> updateStartAvailability() }
        binding.cancelButton.setOnClickListener { cancelPreview() }
        binding.stop.setOnClickListener { stopNavigation(reason = "user_stop") }
        binding.recenter.setOnClickListener { navigationCamera.requestNavigationCameraToFollowing() }
        binding.routeOverview.setOnClickListener { navigationCamera.requestNavigationCameraToOverview() }
        binding.soundButton.setOnClickListener {
            isMuted = !isMuted
            if (isMuted) {
                binding.soundButton.mute()
                voiceInstructionsPlayer.volume(SpeechVolume(0f))
            } else {
                binding.soundButton.unmute()
                voiceInstructionsPlayer.volume(SpeechVolume(1f))
            }
        }
        binding.soundButton.unmute()
        binding.diagnosticsButton.setOnClickListener {
            val intent = diagnostics.shareLatestIntent()
            if (intent == null) {
                Toast.makeText(this, "Ainda não há registro.", Toast.LENGTH_SHORT).show()
            } else {
                startActivity(Intent.createChooser(intent, getString(R.string.diagnostics)))
            }
        }
    }

    /** Painel de busca e planejamento: só interface; o cálculo segue por [chooseDestination]. */
    private fun setupPlannerPanel() {
        plannerPanel = PlannerPanel(
            activity = this,
            binding = binding,
            geocoding = geocoding,
            favorites = FavoritesStore(this),
            nearLocation = { navigationLocationProvider.lastLocation?.let { LatLng(it.latitude, it.longitude) } },
            log = { type, fields -> diagnostics.event(type, fields) },
            // Estabelecimentos por nome (Search Box); ruas e endereços continuam pela Geocoding v6.
            searchBox = SearchBoxClient(getString(R.string.mapbox_access_token)),
            onCalculate = { origin, target ->
                chooseDestination(target.location, placeLabel(target), manualOrigin = origin)
            },
        )
        plannerPanel.setup()
    }

    private fun placeLabel(place: Place) = listOf(place.name, place.detail).filter { it.isNotBlank() }.joinToString(", ")

    // ---------------------------------------------------------------- planejamento inicial

    private fun currentOrigin(): Pair<LatLng, Double?>? {
        val location = navigationLocationProvider.lastLocation ?: return null
        // Rumo só é confiável em movimento; parado, deixamos o roteador escolher o sentido.
        val bearing = location.bearing?.takeIf { (location.speed ?: 0.0) >= 2.0 }
        return LatLng(location.latitude, location.longitude) to bearing
    }

    /**
     * [manualOrigin] nulo = origem pelo GPS (posição e rumo atuais, como antes).
     * Origem digitada vale para a prévia e para a simulação; a navegação real exige o GPS.
     */
    private fun chooseDestination(target: LatLng, label: String, manualOrigin: Place? = null) {
        val origin = if (manualOrigin != null) manualOrigin.location to null else currentOrigin()
        if (origin == null) {
            showBanner(getString(R.string.planner_waiting_gps), warning = false)
            return
        }
        planOriginIsGps = manualOrigin == null
        planOriginLabel = if (manualOrigin == null) getString(R.string.planner_my_location) else placeLabel(manualOrigin)
        destination = target
        destinationLabel = label
        val gen = ++generation
        planJob?.cancel()
        if (BuildConfig.FAIR_ENGINE_ENABLED) refreshFairsLayer()
        render(UiState.PLANNING)
        diagnostics.event(
            "plan_start",
            mapOf(
                "dest_lat" to target.lat, "dest_lng" to target.lng, "label" to label,
                "origin_gps" to planOriginIsGps, "authority" to authority.name,
            ),
        )
        val startedAt = System.currentTimeMillis()
        planJob = lifecycleScope.launch {
            val decision = authority.authorize(origin.first, target, origin.second)
            if (gen != generation) return@launch
            logDecision("plan", decision, System.currentTimeMillis() - startedAt)
            when (decision) {
                is AuthorityDecision.Approved -> {
                    plannedRoute = decision.route
                    showPreview(decision.route, decision.summary)
                }
                is AuthorityDecision.NoValidRoute -> {
                    render(UiState.IDLE)
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Sem rota")
                        .setMessage(
                            decision.message +
                                if (decision.details.isEmpty()) "" else "\n\n" + decision.details.take(5).joinToString("\n") { "• $it" },
                        )
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
                is AuthorityDecision.ProviderFailed -> {
                    render(UiState.IDLE)
                    showBanner(getString(R.string.router_failed) + "\n(${decision.reason})", warning = true)
                }
            }
        }
    }

    private fun showPreview(route: NavigationRoute, summary: String) {
        routeLineApi.setNavigationRoutes(listOf(route)) { value ->
            binding.mapView.mapboxMap.style?.let { routeLineView.renderRouteDrawData(it, value) }
        }
        viewportDataSource.onRouteChanged(route)
        viewportDataSource.evaluate()
        navigationCamera.requestNavigationCameraToOverview()
        val minutes = (route.directionsRoute.duration() / 60.0).roundToInt().coerceAtLeast(1)
        val km = route.directionsRoute.distance() / 1000.0
        binding.previewTitle.text = "$minutes min • ${"%.1f".format(km).replace('.', ',')} km"
        // Máximo de duas linhas: a prévia precisa caber na margem inferior da visão geral da câmera.
        binding.previewDetail.text =
            if (planOriginIsGps) "Para: $destinationLabel\n$summary" else "De: $planOriginLabel\nPara: $destinationLabel"
        render(UiState.PREVIEW)
        updateStartAvailability()
    }

    /** Navegação real só com origem no GPS; com origem digitada, apenas simulação. */
    private fun updateStartAvailability() {
        binding.startButton.isEnabled = planOriginIsGps || binding.simulateCheck.isChecked
        binding.previewOriginNotice.visibility = if (planOriginIsGps) View.GONE else View.VISIBLE
    }

    private fun cancelPreview() {
        generation++
        planJob?.cancel()
        plannedRoute = null
        destination = null
        clearRouteLine()
        render(UiState.IDLE)
    }

    private fun clearRouteLine() {
        binding.mapView.mapboxMap.style?.let { style ->
            routeLineApi.clearRouteLine { value -> routeLineView.renderClearRouteLineValue(style, value) }
            routeArrowView.render(style, routeArrowApi.clearArrows())
        }
        viewportDataSource.clearRouteData()
        viewportDataSource.evaluate()
    }

    // ---------------------------------------------------------------- navegação

    @SuppressLint("MissingPermission")
    private fun startNavigation() {
        val route = plannedRoute ?: return
        if (navMode.startRotaLivreNavigation() is ModeResult.Refused) { // Google Maps em uso
            showBanner(getString(R.string.google_blocked_navigation), warning = true)
            return
        }
        arrivalHandled = false
        clearTripPanel()
        val nav = mapboxNavigation
        simulating = binding.simulateCheck.isChecked
        diagnostics.startSession(if (simulating) "sim" else "trip")
        diagnostics.event("navigation_start", mapOf("simulated" to simulating, "dest" to destinationLabel, "route_id" to route.id))
        if (simulating) {
            nav.stopTripSession()
            nav.startReplayTripSession()
            tripSessionStarted = true
            val observer = ReplayProgressObserver(nav.mapboxReplayer)
            replayProgressObserver = observer
            nav.registerRouteProgressObserver(observer)
        } else {
            startRealTripSessionIfPossible()
        }
        setActiveRoute(route, origin = "plan")
        if (simulating) {
            nav.mapboxReplayer.stop()
            nav.mapboxReplayer.clearEvents()
            val events = replayRouteMapper.mapDirectionsRouteGeometry(route.directionsRoute)
            nav.mapboxReplayer.pushEvents(events)
            nav.mapboxReplayer.seekTo(events.first())
            nav.mapboxReplayer.play()
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        render(UiState.NAVIGATING)
        navigationCamera.requestNavigationCameraToFollowing()
    }

    /** Única porta de entrada de rotas no SDK: sempre uma rota já validada pelo motor. */
    private fun setActiveRoute(route: NavigationRoute, origin: String) {
        activeRoute = route
        mapboxNavigation.setNavigationRoutes(listOf(route))
        diagnostics.event("route_set", mapOf("origin" to origin, "route_id" to route.id, "duration_s" to route.directionsRoute.duration()))
    }

    private fun stopNavigation(reason: String) {
        generation++
        planJob?.cancel()
        retryJob?.cancel()
        diagnostics.event("navigation_stop", mapOf("reason" to reason))
        navMode.stopRotaLivreNavigation()
        val nav = MapboxNavigationApp.current()
        nav?.setNavigationRoutes(emptyList())
        activeRoute = null
        plannedRoute = null
        destination = null
        offRoute = false
        if (simulating && nav != null) {
            nav.mapboxReplayer.stop()
            nav.mapboxReplayer.clearEvents()
            replayProgressObserver?.let { nav.unregisterRouteProgressObserver(it) }
            replayProgressObserver = null
            nav.stopTripSession()
            tripSessionStarted = false
            startRealTripSessionIfPossible()
        }
        simulating = false
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        clearRouteLine()
        hideBanner()
        render(UiState.IDLE)
        diagnostics.startSession("app")
    }

    // ---------------------------------------------------------------- recálculo pelo motor

    private fun replanFromCurrentPosition(trigger: String) {
        val target = destination ?: return
        if (uiState != UiState.NAVIGATING) return
        if (planJob?.isActive == true) return
        val origin = currentOrigin() ?: return
        val gen = ++generation
        retryJob?.cancel()
        showBanner(getString(R.string.replanning), warning = false)
        diagnostics.event("replan_start", mapOf("trigger" to trigger, "lat" to origin.first.lat, "lng" to origin.first.lng, "brg" to origin.second))
        val startedAt = System.currentTimeMillis()
        planJob = lifecycleScope.launch {
            val decision = authority.authorize(origin.first, target, origin.second)
            // Resposta de uma geração antiga ou de uma navegação já encerrada: descartar (achado R3).
            if (gen != generation || uiState != UiState.NAVIGATING) {
                diagnostics.event("replan_discarded", mapOf("gen" to gen))
                return@launch
            }
            logDecision("replan", decision, System.currentTimeMillis() - startedAt)
            when (decision) {
                is AuthorityDecision.Approved -> {
                    setActiveRoute(decision.route, origin = "replan")
                    hideBanner()
                    binding.maneuverView.visibility = View.VISIBLE
                }
                is AuthorityDecision.NoValidRoute -> {
                    // Sem rota válida: remove a rota antiga (instruções inválidas) e avisa com clareza.
                    activeRoute = null
                    mapboxNavigation.setNavigationRoutes(emptyList())
                    scheduleRetry(getString(R.string.no_safe_route))
                }
                is AuthorityDecision.ProviderFailed -> scheduleRetry(getString(R.string.router_failed))
            }
        }
    }

    /** Nova tentativa a cada 10 s enquanto a navegação estiver ativa e sem rota válida. */
    private fun scheduleRetry(message: String) {
        showBanner(message, warning = true)
        retryJob?.cancel()
        retryJob = lifecycleScope.launch {
            delay(10_000)
            if (uiState == UiState.NAVIGATING && (offRoute || activeRoute == null)) {
                replanFromCurrentPosition("retry")
            }
        }
    }

    private fun logDecision(kind: String, decision: AuthorityDecision, elapsedMs: Long) {
        diagnostics.event(
            "${kind}_result",
            mapOf(
                "authority" to authority.name,
                "result" to decision.javaClass.simpleName,
                "elapsed_ms" to elapsedMs,
                "attempts" to describe(decision.attempts),
            ),
        )
    }

    private fun describe(attempts: List<PlanAttempt>) = attempts.joinToString(" | ") {
        "${it.index}:${it.kind} ex=${it.exclusions} via=${it.via} cand=${it.candidates} " +
            "unsafe=${it.unsafeFairIds.joinToString(",")} err=${it.error ?: "-"} ${it.elapsedMs}ms"
    }

    // ---------------------------------------------------------------- experimental: Google Maps externo + monitor

    /**
     * Opção secundária "Ir com Google Maps" (branch poc-google-maps).
     * O Google Maps recebe só o destino e escolhe o caminho; o Rota Livre não controla o Google.
     * Enquanto isso, a sessão Mapbox fica parada e o [FairMonitorService] acompanha as feiras.
     * Nada aqui altera o motor, a autoridade de rotas nem o recálculo.
     */
    private fun setupGoogleMapsHandoff() {
        handoffStore = HandoffStore(this)
        navMode = NavigationModeController(if (handoffStore.isActive()) NavMode.GOOGLE_HANDOFF else NavMode.ROTA_LIVRE_IDLE)
        FairMonitorService.createChannels(this)
        binding.googleMapsButton.setOnClickListener { onGoogleMapsClicked() }
        // Só no build DEV: toque longo no botão Google liga/desliga o modo teste
        // "todas as feiras da base ativas" (feiras simuladas), antes de abrir o Google Maps.
        if (BuildConfig.BUILD_TYPE == "dev") {
            binding.googleMapsButton.setOnLongClickListener {
                val enabled = !devAllFairsTest()
                devPrefs().edit().putBoolean(DEV_ALL_FAIRS_TEST, enabled).apply()
                updateGoogleButtonTestMarker()
                Toast.makeText(
                    this,
                    if (enabled) R.string.google_test_mode_on else R.string.google_test_mode_off,
                    Toast.LENGTH_SHORT,
                ).show()
                diagnostics.event("dev_all_fairs_test", mapOf("enabled" to enabled))
                true
            }
            updateGoogleButtonTestMarker()
        }
        diagnostics.event("handoff_state", mapOf("mode" to navMode.mode.name, "monitor_running" to FairMonitorService.running))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        if (intent?.getBooleanExtra(FairMonitorService.EXTRA_FROM_MONITOR, false) == true) {
            diagnostics.event("handoff_return", mapOf("detour" to intent.getBooleanExtra(FairMonitorService.EXTRA_SHOW_DETOUR, false)))
            intent.removeExtra(FairMonitorService.EXTRA_FROM_MONITOR)
            intent.removeExtra(FairMonitorService.EXTRA_SHOW_DETOUR)
        }
        if (navMode.mode == NavMode.GOOGLE_HANDOFF) showHandoffDialog()
    }

    private fun onGoogleMapsClicked() {
        val target = destination ?: return
        if (uiState != UiState.PREVIEW) return
        if (!planOriginIsGps) {
            showBanner(getString(R.string.google_need_gps_origin), warning = true)
            return
        }
        if (!hasLocationPermission()) {
            showBanner(getString(R.string.google_need_location), warning = true)
            requestPermissionsIfNeeded()
            return
        }
        if (!GoogleMapsHandoff.isInstalled(this)) {
            diagnostics.event("handoff_google_missing", emptyMap())
            AlertDialog.Builder(this)
                .setTitle(R.string.google_not_installed_title)
                .setMessage(R.string.google_not_installed_message)
                .setPositiveButton(R.string.google_use_rota_livre) { _, _ -> startNavigation() }
                .setNeutralButton(R.string.google_install) { _, _ -> GoogleMapsHandoff.openStore(this) }
                .setNegativeButton(R.string.cancel, null)
                .show()
            return
        }
        // Sem confirmação: aviso breve e automático (2 s, sem botões, sem bloquear a tela) e o
        // Google Maps abre assim que o monitor estiver ativo, sem esperar o aviso sumir.
        val label = destinationLabel
        val inFair = RouteAudit.fairsContaining(target, activeFairsNow()).firstOrNull()?.fair?.address
        val allFairsTest = devAllFairsTest()
        showHandoffNotice(inFair, allFairsTest)
        beginGoogleHandoff(target, label, allFairsTest)
    }

    private fun beginGoogleHandoff(target: LatLng, label: String, allFairsTest: Boolean) {
        val origin = currentOrigin()
        handoffJob?.cancel()
        handoffJob = lifecycleScope.launch {
            // Rota provável: a mais rápida da Mapbox, sem restrições. Só estimativa para o pré-aviso;
            // não é a rota do Google. Falhou? Segue sem ela (o monitor usa só posição e rumo).
            val probable: List<LatLng> = if (origin == null) emptyList() else try {
                routeProvider.fetch(RouteRequest(origin.first, target, origin.second, exclusions = emptyList()))
                    .minByOrNull { it.durationSeconds }?.geometry ?: emptyList()
            } catch (e: Exception) {
                diagnostics.event("handoff_probable_route_failed", mapOf("error" to (e.message ?: e.javaClass.simpleName)))
                emptyList()
            }
            val result = navMode.requestGoogleHandoff()
            if (result is ModeResult.Refused) {
                showBanner(result.reason, warning = true)
                return@launch
            }
            handoffStore.save(HandoffStore.Handoff(target, label, System.currentTimeMillis(), probable, allFairsTest))
            diagnostics.event(
                "handoff_start",
                mapOf(
                    "dest_lat" to target.lat, "dest_lng" to target.lng, "label" to label,
                    "probable_route_points" to probable.size, "all_fairs_test" to allFairsTest,
                ),
            )
            var opened = false
            var monitorStarted = false
            for (action in (result as ModeResult.Ok).actions) {
                when (action) {
                    SessionAction.STOP_MAPBOX_TRIP_SESSION -> {
                        MapboxNavigationApp.current()?.stopTripSession()
                        tripSessionStarted = false
                        diagnostics.event("trip_session", mapOf("mode" to "stopped_for_google"))
                    }
                    SessionAction.START_FAIR_MONITOR -> {
                        // Com o app ainda visível (exigência do Android para localização "durante o uso");
                        // o Google só abre depois que o serviço confirmou que está em primeiro plano.
                        FairMonitorService.start(this@MainActivity)
                        val deadline = System.currentTimeMillis() + MONITOR_START_TIMEOUT_MS
                        while (!FairMonitorService.running && System.currentTimeMillis() < deadline) delay(100)
                        monitorStarted = FairMonitorService.running
                        if (!monitorStarted) break
                    }
                    SessionAction.OPEN_GOOGLE_MAPS -> opened = GoogleMapsHandoff.launchNavigation(this@MainActivity, target)
                    else -> Unit
                }
            }
            hideBanner()
            if (!monitorStarted || !opened) {
                diagnostics.event("handoff_failed", mapOf("monitor_started" to monitorStarted, "google_opened" to opened))
                finishHandoff(planDetour = false)
                showBanner(getString(if (!monitorStarted) R.string.google_monitor_failed else R.string.google_launch_failed), warning = true)
                return@launch
            }
            // A prévia antiga deixa de valer; o destino fica salvo no HandoffStore.
            cancelPreview()
        }
    }

    private fun devPrefs() = getSharedPreferences("dev_settings", MODE_PRIVATE)

    /** Modo teste (só DEV): todas as feiras da base contam como ativas no monitor. Em outros builds, sempre falso. */
    private fun devAllFairsTest(): Boolean =
        BuildConfig.BUILD_TYPE == "dev" && devPrefs().getBoolean(DEV_ALL_FAIRS_TEST, false)

    /** Contorno laranja no botão Google enquanto o modo teste estiver ligado. */
    private fun updateGoogleButtonTestMarker() {
        val color = if (devAllFairsTest()) R.color.fair_orange else R.color.rl_field_stroke
        binding.googleMapsButton.strokeColor = ColorStateList.valueOf(ContextCompat.getColor(this, color))
    }

    /** Aviso breve com ícone de confirmação; some sozinho em cerca de 2 s e não recebe toques. */
    private fun showHandoffNotice(destinationFairAddress: String?, allFairsTest: Boolean) {
        val extra = listOfNotNull(
            destinationFairAddress?.let { getString(R.string.google_notice_destination_in_fair, it) },
            if (allFairsTest) getString(R.string.google_notice_test_mode) else null,
        )
        binding.handoffNoticeExtra.text = extra.joinToString("\n")
        binding.handoffNoticeExtra.visibility = if (extra.isEmpty()) View.GONE else View.VISIBLE
        val notice = binding.handoffNotice
        notice.removeCallbacks(hideHandoffNotice)
        notice.alpha = 0f
        notice.visibility = View.VISIBLE
        notice.animate().alpha(1f).setDuration(150).start()
        notice.postDelayed(hideHandoffNotice, HANDOFF_NOTICE_MS)
    }

    private val hideHandoffNotice = Runnable {
        binding.handoffNotice.animate().alpha(0f).setDuration(200)
            .withEndAction { binding.handoffNotice.visibility = View.GONE }.start()
    }

    /** Tela de retorno: o usuário decide; o Rota Livre nunca fecha nem altera o Google Maps. */
    private fun showHandoffDialog() {
        if (handoffDialog?.isShowing == true) return
        val saved = handoffStore.load()
        if (saved == null) {
            finishHandoff(planDetour = false)
            return
        }
        val place = saved.label.ifBlank { "o destino" }
        val running = FairMonitorService.running
        val builder = AlertDialog.Builder(this)
            .setTitle(R.string.google_return_title)
            .setCancelable(false)
            .setPositiveButton(R.string.google_return_detour) { _, _ -> finishHandoff(planDetour = true) }
        if (running) {
            builder.setMessage(getString(R.string.google_return_active, place))
                .setNegativeButton(R.string.google_return_back) { _, _ ->
                    diagnostics.event("handoff_back_to_google", emptyMap())
                    if (!GoogleMapsHandoff.launchNavigation(this, saved.destination)) {
                        showBanner(getString(R.string.google_launch_failed), warning = true)
                        finishHandoff(planDetour = false)
                    }
                }
                .setNeutralButton(R.string.google_return_finish) { _, _ -> finishHandoff(planDetour = false) }
        } else {
            builder.setMessage(getString(R.string.google_return_ended, place))
                .setNegativeButton(R.string.google_return_close) { _, _ -> finishHandoff(planDetour = false) }
        }
        handoffDialog = builder.show()
    }

    /** Volta ao modo Rota Livre: encerra o monitor, retoma a sessão Mapbox e, se pedido, calcula o desvio. */
    private fun finishHandoff(planDetour: Boolean) {
        handoffJob?.cancel()
        val saved = handoffStore.load()
        val result = navMode.returnToRotaLivre(monitorAlreadyStopped = !FairMonitorService.running)
        if (result is ModeResult.Ok) {
            for (action in result.actions) {
                when (action) {
                    SessionAction.STOP_FAIR_MONITOR -> FairMonitorService.stop(this)
                    SessionAction.START_MAPBOX_TRIP_SESSION -> startRealTripSessionIfPossible()
                    else -> Unit
                }
            }
        }
        handoffStore.clear()
        diagnostics.event("handoff_end", mapOf("detour" to planDetour, "had_state" to (saved != null)))
        if (planDetour && saved != null) planDetourFromFreshGps(saved.destination, saved.label)
    }

    /**
     * Desvio a partir da posição ATUAL: espera uma leitura nova da sessão Mapbox recém-retomada
     * (a última posição guardada é de antes do Google Maps) e então usa o fluxo normal de
     * planejamento ([chooseDestination]), com o motor e a autoridade de sempre.
     */
    private fun planDetourFromFreshGps(target: LatLng, label: String) {
        val before = navigationLocationProvider.lastLocation
        showBanner(getString(R.string.google_waiting_fresh_gps), warning = false)
        handoffJob = lifecycleScope.launch {
            val deadline = System.currentTimeMillis() + FRESH_GPS_TIMEOUT_MS
            while (navigationLocationProvider.lastLocation == null || navigationLocationProvider.lastLocation === before) {
                if (System.currentTimeMillis() > deadline) {
                    hideBanner()
                    diagnostics.event("handoff_detour_no_gps", emptyMap())
                    AlertDialog.Builder(this@MainActivity)
                        .setMessage(R.string.google_no_fresh_gps)
                        .setPositiveButton(R.string.google_retry) { _, _ -> planDetourFromFreshGps(target, label) }
                        .setNegativeButton(R.string.cancel, null)
                        .show()
                    return@launch
                }
                delay(500)
            }
            hideBanner()
            chooseDestination(target, label)
        }
    }

    // ---------------------------------------------------------------- painel de navegação e chegada

    private fun setupTripPanel() {
        // O painel fica acima da barra de navegação do sistema (tela de ponta a ponta no Android 15+).
        val panel = binding.tripProgressCard
        val basePadding = panel.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(panel) { view, insets ->
            val bottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, basePadding + bottom)
            insets
        }
        ViewCompat.requestApplyInsets(panel)
        binding.mapView.location.addOnIndicatorPositionChangedListener(traveledLineListener)
        clearTripPanel()
    }

    /** Tempo restante em destaque; distância e horário de chegada na linha de baixo. */
    private fun renderTripProgress(progress: RouteProgress) {
        val value = tripProgressApi.getTripProgress(progress)
        val formatter = value.formatter
        binding.tripTimeRemaining.text = formatter.getTimeRemaining(value.totalTimeRemaining).toString()
        binding.tripDetails.text = getString(
            R.string.trip_details,
            formatter.getDistanceRemaining(value.distanceRemaining).toString(),
            formatter.getEstimatedTimeToArrival(value.estimatedTimeToArrival).toString(),
        )
    }

    private fun clearTripPanel() {
        binding.tripTimeRemaining.text = "--"
        binding.tripDetails.text = ""
    }

    /**
     * Fim da viagem por chegada: encerra a navegação (rota, sessão de simulação, tela acesa),
     * limpa o destino do painel de busca e mostra uma única mensagem curta.
     * Não toca em Favoritos, base de feiras nem configurações.
     */
    private fun finishTripAtArrival() {
        stopNavigation(reason = "arrival")
        clearTripPanel()
        binding.maneuverView.visibility = View.INVISIBLE
        if (::plannerPanel.isInitialized) plannerPanel.resetForNewTrip()
        arrivalToast?.cancel()
        arrivalToast = Toast.makeText(this, R.string.arrived, Toast.LENGTH_LONG).also { it.show() }
        diagnostics.event("trip_finished", mapOf("reason" to "arrival"))
    }

    // ---------------------------------------------------------------- estados de tela

    private fun render(state: UiState) {
        uiState = state
        val navigating = state == UiState.NAVIGATING
        binding.plannerPanel.visibility = if (navigating) View.GONE else View.VISIBLE
        binding.searchCard.visibility = if (state == UiState.IDLE) View.VISIBLE else View.GONE
        binding.previewCard.visibility = if (state == UiState.PLANNING || state == UiState.PREVIEW) View.VISIBLE else View.GONE
        binding.previewLoading.visibility = if (state == UiState.PLANNING) View.VISIBLE else View.GONE
        binding.previewContent.visibility = if (state == UiState.PREVIEW) View.VISIBLE else View.GONE
        if (navigating && ::plannerPanel.isInitialized) plannerPanel.hideKeyboard()
        binding.tripProgressCard.visibility = if (navigating) View.VISIBLE else View.INVISIBLE
        binding.soundButton.visibility = if (navigating) View.VISIBLE else View.INVISIBLE
        binding.routeOverview.visibility = if (navigating) View.VISIBLE else View.INVISIBLE
        binding.diagnosticsButton.visibility = if (navigating) View.GONE else View.VISIBLE
        if (!navigating) {
            binding.maneuverView.visibility = View.INVISIBLE
            binding.recenter.visibility = View.INVISIBLE
        }
        when (state) {
            // Carregamento e dicas agora aparecem no painel; avisos (tag "warning") continuam no topo.
            UiState.PLANNING -> hideBanner() // nova tentativa: avisos antigos deixam de valer
            UiState.IDLE -> if (binding.statusBanner.tag != "warning") hideBanner()
            UiState.PREVIEW -> hideBanner()
            UiState.NAVIGATING -> hideBanner()
        }
    }

    private fun showBanner(text: String, warning: Boolean) {
        binding.statusBanner.text = text
        binding.statusBanner.tag = if (warning) "warning" else "info"
        binding.statusBanner.setBackgroundColor(
            ContextCompat.getColor(this, if (warning) R.color.banner_warning else R.color.banner_info),
        )
        binding.statusBanner.visibility = View.VISIBLE
    }

    private fun hideBanner() {
        binding.statusBanner.tag = null
        binding.statusBanner.visibility = View.GONE
    }

    private companion object {
        /** Espera máxima por uma posição nova ao voltar do Google Maps. */
        const val FRESH_GPS_TIMEOUT_MS = 20_000L
        /** Espera máxima para o monitor entrar em primeiro plano antes de abrir o Google Maps. */
        const val MONITOR_START_TIMEOUT_MS = 3_000L
        /** Duração do aviso "Você escolheu Google Maps". */
        const val HANDOFF_NOTICE_MS = 2_000L
        const val DEV_ALL_FAIRS_TEST = "all_fairs_test"
        const val FAIRS_SOURCE = "rota-livre-fairs"
        const val FAIRS_LAYER = "rota-livre-fairs-layer"

        /**
         * Correções da camada de inteligência geográfica ativadas nesta build (chave: código oficial,
         * ou endereço + dia). E1: nenhuma. Ativar exige aprovação (etapa E3).
         */
        val GEO_ACTIVATION: Set<String> = emptySet()
    }
}
