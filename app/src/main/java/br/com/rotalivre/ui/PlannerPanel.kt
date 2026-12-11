package br.com.rotalivre.ui

import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import br.com.rotalivre.R
import br.com.rotalivre.data.GeocodingClient
import br.com.rotalivre.data.FavoritesStore
import br.com.rotalivre.data.Place
import br.com.rotalivre.data.PlaceSearchLogic
import br.com.rotalivre.data.PoiDestination
import br.com.rotalivre.data.SearchBoxClient
import br.com.rotalivre.data.SearchItem
import br.com.rotalivre.databinding.ActivityMainBinding
import br.com.rotalivre.engine.LatLng
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Painel de busca e planejamento (ORIGEM, DESTINO, sugestões, Favoritos, "Calcular rota livre").
 *
 * Só cuida da interface. A busca usa o [GeocodingClient] existente (ruas e endereços) e, quando
 * disponível, a [SearchBoxClient] (estabelecimentos por nome); o cálculo é entregue à
 * MainActivity por [onCalculate], que segue o fluxo de autorização de rota já testado.
 * Nada aqui toca em câmera, GPS, navegação, recálculo ou motor de feiras.
 */
class PlannerPanel(
    private val activity: AppCompatActivity,
    private val binding: ActivityMainBinding,
    private val geocoding: GeocodingClient,
    private val favorites: FavoritesStore,
    /** Última posição conhecida, usada só para priorizar sugestões próximas. */
    private val nearLocation: () -> LatLng?,
    private val log: (String, Map<String, Any?>) -> Unit,
    /** Busca de estabelecimentos (Search Box). Nulo = só a busca de endereços, como antes. */
    private val searchBox: SearchBoxClient? = null,
    /** [origin] nulo = Minha localização (GPS). */
    private val onCalculate: (origin: Place?, destination: Place) -> Unit,
) {
    private enum class Field { ORIGIN, DESTINATION }

    /** Origem: GPS ("Minha localização"), endereço escolhido ([originPlace]) ou digitação pendente. */
    private var originIsGps = true
    private var originPlace: Place? = null
    private var destinationPlace: Place? = null
    private var activeField = Field.DESTINATION

    /** Cada consulta recebe um número; só a mais recente pode preencher as sugestões. */
    private var searchGeneration = 0
    private var searchJob: Job? = null

    /** Evita que textos escritos pelo próprio app disparem nova busca. */
    private var updatingText = false

    /** A lista de Favoritos está aberta no lugar das sugestões. */
    private var showingFavorites = false

    val originIsCurrentLocation: Boolean get() = originIsGps

    fun setup() {
        applyBottomInsets()
        setOriginToCurrentLocation()
        binding.originInput.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                activeField = Field.ORIGIN
                // Ao tocar no campo com "Minha localização", libera para digitar outro endereço.
                if (originIsGps) setText(binding.originInput, "")
            } else if (originPlace == null && binding.originInput.text.isNullOrBlank()) {
                // Saiu do campo sem digitar nada: volta para Minha localização.
                setOriginToCurrentLocation()
            }
        }
        binding.destinationInput.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) activeField = Field.DESTINATION
        }
        binding.originInput.addTextChangedListener(watcherFor(Field.ORIGIN))
        binding.destinationInput.addTextChangedListener(watcherFor(Field.DESTINATION))
        binding.destinationInput.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || event?.keyCode == KeyEvent.KEYCODE_ENTER) {
                searchNow(Field.DESTINATION); true
            } else false
        }
        binding.originLocateButton.setOnClickListener {
            setOriginToCurrentLocation()
            binding.originInput.clearFocus()
            clearSuggestions()
            log("planner_origin_gps", emptyMap())
        }
        binding.destinationClearButton.setOnClickListener {
            destinationPlace = null
            setText(binding.destinationInput, "")
            clearSuggestions()
            updateControls()
            binding.destinationInput.requestFocus()
        }
        binding.favoritesChip.setOnClickListener { toggleFavorites() }
        binding.calculateButton.setOnClickListener {
            val destination = destinationPlace ?: return@setOnClickListener
            if (!originIsGps && originPlace == null) return@setOnClickListener
            hideKeyboard()
            clearSuggestions()
            onCalculate(if (originIsGps) null else originPlace, destination)
        }
        updateControls()
    }

    /**
     * O painel fica na base da tela. Com a tela de ponta a ponta (padrão do Android 15+ para este
     * targetSdk), o sistema não empurra mais o conteúdo: o painel sobe sozinho acima do teclado e
     * da barra de navegação. Só o padding do painel muda; mapa e câmera não são tocados.
     */
    private fun applyBottomInsets() {
        val panel = binding.plannerPanel
        val basePadding = panel.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(panel) { view, insets ->
            val bottom = insets.getInsets(WindowInsetsCompat.Type.ime() or WindowInsetsCompat.Type.navigationBars()).bottom
            view.updatePadding(bottom = basePadding + bottom)
            insets
        }
        ViewCompat.requestApplyInsets(panel)
    }

    /**
     * Depois da chegada: painel limpo para uma nova viagem. Destino em branco, origem de volta para
     * Minha localização, sem sugestões nem buscas pendentes. Favoritos não são tocados.
     */
    fun resetForNewTrip() {
        searchGeneration++
        searchJob?.cancel()
        searchBox?.endSession()
        destinationPlace = null
        activeField = Field.DESTINATION
        setText(binding.destinationInput, "")
        setOriginToCurrentLocation()
        clearSuggestions()
        hideKeyboard()
        log("planner_reset", mapOf("reason" to "arrival"))
    }

    /** Destino escolhido fora do painel (toque longo no mapa): preenche e calcula, como o botão. */
    fun setDestinationFromMap(place: Place) {
        selectPlace(Field.DESTINATION, place)
        if (binding.calculateButton.isEnabled) binding.calculateButton.performClick()
    }

    fun hideKeyboard() {
        val imm = activity.getSystemService(AppCompatActivity.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(binding.plannerPanel.windowToken, 0)
        binding.originInput.clearFocus()
        binding.destinationInput.clearFocus()
    }

    // ------------------------------------------------------------ busca com sugestões

    private fun watcherFor(field: Field) = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: Editable?) {
            if (updatingText) return
            // Texto editado: a seleção anterior deixa de valer.
            when (field) {
                Field.ORIGIN -> {
                    originIsGps = false
                    originPlace = null
                }
                Field.DESTINATION -> destinationPlace = null
            }
            activeField = field
            updateControls()
            scheduleSearch(field, s?.toString().orEmpty().trim())
        }
    }

    private fun scheduleSearch(field: Field, query: String) {
        val gen = ++searchGeneration
        searchJob?.cancel()
        if (query.length < MIN_QUERY) {
            if (query.isEmpty()) clearSuggestions() else showStatus(activity.getString(R.string.planner_type_more), loading = false)
            return
        }
        searchJob = activity.lifecycleScope.launch {
            delay(DEBOUNCE_MS)
            runSearch(field, query, gen)
        }
    }

    private fun searchNow(field: Field) {
        val input = if (field == Field.ORIGIN) binding.originInput else binding.destinationInput
        val query = input.text.toString().trim()
        if (query.length < MIN_QUERY) return
        val gen = ++searchGeneration
        searchJob?.cancel()
        searchJob = activity.lifecycleScope.launch { runSearch(field, query, gen) }
    }

    private suspend fun runSearch(field: Field, query: String, gen: Int) {
        showStatus(activity.getString(R.string.planner_searching), loading = true)
        val near = nearLocation()
        // As duas fontes em paralelo; a falha de uma não derruba a outra (a de endereços é a reserva).
        val (pois, addresses) = coroutineScope {
            val poiCall = async { attempt { searchBox?.suggest(query, near) ?: emptyList() } }
            val addressCall = async { attempt { geocoding.search(query, near).map { SearchItem.Address(it) } } }
            poiCall.await() to addressCall.await()
        }
        // Resposta atrasada de uma digitação anterior: descartar.
        if (gen != searchGeneration) return
        pois.exceptionOrNull()?.let { log("search_error", mapOf("source" to "searchbox", "msg" to it.message)) }
        addresses.exceptionOrNull()?.let { log("search_error", mapOf("source" to "geocoding", "msg" to it.message)) }
        if (pois.isFailure && addresses.isFailure) {
            hideSuggestionList()
            showStatus(activity.getString(R.string.planner_search_failed), loading = false)
            return
        }
        val poiList = pois.getOrDefault(emptyList())
        val addressList = addresses.getOrDefault(emptyList())
        val results = PlaceSearchLogic.merge(query, poiList, addressList)
        log(
            "search_results",
            mapOf("pois" to poiList.size, "addresses" to addressList.size, "address_first" to PlaceSearchLogic.looksLikeAddress(query)),
        )
        if (results.isEmpty()) {
            hideSuggestionList()
            showStatus(activity.getString(R.string.planner_no_results), loading = false)
        } else {
            hideStatus()
            showSuggestions(field, results)
        }
    }

    /** Executa uma busca sem engolir cancelamento (nova digitação). */
    private suspend fun <T> attempt(block: suspend () -> List<T>): Result<List<T>> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    private fun showSuggestions(field: Field, items: List<SearchItem>) {
        val list = binding.suggestionsList
        list.removeAllViews()
        val inflater = LayoutInflater.from(activity)
        items.forEach { item ->
            val row = inflater.inflate(R.layout.item_planner_suggestion, list, false)
            row.findViewById<TextView>(R.id.suggestionName).text = item.name
            val detail = row.findViewById<TextView>(R.id.suggestionDetail)
            detail.text = item.detail
            detail.visibility = if (item.detail.isBlank()) View.GONE else View.VISIBLE
            row.findViewById<View>(R.id.suggestionBody).setOnClickListener {
                when (item) {
                    is SearchItem.Address -> selectPlace(field, item.place)
                    is SearchItem.Poi -> choosePoi(field, item)
                }
            }
            row.findViewById<ImageButton>(R.id.suggestionAction).apply {
                setImageResource(R.drawable.ic_planner_star_add)
                contentDescription = activity.getString(R.string.planner_add_favorite)
                setOnClickListener {
                    when (item) {
                        is SearchItem.Address -> addFavorite(item.place)
                        // Termos da Mapbox: dados da Search Box são de uso temporário; não vão para os Favoritos.
                        is SearchItem.Poi -> {
                            log("planner_favorite_blocked", mapOf("source" to "searchbox"))
                            Toast.makeText(activity, R.string.planner_poi_not_storable, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            list.addView(row)
        }
        showingFavorites = false
        showList()
    }

    /** Estabelecimento escolhido: /retrieve (coordenadas e ponto de acesso) e só então a seleção. */
    private fun choosePoi(field: Field, item: SearchItem.Poi) {
        val client = searchBox ?: return
        val gen = ++searchGeneration
        searchJob?.cancel()
        showStatus(activity.getString(R.string.planner_poi_loading), loading = true)
        searchJob = activity.lifecycleScope.launch {
            val retrieved = try {
                client.retrieve(item)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen != searchGeneration) return@launch
                log("poi_retrieve_error", mapOf("msg" to e.message))
                showStatus(activity.getString(R.string.planner_poi_failed), loading = false)
                return@launch
            }
            if (gen != searchGeneration) return@launch
            when (val destination = PlaceSearchLogic.destinationFor(retrieved)) {
                is PoiDestination.OutOfArea -> {
                    log("poi_out_of_area", mapOf("name" to retrieved.name, "lat" to retrieved.location.lat, "lng" to retrieved.location.lng))
                    showStatus(activity.getString(R.string.planner_poi_out_of_area), loading = false)
                }
                is PoiDestination.Ok -> {
                    log(
                        "poi_selected",
                        mapOf(
                            "name" to retrieved.name,
                            "poi_lat" to retrieved.location.lat, "poi_lng" to retrieved.location.lng,
                            "routable_points" to retrieved.routablePoints.size,
                            "used_routable" to destination.usedRoutablePoint,
                            "routable_offset_m" to destination.routableOffsetMeters?.toInt(),
                        ),
                    )
                    selectPlace(field, destination.place)
                }
            }
        }
    }

    /** Mostra a lista (sugestões ou favoritos) com altura máxima, para não cobrir a tela. */
    private fun showList() {
        val list = binding.suggestionsList
        binding.suggestionsScroll.visibility = View.VISIBLE
        // Altura máxima da lista, para o painel não cobrir a tela com o teclado aberto.
        binding.suggestionsScroll.post {
            val max = (MAX_LIST_DP * activity.resources.displayMetrics.density).toInt()
            val params = binding.suggestionsScroll.layoutParams
            val wanted = if (list.height > max) max else android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            if (params.height != wanted) {
                params.height = wanted
                binding.suggestionsScroll.layoutParams = params
            }
        }
    }

    private fun selectPlace(field: Field, place: Place) {
        searchGeneration++
        searchJob?.cancel()
        searchBox?.endSession() // a próxima digitação abre outra sessão da Search Box
        when (field) {
            Field.ORIGIN -> {
                originIsGps = false
                originPlace = place
                setText(binding.originInput, label(place))
            }
            Field.DESTINATION -> {
                destinationPlace = place
                setText(binding.destinationInput, label(place))
            }
        }
        log("planner_select", mapOf("field" to field.name, "lat" to place.location.lat, "lng" to place.location.lng))
        clearSuggestions()
        updateControls()
        if (field == Field.ORIGIN && destinationPlace == null) {
            binding.destinationInput.requestFocus()
        } else {
            hideKeyboard()
        }
    }

    // ------------------------------------------------------------ Favoritos

    private fun toggleFavorites() {
        if (showingFavorites) {
            clearSuggestions()
            return
        }
        showFavorites()
    }

    private fun showFavorites() {
        searchGeneration++
        searchJob?.cancel()
        val saved = favorites.load()
        val list = binding.suggestionsList
        list.removeAllViews()
        if (saved.isEmpty()) {
            hideSuggestionList()
            showStatus(activity.getString(R.string.planner_favorites_empty), loading = false)
            showingFavorites = true
            return
        }
        // O favorito escolhido vai para o campo em uso (ORIGEM ou DESTINO); no início, DESTINO.
        showStatus(activity.getString(R.string.planner_favorites_title, fieldName(activeField)), loading = false)
        val inflater = LayoutInflater.from(activity)
        saved.forEach { place ->
            val row = inflater.inflate(R.layout.item_planner_suggestion, list, false)
            row.findViewById<TextView>(R.id.suggestionName).text = place.name
            val detail = row.findViewById<TextView>(R.id.suggestionDetail)
            detail.text = place.detail
            detail.visibility = if (place.detail.isBlank()) View.GONE else View.VISIBLE
            row.findViewById<View>(R.id.suggestionBody).setOnClickListener {
                log("planner_favorite_used", mapOf("field" to activeField.name))
                selectPlace(activeField, place)
            }
            row.findViewById<ImageButton>(R.id.suggestionAction).apply {
                setImageResource(R.drawable.ic_planner_clear)
                contentDescription = activity.getString(R.string.planner_remove_favorite)
                setOnClickListener { confirmRemoveFavorite(place) }
            }
            list.addView(row)
        }
        showList()
        showingFavorites = true
    }

    private fun addFavorite(place: Place) {
        val added = favorites.add(place)
        log("planner_favorite_added", mapOf("added" to added, "lat" to place.location.lat, "lng" to place.location.lng))
        val message = if (added) R.string.planner_favorite_added else R.string.planner_favorite_exists
        Toast.makeText(activity, activity.getString(message, place.name), Toast.LENGTH_SHORT).show()
    }

    private fun confirmRemoveFavorite(place: Place) {
        AlertDialog.Builder(activity)
            .setMessage(activity.getString(R.string.planner_remove_favorite_confirm, place.name))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.planner_remove) { _, _ ->
                favorites.remove(place)
                log("planner_favorite_removed", emptyMap())
                showFavorites()
            }
            .show()
    }

    private fun fieldName(field: Field) = activity.getString(
        if (field == Field.ORIGIN) R.string.planner_origin_label else R.string.planner_destination_label,
    )

    // ------------------------------------------------------------ estado visual

    private fun setOriginToCurrentLocation() {
        originIsGps = true
        originPlace = null
        setText(binding.originInput, activity.getString(R.string.planner_my_location))
        updateControls()
    }

    private fun updateControls() {
        val originReady = originIsGps || originPlace != null
        binding.calculateButton.isEnabled = destinationPlace != null && originReady
        binding.destinationClearButton.visibility =
            if (binding.destinationInput.text.isNullOrEmpty()) View.GONE else View.VISIBLE
        // Aviso só quando há um endereço manual escolhido como origem.
        binding.originNotice.visibility = if (!originIsGps && originPlace != null) View.VISIBLE else View.GONE
    }

    private fun showStatus(text: String, loading: Boolean) {
        binding.suggestionsStatusText.text = text
        binding.suggestionsProgress.visibility = if (loading) View.VISIBLE else View.GONE
        binding.suggestionsStatus.visibility = View.VISIBLE
    }

    private fun hideStatus() {
        binding.suggestionsStatus.visibility = View.GONE
    }

    private fun hideSuggestionList() {
        showingFavorites = false
        binding.suggestionsList.removeAllViews()
        binding.suggestionsScroll.visibility = View.GONE
    }

    private fun clearSuggestions() {
        hideSuggestionList()
        hideStatus()
    }

    private fun setText(input: EditText, text: String) {
        updatingText = true
        input.setText(text)
        input.setSelection(input.text.length)
        updatingText = false
        updateControls()
    }

    private fun label(place: Place) = listOf(place.name, place.detail).filter { it.isNotBlank() }.joinToString(", ")

    private companion object {
        const val MIN_QUERY = 3
        const val DEBOUNCE_MS = 350L
        const val MAX_LIST_DP = 240
    }
}
