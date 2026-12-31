package br.com.rotalivre.navigation

import br.com.rotalivre.diagnostics.DiagnosticsLog
import br.com.rotalivre.engine.AccessClass
import br.com.rotalivre.engine.CandidateDiagnostic
import br.com.rotalivre.engine.CandidateLog
import br.com.rotalivre.engine.CandidateObserver
import br.com.rotalivre.engine.Fair
import br.com.rotalivre.engine.LatLng
import br.com.rotalivre.engine.RouteAudit
import com.mapbox.navigation.base.utils.DecodeUtils.completeGeometryToPoints
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import kotlin.math.roundToInt

/**
 * Envoltório SOMENTE de diagnóstico em volta da autoridade real (convencional ou motor de feiras).
 *
 * - Devolve exatamente a mesma decisão, no mesmo instante: a auditoria não atrasa o plano nem o recálculo.
 * - Não pede rotas, não altera geometrias, tolerâncias nem regras.
 * - A análise roda em segundo plano (Dispatchers.Default), depois de a decisão já ter sido devolvida.
 * - Qualquer erro aqui é registrado e descartado: o diagnóstico nunca interrompe a navegação.
 * - As coordenadas só vão para o arquivo de diagnóstico local ([DiagnosticsLog]); nada vai para o Logcat
 *   nem para a rede. O arquivo só sai do aparelho se a pessoa usar o botão de compartilhar.
 */
class AuditingAuthority(
    private val inner: RouteAuthority,
    private val activeFairs: () -> List<Fair>,
    private val log: DiagnosticsLog,
    /** Comparação observacional por trecho. Roda aqui, em segundo plano, depois da decisão. */
    private val observer: CandidateObserver? = null,
) : RouteAuthority {

    override val name: String get() = inner.name

    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> safeError(e) },
    )

    override suspend fun authorize(origin: LatLng, destination: LatLng, originBearing: Double?): AuthorityDecision {
        val decision = inner.authorize(origin, destination, originBearing)
        try {
            // Fotografia das feiras ativas no momento da decisão (filtro leve da lista já carregada).
            val active = activeFairs()
            scope.launch { record(origin, destination, originBearing, decision, active) }
        } catch (e: Throwable) {
            safeError(e)
        }
        return decision
    }

    private fun record(origin: LatLng, destination: LatLng, bearing: Double?, decision: AuthorityDecision, active: List<Fair>) {
        val fields = linkedMapOf<String, Any?>(
            "authority" to inner.name,
            "decision" to decision.javaClass.simpleName,
            "origin_lat" to origin.lat, "origin_lng" to origin.lng,
            "dest_lat" to destination.lat, "dest_lng" to destination.lng,
            "bearing" to bearing,
            "active_fairs" to active.size,
            "origin_zone" to zoneText(origin, active),
            "dest_zone" to zoneText(destination, active),
        )
        when (decision) {
            is AuthorityDecision.Approved -> {
                val path = decision.route.directionsRoute.completeGeometryToPoints().map { LatLng(it.latitude(), it.longitude()) }
                val audit = RouteAudit.audit(path, active, origin, destination)
                fields["access"] = RouteAudit.classifyApproved(audit).name
                fields["route_id"] = decision.route.id
                fields["route_points"] = path.size
                fields["route_m"] = decision.route.directionsRoute.distance().roundToInt()
                fields["unsafe_ids"] = audit.unsafeFairIds.joinToString(",")
                fields["fairs"] = JSONArray(
                    audit.nearby.map {
                        "${it.fair.id} ${it.fair.address} min=${it.minDistanceMeters.roundToInt()}m " +
                            "orig=${it.originDistanceMeters.roundToInt()}m dest=${it.destinationDistanceMeters.roundToInt()}m " +
                            "passagem=${it.passage.name} tolerancia=${it.toleranceUsed}"
                    },
                )
            }
            is AuthorityDecision.NoValidRoute -> {
                fields["access"] = RouteAudit.classifyNoRoute(destination, active).name
                fields["message"] = decision.message
                fields["blocking"] = JSONArray(decision.details)
            }
            is AuthorityDecision.ProviderFailed -> {
                fields["access"] = AccessClass.PROVIDER_FAILED.name
                fields["reason"] = decision.reason
            }
        }
        // Diagnóstico individual das candidatas (P0) e comparação observacional por trecho (P1).
        val observe = observer?.let { obs ->
            { d: CandidateDiagnostic -> obs.observe(d.geometry, origin, destination, active, d.rejections) }
        }
        fields["candidates"] = JSONArray(CandidateLog.lines(decision.attempts, decision is AuthorityDecision.Approved, observe))
        log.event("route_audit", fields)
    }

    private fun zoneText(point: LatLng, active: List<Fair>): String =
        RouteAudit.fairsContaining(point, active).joinToString(",") { "${it.fair.id}@${it.distanceMeters.roundToInt()}m" }

    private fun safeError(e: Throwable) {
        try {
            log.event("route_audit_error", mapOf("error" to (e.message ?: e.javaClass.simpleName)))
        } catch (_: Throwable) {
        }
    }
}
