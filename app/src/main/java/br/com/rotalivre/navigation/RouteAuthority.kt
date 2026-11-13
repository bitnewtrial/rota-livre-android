package br.com.rotalivre.navigation

import br.com.rotalivre.engine.Fair
import br.com.rotalivre.engine.FairRules
import br.com.rotalivre.engine.LatLng
import br.com.rotalivre.engine.PlanAttempt
import br.com.rotalivre.engine.PlanResult
import br.com.rotalivre.engine.RoutePlanner
import br.com.rotalivre.engine.RouteRequest
import com.mapbox.navigation.base.route.NavigationRoute

/**
 * Autoridade sobre as rotas.
 *
 * A camada de navegação (MainActivity + Mapbox) nunca entrega ao SDK uma rota que não tenha
 * passado por aqui: no planejamento inicial e em todo recálculo. Trocar a navegação convencional
 * pelo motor Rota Livre é trocar a implementação desta interface, sem mexer na navegação.
 *
 * MAPS CALCULA. ROTA LIVRE COMANDA. MAPS RESPONDE. ROTA LIVRE AUTORIZA.
 */
interface RouteAuthority {
    /** Nome curto para diagnóstico. */
    val name: String

    suspend fun authorize(origin: LatLng, destination: LatLng, originBearing: Double?): AuthorityDecision
}

sealed class AuthorityDecision {
    abstract val attempts: List<PlanAttempt>

    data class Approved(
        val route: NavigationRoute,
        /** Texto curto para a prévia, ex.: "Rota validada contra 205 feiras ativas". */
        val summary: String,
        override val attempts: List<PlanAttempt>,
    ) : AuthorityDecision()

    /** O provedor respondeu, mas nenhuma rota foi autorizada. */
    data class NoValidRoute(
        val message: String,
        val details: List<String>,
        override val attempts: List<PlanAttempt>,
    ) : AuthorityDecision()

    /** Falha de rede, timeout ou erro do provedor. */
    data class ProviderFailed(
        val reason: String,
        override val attempts: List<PlanAttempt>,
    ) : AuthorityDecision()
}

/**
 * Marco A/B: navegação convencional. Uma rota da Mapbox, a mais rápida, sem restrições.
 * Mesmo assim passa pelo mesmo fluxo controlado (o SDK não recalcula sozinho).
 */
class ConventionalAuthority(private val provider: MapboxRouteProvider) : RouteAuthority {
    override val name = "convencional"

    override suspend fun authorize(origin: LatLng, destination: LatLng, originBearing: Double?): AuthorityDecision {
        val t0 = System.currentTimeMillis()
        val candidates = try {
            provider.fetch(RouteRequest(origin, destination, originBearing, exclusions = emptyList()))
        } catch (e: Exception) {
            val reason = e.message ?: e.javaClass.simpleName
            return AuthorityDecision.ProviderFailed(reason, listOf(attempt(0, reason, System.currentTimeMillis() - t0)))
        }
        val attempts = listOf(attempt(candidates.size, null, System.currentTimeMillis() - t0))
        val best = candidates.minByOrNull { it.durationSeconds }
            ?: return AuthorityDecision.NoValidRoute("Nenhum caminho encontrado até esse destino.", emptyList(), attempts)
        val route = provider.routeFor(best.key)
            ?: return AuthorityDecision.ProviderFailed("Rota indisponível", attempts)
        return AuthorityDecision.Approved(route, "Navegação convencional (motor de feiras desligado).", attempts)
    }

    private fun attempt(candidates: Int, error: String?, ms: Long) =
        PlanAttempt(1, "conventional", 0, 0, candidates, emptyList(), error, ms)
}

/**
 * Marco D: motor Rota Livre. Delegação direta ao [RoutePlanner] já testado, sem alterar suas regras.
 */
class FairEngineAuthority(
    private val provider: MapboxRouteProvider,
    private val activeFairs: () -> List<Fair>,
) : RouteAuthority {
    override val name = "motor-feiras"
    private val planner = RoutePlanner(provider)

    override suspend fun authorize(origin: LatLng, destination: LatLng, originBearing: Double?): AuthorityDecision {
        val active = activeFairs()
        return when (val result = planner.plan(origin, destination, originBearing, active)) {
            is PlanResult.Success -> {
                val route = provider.routeFor(result.route.key)
                    ?: return AuthorityDecision.ProviderFailed("Rota indisponível", result.attempts)
                val nearby = FairRules.interferences(result.route.geometry, active, radius = 400.0).size
                val summary = "Rota validada contra ${active.size} feiras ativas hoje. " +
                    if (nearby > 0) "Passa perto de $nearby feira(s), sem entrar no bloqueio." else "Nenhuma feira ativa no caminho."
                AuthorityDecision.Approved(route, summary, result.attempts)
            }
            is PlanResult.NoSafeRoute -> AuthorityDecision.NoValidRoute(
                "Não há rota conhecida que evite as feiras ativas.",
                result.blockingFairs.map { "${it.name} (${it.address})" },
                result.attempts,
            )
            is PlanResult.Failed -> AuthorityDecision.ProviderFailed(result.reason, result.attempts)
        }
    }
}
