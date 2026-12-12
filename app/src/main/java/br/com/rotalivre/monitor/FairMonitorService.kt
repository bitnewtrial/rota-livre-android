package br.com.rotalivre.monitor

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import br.com.rotalivre.MainActivity
import br.com.rotalivre.R
import br.com.rotalivre.data.FairRepository
import br.com.rotalivre.diagnostics.DiagnosticsLog
import br.com.rotalivre.engine.Fair
import br.com.rotalivre.engine.FairCalendar
import br.com.rotalivre.engine.LatLng
import java.util.Calendar
import java.util.Locale

/**
 * Monitor de feiras enquanto o Google Maps navega (experimental, branch poc-google-maps).
 *
 * - Serviço em primeiro plano do tipo "location", iniciado com o app visível: usa a permissão de
 *   localização "durante o uso" e continua com a tela bloqueada ou com o Google Maps na frente.
 * - Usa o LocationManager do Android (GPS), não a sessão da Mapbox: não abre viagem Mapbox.
 * - Alertas curtos só com dados próprios (base de feiras do Rota Livre). Nunca afirma que a feira
 *   está na rota do Google: diz "à frente".
 * - Áudio: pede foco transitório "com redução de volume" (o Google Maps abaixa, não para). Não há
 *   como saber se o Google está falando; o alerta pode se sobrepor a uma instrução dele.
 * - Encerra sozinho: chegada ao destino, limite de [MAX_DURATION_MS], permissão retirada ou
 *   "Encerrar" na notificação. START_NOT_STICKY: se o sistema matar o processo, não reinicia.
 */
class FairMonitorService : Service() {

    private lateinit var store: HandoffStore
    private lateinit var diagnostics: DiagnosticsLog
    private lateinit var locationManager: LocationManager
    private lateinit var audioManager: AudioManager
    private val handler = Handler(Looper.getMainLooper())

    private var handoff: HandoffStore.Handoff? = null
    private var monitor: FairProximityMonitor? = null
    private var allFairs: List<Fair> = emptyList()
    private var activeFairs: List<Fair> = emptyList()
    private var listening = false
    private var fixCount = 0

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var focusRequest: AudioFocusRequest? = null

    private val locationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) = onFix(location)
        override fun onProviderDisabled(provider: String) {
            diagnostics.event("monitor_gps_disabled", emptyMap())
            updateOngoing(getString(R.string.monitor_gps_off))
        }
        override fun onProviderEnabled(provider: String) = Unit
        @Deprecated("Exigido em API < 29")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    }

    private val refreshFairs = object : Runnable {
        override fun run() {
            activeFairs = computeActiveFairs()
            handler.postDelayed(this, FAIRS_REFRESH_MS)
        }
    }

    private val maxDuration = Runnable { stopMonitor("max_duration", getString(R.string.monitor_ended_timeout)) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        store = HandoffStore(this)
        diagnostics = DiagnosticsLog(this)
        diagnostics.startSession("monitor")
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        createChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopMonitor("user_stop", null)
                return START_NOT_STICKY
            }
            ACTION_IGNORE -> {
                val id = intent.getStringExtra(EXTRA_FAIR_ID)
                if (id != null) {
                    monitor?.ignoreFair(id)
                    NotificationManagerCompat.from(this).cancel(ALERT_NOTIFICATION_ID)
                    diagnostics.event("monitor_ignore", mapOf("fair" to id))
                }
                return START_NOT_STICKY
            }
        }
        // ACTION_START: startForeground primeiro (o Android exige logo após startForegroundService),
        // depois confere viagem salva e permissão; sem elas, encerra.
        if (!goForeground()) {
            stopSelfSafely()
            return START_NOT_STICKY
        }
        val saved = store.load()
        if (saved == null || !hasLocationPermission()) {
            diagnostics.event("monitor_not_started", mapOf("saved" to (saved != null), "permission" to hasLocationPermission()))
            stopSelfSafely()
            return START_NOT_STICKY
        }
        if (!listening) begin(saved)
        return START_NOT_STICKY
    }

    private fun goForeground(): Boolean = try {
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
        ServiceCompat.startForeground(this, ONGOING_NOTIFICATION_ID, ongoingNotification(getString(R.string.monitor_ongoing_text)), type)
        true
    } catch (e: Exception) {
        // Android 12+: recusa iniciar em segundo plano; Android 14+: exige permissão de localização concedida.
        diagnostics.event("monitor_foreground_refused", mapOf("error" to (e.javaClass.simpleName + ": " + e.message)))
        false
    }

    @SuppressLint("MissingPermission") // verificada em onStartCommand
    private fun begin(saved: HandoffStore.Handoff) {
        handoff = saved
        allFairs = FairRepository.load(this)
        activeFairs = computeActiveFairs()
        monitor = FairProximityMonitor(probableRoute = saved.probableRoute)
        running = true
        listening = true
        locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, GPS_INTERVAL_MS, 0f, locationListener, Looper.getMainLooper())
        handler.postDelayed(refreshFairs, FAIRS_REFRESH_MS)
        // Notificação inicial com a confirmação da escolha (o aviso da tela some na troca de app).
        // Depois de [CHOICE_NOTICE_MS], volta ao texto normal do monitor.
        val choice = getString(R.string.monitor_choice_text) +
            if (saved.allFairsTest) " " + getString(R.string.google_notice_test_mode) else ""
        updateOngoing(choice, getString(R.string.monitor_choice_title))
        handler.postDelayed({ updateOngoing(getString(R.string.monitor_ongoing_text)) }, CHOICE_NOTICE_MS)
        val elapsed = System.currentTimeMillis() - saved.startedAtMillis
        handler.postDelayed(maxDuration, (MAX_DURATION_MS - elapsed).coerceAtLeast(60_000L))
        tts = TextToSpeech(this) { status ->
            ttsReady = status == TextToSpeech.SUCCESS &&
                (tts?.setLanguage(Locale.forLanguageTag("pt-BR")) ?: TextToSpeech.LANG_NOT_SUPPORTED) >= TextToSpeech.LANG_AVAILABLE
            tts?.setAudioAttributes(navigationAudioAttributes())
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) = abandonFocus()
                @Deprecated("Exigido pela API")
                override fun onError(utteranceId: String?) = abandonFocus()
            })
            diagnostics.event("monitor_tts", mapOf("ready" to ttsReady))
        }
        diagnostics.event(
            "monitor_start",
            mapOf(
                "dest_lat" to saved.destination.lat, "dest_lng" to saved.destination.lng,
                "active_fairs" to activeFairs.size, "probable_route_points" to saved.probableRoute.size,
                "all_fairs_test" to saved.allFairsTest,
            ),
        )
    }

    private fun computeActiveFairs(): List<Fair> {
        val saved = handoff ?: return emptyList()
        if (saved.allFairsTest) return allFairs.filter { it.location != null }
        val now = Calendar.getInstance()
        return FairCalendar.activeFairs(allFairs, FairCalendar.weekdayOf(now), FairCalendar.minutesOf(now))
    }

    private fun onFix(location: Location) {
        val m = monitor ?: return
        val saved = handoff ?: return
        if (!hasLocationPermission()) {
            stopMonitor("permission_revoked", null)
            return
        }
        val fix = GpsFix(
            location = LatLng(location.latitude, location.longitude),
            timeMillis = location.time,
            accuracyMeters = if (location.hasAccuracy()) location.accuracy.toDouble() else null,
            speedMps = if (location.hasSpeed()) location.speed.toDouble() else null,
            bearingDegrees = if (location.hasBearing()) location.bearing.toDouble() else null,
        )
        if (FairProximityMonitor.isArrived(fix, saved.destination)) {
            stopMonitor("arrived", getString(R.string.monitor_ended_arrived))
            return
        }
        val update = m.update(fix, activeFairs)
        fixCount++
        if (fixCount % 30 == 0) {
            diagnostics.event("monitor_fix", mapOf("lat" to fix.location.lat, "lng" to fix.location.lng, "acc" to fix.accuracyMeters, "speed" to fix.speedMps, "quality" to update.quality.name))
        }
        update.alerts.firstOrNull()?.let { alert(it) }
    }

    private fun alert(alert: FairAlert) {
        diagnostics.event(
            "monitor_alert",
            mapOf(
                "fair" to alert.fair.id, "address" to alert.fair.address, "level" to alert.level.name,
                "to_zone_m" to alert.distanceToZoneMeters.toInt(), "eta_s" to alert.etaSeconds.toInt(),
                "on_probable_route" to alert.onProbableRoute,
            ),
        )
        showAlertNotification(alert)
        speak(FairAlertText.speech(alert))
    }

    @SuppressLint("MissingPermission") // POST_NOTIFICATIONS verificada em canNotify()
    private fun showAlertNotification(alert: FairAlert) {
        if (!canNotify()) return
        val ignore = PendingIntent.getService(
            this, alert.fair.id.hashCode(),
            Intent(this, FairMonitorService::class.java).setAction(ACTION_IGNORE).putExtra(EXTRA_FAIR_ID, alert.fair.id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_notification_monitor)
            .setContentTitle(FairAlertText.title(alert))
            .setContentText(FairAlertText.body(alert))
            .setStyle(NotificationCompat.BigTextStyle().bigText(FairAlertText.body(alert)))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setAutoCancel(true)
            .setTimeoutAfter(ALERT_TIMEOUT_MS)
            .setContentIntent(openAppIntent(this, showDetour = true))
            .addAction(0, getString(R.string.monitor_action_detour), openAppIntent(this, showDetour = true))
            .addAction(0, getString(R.string.monitor_action_ignore), ignore)
            .build()
        NotificationManagerCompat.from(this).notify(ALERT_NOTIFICATION_ID, notification)
    }

    private fun speak(text: String) {
        val engine = tts ?: return
        if (!ttsReady) return
        requestFocus()
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "alerta-${System.currentTimeMillis()}")
    }

    private fun navigationAudioAttributes(): AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private fun requestFocus() {
        if (Build.VERSION.SDK_INT >= 26) {
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(navigationAudioAttributes())
                .build()
            focusRequest = request
            audioManager.requestAudioFocus(request)
        }
    }

    private fun abandonFocus() {
        focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        focusRequest = null
    }

    private fun ongoingNotification(text: String, title: String = getString(R.string.monitor_ongoing_title)): Notification {
        val stop = PendingIntent.getService(
            this, 1, Intent(this, FairMonitorService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ONGOING)
            .setSmallIcon(R.drawable.ic_notification_monitor)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openAppIntent(this, showDetour = false))
            .addAction(0, getString(R.string.monitor_action_open), openAppIntent(this, showDetour = true))
            .addAction(0, getString(R.string.monitor_action_stop), stop)
            .build()
    }

    @SuppressLint("MissingPermission") // POST_NOTIFICATIONS verificada em canNotify()
    private fun updateOngoing(text: String, title: String = getString(R.string.monitor_ongoing_title)) {
        if (!canNotify()) return
        NotificationManagerCompat.from(this).notify(ONGOING_NOTIFICATION_ID, ongoingNotification(text, title))
    }

    /**
     * Encerra o monitor. O destino continua salvo até o usuário voltar ao Rota Livre
     * (lá ele escolhe ver o desvio ou concluir), para não perder o estado.
     */
    @SuppressLint("MissingPermission") // POST_NOTIFICATIONS verificada em canNotify()
    private fun stopMonitor(reason: String, finalMessage: String?) {
        diagnostics.event("monitor_stop", mapOf("reason" to reason, "fixes" to fixCount))
        if (listening) locationManager.removeUpdates(locationListener)
        listening = false
        running = false
        handler.removeCallbacksAndMessages(null)
        if (finalMessage != null && canNotify()) {
            val done = NotificationCompat.Builder(this, CHANNEL_ONGOING)
                .setSmallIcon(R.drawable.ic_notification_monitor)
                .setContentTitle(getString(R.string.monitor_ongoing_title))
                .setContentText(finalMessage)
                .setAutoCancel(true)
                .setTimeoutAfter(10 * 60_000L)
                .setContentIntent(openAppIntent(this, showDetour = false))
                .build()
            NotificationManagerCompat.from(this).notify(ENDED_NOTIFICATION_ID, done)
        }
        stopSelfSafely()
    }

    private fun stopSelfSafely() {
        running = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (listening) locationManager.removeUpdates(locationListener)
        listening = false
        running = false
        handler.removeCallbacksAndMessages(null)
        abandonFocus()
        tts?.stop()
        tts?.shutdown()
        tts = null
        diagnostics.close()
        super.onDestroy()
    }

    private fun hasLocationPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun canNotify() = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    companion object {
        const val ACTION_START = "br.com.rotalivre.monitor.START"
        const val ACTION_STOP = "br.com.rotalivre.monitor.STOP"
        const val ACTION_IGNORE = "br.com.rotalivre.monitor.IGNORE"
        const val EXTRA_FAIR_ID = "fair_id"

        /** Extra do Intent que abre a MainActivity a partir da notificação. */
        const val EXTRA_SHOW_DETOUR = "br.com.rotalivre.SHOW_DETOUR"
        const val EXTRA_FROM_MONITOR = "br.com.rotalivre.FROM_MONITOR"

        private const val CHANNEL_ONGOING = "monitor_feira"
        private const val CHANNEL_ALERTS = "alertas_feira"
        private const val ONGOING_NOTIFICATION_ID = 4101
        private const val ALERT_NOTIFICATION_ID = 4102
        private const val ENDED_NOTIFICATION_ID = 4103

        private const val GPS_INTERVAL_MS = 1_000L
        private const val FAIRS_REFRESH_MS = 5 * 60_000L
        private const val ALERT_TIMEOUT_MS = 90_000L
        private const val CHOICE_NOTICE_MS = 60_000L
        const val MAX_DURATION_MS = 3 * 60 * 60_000L

        /** Serviço ativo neste processo (o estado salvo pode existir com o serviço já encerrado). */
        @Volatile
        var running: Boolean = false
            private set

        /** Deve ser chamado com o app visível (exigência do Android 12+ para serviço de localização). */
        fun start(context: Context) {
            val intent = Intent(context, FairMonitorService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            if (!running) return
            context.startService(Intent(context, FairMonitorService::class.java).setAction(ACTION_STOP))
        }

        fun openAppIntent(context: Context, showDetour: Boolean): PendingIntent {
            val intent = Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(EXTRA_FROM_MONITOR, true)
                .putExtra(EXTRA_SHOW_DETOUR, showDetour)
            return PendingIntent.getActivity(
                context, if (showDetour) 11 else 10, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        fun createChannels(context: Context) {
            if (Build.VERSION.SDK_INT < 26) return
            val manager = context.getSystemService(NotificationManager::class.java)
            val ongoing = NotificationChannel(CHANNEL_ONGOING, context.getString(R.string.monitor_channel_ongoing), NotificationManager.IMPORTANCE_LOW)
                .apply { setShowBadge(false) }
            // O som vem do TTS (com redução de volume do Google Maps); a notificação só vibra e aparece.
            val alerts = NotificationChannel(CHANNEL_ALERTS, context.getString(R.string.monitor_channel_alerts), NotificationManager.IMPORTANCE_HIGH)
                .apply {
                    setSound(null, null)
                    enableVibration(true)
                }
            manager.createNotificationChannel(ongoing)
            manager.createNotificationChannel(alerts)
        }
    }
}
