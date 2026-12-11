package ar.edu.dai.robotmonitor

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.activity.viewModels
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ar.edu.dai.robotmonitor.data.Robot

class MainActivity : ComponentActivity() {
    // El ViewModel sobrevive a la rotación; la Factory le inyecta el Repository.
    private val viewModel: RobotViewModel by viewModels { RobotViewModel.Factory }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xFF174C72))) {
                val state by viewModel.uiState.collectAsStateWithLifecycle()
                RobotScreen(
                    state = state,
                    onSearchChange = viewModel::onSearchChange,
                    onFiltroChange = viewModel::onFiltroChange,
                    onActualizar = viewModel::actualizar,
                    onConsultarOperador = viewModel::consultarOperador,
                    onSolicitar = viewModel::solicitar
                )
            }
        }
    }
}

// La UI solo dibuja el estado y comunica acciones: no accede a Retrofit, Room ni al mock.
@Composable
fun RobotScreen(
    state: RobotUiState,
    onSearchChange: (String) -> Unit,
    onFiltroChange: (Boolean) -> Unit,
    onActualizar: () -> Unit,
    onConsultarOperador: () -> Unit,
    onSolicitar: (String) -> Unit
) {
    Scaffold { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                Text("Robot Operations Monitor", style = MaterialTheme.typography.headlineSmall)
                Text("DAI · Proyecto base", style = MaterialTheme.typography.labelMedium)
            }
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text("Operador", style = MaterialTheme.typography.titleSmall)
                        OutlinedButton(onClick = onConsultarOperador,
                            enabled = !state.operatorLoading) { Text("Consultar operador") }
                        if (state.operatorLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(state.operatorMessage, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            item {
                OutlinedTextField(value = state.search, onValueChange = onSearchChange,
                    label = { Text("Buscar por nombre o ID") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth())
            }
            item {
                Button(onClick = onActualizar, enabled = !state.loading,
                    modifier = Modifier.fillMaxWidth()) { Text("Actualizar") }
                if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(state.message, style = MaterialTheme.typography.bodyMedium)
            }
            item {
                // Filtro: la UI solo comunica la elección; el filtrado lo hace el estado del ViewModel.
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !state.soloCriticos, onClick = { onFiltroChange(false) },
                        label = { Text("Todos") })
                    FilterChip(selected = state.soloCriticos, onClick = { onFiltroChange(true) },
                        label = { Text("Críticos (ERROR o batería < 20%)") })
                }
            }
            item {
                Text("Robots: ${state.visibles.size} de ${state.robots.size}", style = MaterialTheme.typography.titleMedium)
                if (state.visibles.isEmpty() && state.robots.isNotEmpty())
                    Text("Ningún robot coincide con el filtro.", style = MaterialTheme.typography.bodyMedium)
            }
            items(state.visibles, key = { it.id }) { robot ->
                RobotCard(robot, ahora = state.ahora, motivo = state.bloqueo(robot),
                    solicitud = state.solicitudes[robot.id], onOperation = { onSolicitar(robot.id) })
            }
        }
    }
}

// Texto de cada resultado: la UI solo traduce el estado a palabras.
private fun textoSolicitud(s: Solicitud): String = when (s) {
    Solicitud.EnCurso -> "Solicitud en curso..."
    is Solicitud.Aceptada -> "Aceptada: ${s.detalle}. La aceptación no confirma la ejecución física."
    is Solicitud.Rechazada -> "Rechazada explícitamente: ${s.detalle}."
    is Solicitud.Desconocida -> "Resultado desconocido (${s.causa}): no se sabe si el gateway la recibió. " +
        "No se reenvía automáticamente."
    is Solicitud.NoEnviada -> "No se envió: ${s.motivo}"
}

@Composable
private fun RobotCard(robot: Robot, ahora: Long, motivo: String?, solicitud: Solicitud?, onOperation: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("${robot.id} · ${robot.name}", style = MaterialTheme.typography.titleMedium)
            Text("Sector: ${robot.sector}")
            Text("Batería: ${robot.battery}% · Estado: ${robot.status}")
            if (robot.esCritico) Text("Condición crítica", color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.labelLarge)
            LinearProgressIndicator(progress = (robot.battery / 100f).coerceIn(0f, 1f),
                modifier = Modifier.fillMaxWidth())
            val seconds = ((ahora - robot.updatedAt) / 1000L).coerceAtLeast(0)
            Text("Antigüedad de telemetría: ${seconds}s", style = MaterialTheme.typography.bodySmall)
            Button(onClick = onOperation, enabled = motivo == null, modifier = Modifier.fillMaxWidth()) {
                Text("Solicitar operación")
            }
            if (motivo != null && solicitud !is Solicitud.EnCurso && solicitud !is Solicitud.NoEnviada)
                Text("No se puede solicitar: $motivo", style = MaterialTheme.typography.bodySmall)
            if (solicitud != null) Text(textoSolicitud(solicitud), style = MaterialTheme.typography.bodyMedium,
                color = when (solicitud) {
                    is Solicitud.Rechazada, is Solicitud.Desconocida -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurface
                })
        }
    }
}
