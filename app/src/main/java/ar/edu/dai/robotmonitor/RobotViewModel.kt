package ar.edu.dai.robotmonitor

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import ar.edu.dai.robotmonitor.data.Robot
import ar.edu.dai.robotmonitor.data.RobotRepository
import ar.edu.dai.robotmonitor.local.RobotDatabase
import ar.edu.dai.robotmonitor.mock.MockSettings
import ar.edu.dai.robotmonitor.remote.ApiClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import retrofit2.HttpException
import java.io.IOException
import java.net.SocketTimeoutException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Estado de la flota para la UI. */
enum class EstadoFlota { CARGA_INICIAL, CON_DATOS, VACIA_CONFIRMADA, ERROR_SIN_DATOS, ERROR_CON_DATOS }

/** Estado de la última solicitud operativa de un robot. Vive solo en memoria (ViewModel). */
sealed interface Solicitud {
    data object EnCurso : Solicitud
    data class Aceptada(val detalle: String) : Solicitud
    data class Rechazada(val detalle: String) : Solicitud
    data class Desconocida(val causa: String) : Solicitud
    data class NoEnviada(val motivo: String) : Solicitud   // bloqueada por la validación local
}

const val BATERIA_MINIMA = 20
const val ANTIGUEDAD_MAXIMA_MS = 30_000L

/** Las cuatro condiciones para iniciar una solicitud. null = se puede solicitar. */
fun motivoBloqueo(robot: Robot, ahora: Long, solicitud: Solicitud?): String? {
    val antiguedad = ahora - robot.updatedAt
    return when {
        solicitud is Solicitud.EnCurso -> "Ya hay una solicitud en curso para este robot."
        robot.status != "IDLE" -> "Estado ${robot.status}: solo se puede solicitar en IDLE."
        robot.battery < BATERIA_MINIMA -> "Batería ${robot.battery}%: se requiere $BATERIA_MINIMA% o más."
        antiguedad > ANTIGUEDAD_MAXIMA_MS ->
            "Telemetría de ${antiguedad / 1000} s: supera los ${ANTIGUEDAD_MAXIMA_MS / 1000} s. Pulsá Actualizar."
        else -> null
    }
}

data class RobotUiState(
    val robots: List<Robot> = emptyList(),   // siempre lo que hay en Room
    val ultimaSync: Long? = null,            // null = nunca hubo consulta exitosa
    val loading: Boolean = false,
    val error: String? = null,               // error de la última consulta, si falló
    val solicitudes: Map<String, Solicitud> = emptyMap(),   // por ID de robot
    val ahora: Long = System.currentTimeMillis(),          // reloj para la antigüedad de telemetría
    val search: String = "",
    val soloCriticos: Boolean = false,       // vive en el ViewModel: sobrevive a la rotación
    val operatorLoading: Boolean = false,
    val operatorMessage: String = "Sin consulta"
) {
    // Derivados del estado: se recalculan en cada copy(), así que el filtro reacciona
    // tanto al cambio de filtro/búsqueda como a cada emisión nueva de Room.
    val visibles: List<Robot> = robots.filter {
        (!soloCriticos || it.esCritico) &&
            (it.name.contains(search, ignoreCase = true) || it.id.contains(search, ignoreCase = true))
    }

    val estado: EstadoFlota = when {
        error != null && ultimaSync != null -> EstadoFlota.ERROR_CON_DATOS
        error != null -> EstadoFlota.ERROR_SIN_DATOS
        ultimaSync == null -> EstadoFlota.CARGA_INICIAL
        robots.isEmpty() -> EstadoFlota.VACIA_CONFIRMADA
        else -> EstadoFlota.CON_DATOS
    }

    val message: String = when (estado) {
        EstadoFlota.CARGA_INICIAL -> if (loading) "Carga inicial: consultando la flota..." else "Sin información"
        EstadoFlota.CON_DATOS -> "Datos de la consulta de las ${hora(ultimaSync)}"
        EstadoFlota.VACIA_CONFIRMADA -> "Flota vacía confirmada (consulta de las ${hora(ultimaSync)})"
        EstadoFlota.ERROR_SIN_DATOS -> "Error: $error. No hay datos guardados. Pulsá Actualizar para reintentar."
        EstadoFlota.ERROR_CON_DATOS -> "Error: $error. Se muestran los últimos datos válidos, de las ${hora(ultimaSync)}" +
            if (robots.isEmpty()) " (flota vacía)." else "."
    }

    // La UI lo usa para deshabilitar el botón y mostrar el motivo; el ViewModel lo vuelve a validar.
    fun bloqueo(robot: Robot): String? = motivoBloqueo(robot, ahora, solicitudes[robot.id])
}

private val formatoHora = DateTimeFormatter.ofPattern("HH:mm:ss")
private fun hora(ms: Long?): String =
    if (ms == null) "-" else formatoHora.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))

class RobotViewModel(private val repository: RobotRepository) : ViewModel() {

    private val _uiState = MutableStateFlow(RobotUiState())
    val uiState: StateFlow<RobotUiState> = _uiState.asStateFlow()

    private var cargaJob: Job? = null
    private var operadorJob: Job? = null

    init {
        // Room es la fuente observable: cualquier reemplazo de la flota llega solo a la UI.
        viewModelScope.launch {
            combine(repository.robots, repository.ultimaSync) { robots, sync -> robots to sync }
                .collect { (robots, sync) -> _uiState.update { it.copy(robots = robots, ultimaSync = sync) } }
        }
        // Reloj: la antigüedad de la telemetría crece aunque no lleguen datos nuevos.
        viewModelScope.launch {
            while (true) {
                delay(1_000)
                _uiState.update { it.copy(ahora = System.currentTimeMillis()) }
            }
        }
        // Carga inicial controlada: una sola vez por ViewModel, no por recomposición ni rotación.
        actualizar()
    }

    fun onSearchChange(texto: String) {
        _uiState.update { it.copy(search = texto) }
    }

    fun onFiltroChange(soloCriticos: Boolean) {
        _uiState.update { it.copy(soloCriticos = soloCriticos) }
    }

    fun actualizar() {
        if (cargaJob?.isActive == true) return
        cargaJob = viewModelScope.launch {
            _uiState.update { it.copy(loading = true, error = null) }
            try {
                repository.actualizarFlota()   // solo escribe en Room; la lista llega por el Flow
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // No se borra nada: Room conserva la última información válida.
                _uiState.update { it.copy(error = describir(e)) }
            } finally {
                _uiState.update { it.copy(loading = false) }
            }
        }
    }

    private fun describir(e: Exception): String = when (e) {
        is HttpException -> "HTTP ${e.code()}"
        is SocketTimeoutException -> "tiempo de espera agotado"
        is IOException -> e.message ?: "falla de comunicación"
        else -> "respuesta inválida (${e.javaClass.simpleName})"
    }

    fun consultarOperador() {
        if (operadorJob?.isActive == true) return
        operadorJob = viewModelScope.launch {
            _uiState.update { it.copy(operatorLoading = true, operatorMessage = "Consultando operador...") }
            try {
                val op = repository.consultarOperador()
                _uiState.update { it.copy(operatorMessage = "${op.origen}: ${op.nombre} (${op.usuario})") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(operatorMessage = "No se pudo consultar el operador.") }
            } finally {
                _uiState.update { it.copy(operatorLoading = false) }
            }
        }
    }

    // Validación al procesar la acción (no solo en el botón), con la hora actual y los datos de Room.
    // Se llama en el hilo principal: chequear y marcar EnCurso ocurre antes de que pueda entrar otro toque.
    fun solicitar(id: String) {
        val estado = _uiState.value
        val anterior = estado.solicitudes[id]
        val robot = estado.robots.find { it.id == id }
        val motivo = if (robot == null) "El robot ya no figura en la flota."
            else motivoBloqueo(robot, System.currentTimeMillis(), anterior)
        if (motivo != null) {
            // Un toque duplicado no pisa la solicitud que sigue en curso.
            if (anterior !is Solicitud.EnCurso) {
                _uiState.update { it.copy(solicitudes = it.solicitudes + (id to Solicitud.NoEnviada(motivo))) }
            }
            return
        }
        _uiState.update { it.copy(solicitudes = it.solicitudes + (id to Solicitud.EnCurso)) }
        // viewModelScope: la solicitud sigue al rotar y su resultado queda en el ViewModel.
        // Nunca se reintenta sola: solo se envía por una acción del usuario.
        viewModelScope.launch {
            val resultado = try {
                val reply = repository.solicitarOperacion(id)
                if (reply.accepted) Solicitud.Aceptada(reply.detail) else Solicitud.Rechazada(reply.detail)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Timeout o falla de red: no sabemos si el gateway la recibió.
                Solicitud.Desconocida(describir(e))
            }
            _uiState.update { it.copy(solicitudes = it.solicitudes + (id to resultado)) }
        }
    }

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY])
                RobotViewModel(RobotRepository(ApiClient(MockSettings(app)), RobotDatabase.get(app).robotDao()))
            }
        }
    }
}
