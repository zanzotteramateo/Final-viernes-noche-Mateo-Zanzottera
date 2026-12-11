package ar.edu.dai.robotmonitor.data

import ar.edu.dai.robotmonitor.local.RobotDao
import ar.edu.dai.robotmonitor.local.RobotEntity
import ar.edu.dai.robotmonitor.mock.OperatorSource
import ar.edu.dai.robotmonitor.remote.ApiClient
import ar.edu.dai.robotmonitor.remote.OperationReply
import ar.edu.dai.robotmonitor.remote.RobotDto
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Modelo que consume la UI: no es el DTO de Retrofit ni la entidad de Room. */
data class Robot(
    val id: String,
    val name: String,
    val sector: String,
    val battery: Int,
    val status: String,
    val updatedAt: Long
) {
    // Condición crítica: estado ERROR o batería estrictamente inferior al 20%.
    val esCritico: Boolean get() = status == "ERROR" || battery < 20
}

/** Resultado de la consulta auxiliar de operador, con el origen explícito. */
data class Operador(val origen: String, val nombre: String, val usuario: String)

/** Único punto de acceso a datos: la UI y el ViewModel no conocen Retrofit, Room ni el mock. */
class RobotRepository(private val client: ApiClient, private val dao: RobotDao) {

    // Room es la fuente de verdad: la UI siempre lee de acá.
    val robots: Flow<List<Robot>> = dao.observarTodos().map { lista -> lista.map { it.toRobot() } }

    // null = nunca hubo una consulta exitosa.
    val ultimaSync: Flow<Long?> = dao.observarUltimaSync()

    // Primero la red; Room solo se toca si la respuesta llegó completa.
    // Si la consulta lanza (HTTP 503, timeout, JSON inválido), los datos guardados quedan intactos.
    suspend fun actualizarFlota() {
        val respuesta = client.api.obtenerRobots()
        dao.reemplazarFlota(respuesta.map { it.toEntity() }, System.currentTimeMillis())
    }

    suspend fun solicitarOperacion(id: String): OperationReply = client.api.solicitarOperacion(id)

    // El origen se lee del JSON de configuración en cada consulta (mecanismo externo conservado).
    suspend fun consultarOperador(): Operador {
        val publico = client.operatorSource() == OperatorSource.PUBLIC
        val origen = if (publico) "HTTPS público" else "Mock local"
        val api = if (publico) client.publicOperator else client.mockOperator
        val ficha = api.consultarOperador()
        return Operador(origen, ficha.name, ficha.username)
    }
}

private fun RobotDto.toEntity() = RobotEntity(id, name, sector, battery, status, updatedAt)

private fun RobotEntity.toRobot() = Robot(id, name, sector, battery, status, updatedAt)
