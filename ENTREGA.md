# Entrega — Final práctico DAI · Robot Operations Monitor

Se resolvieron los cuatro puntos de `CONSIGNA.md`. No se modificaron Gradle, AGP, dependencias ni el mock (`mock/`).
Compilar con `gradlew.bat assembleDebug` usando **JDK 17 o 21** como Gradle JDK (el JDK 25 no corre Gradle 8.7).

## Arquitectura

UI (Compose) ← `StateFlow<RobotUiState>` de `RobotViewModel` ← `RobotRepository` ← Room (fuente de verdad) / Retrofit + mock.

| Archivo | Rol |
|---|---|
| `MainActivity.kt` | Obtiene el ViewModel con `by viewModels { RobotViewModel.Factory }`, recolecta con `collectAsStateWithLifecycle()` y solo dibuja el estado y comunica acciones. |
| `RobotViewModel.kt` (nuevo) | `RobotUiState`, `EstadoFlota`, `Solicitud` (sealed), `motivoBloqueo` y el ViewModel. |
| `data/RobotRepository.kt` (nuevo) | Único acceso a Retrofit, al mock y a Room. Modelo `Robot` con `esCritico`. |
| `local/RobotDatabase.kt` | DAO con `reemplazarFlota` (`@Transaction`) y tabla `sync_state` (hora de la última consulta exitosa). |

## Puntos

1. **MVVM + Repository.** El estado pasó de `remember` en el composable a `RobotViewModel`. La carga inicial se hace una sola vez en `init` (ya no hay `LaunchedEffect`), así que rotar no repite la consulta. La consulta de operador también pasó al Repository.
2. **Room y fallos.** La lista se lee siempre del `Flow` de Room. Cada GET exitoso reemplaza la flota de forma atómica (borrar + insertar + guardar sync en una transacción). Un error no borra nada. Estados: carga inicial, con datos, flota vacía confirmada, error sin datos y error con datos guardados.
3. **Filtro reactivo.** Chips "Todos" / "Críticos (ERROR o batería < 20%)". El filtro vive en el estado del ViewModel: reacciona al cambio de filtro y a cada emisión de Room, y se conserva al rotar. La búsqueda se mantiene.
4. **Solicitudes.** `motivoBloqueo` valida IDLE, batería ≥ 20%, telemetría ≤ 30 s y que no haya otra en curso. Se usa para deshabilitar el botón y se vuelve a validar en `RobotViewModel.solicitar`. Estados por robot: en curso, aceptada, rechazada, desconocida y no enviada (con motivo). No hay reenvíos automáticos.

## Capturas (`capturas/`)

| Punto | Escenario | Captura |
|---|---|---|
| 1 | Rotación sin nueva consulta | `punto1_rotacion_sin_nueva_consulta.png` |
| 1 | Operador PUBLIC / MOCK | `punto1_operador_publico.png`, `punto1_operador_mock.png` |
| 2 | normal | `punto2_1_normal_con_datos.png` |
| 2 | http_error con datos guardados | `punto2_2_http_error_con_datos.png` |
| 2 | Muerte del proceso + http_error | `punto2_3_muerte_proceso_error_con_datos.png` |
| 2 | empty | `punto2_4_flota_vacia_confirmada.png` |
| 2 | timeout con flota vacía guardada | `punto2_5_timeout_con_flota_vacia_guardada.png` |
| 2 | http_error sin datos (datos borrados) | `punto2_6_error_sin_datos.png` |
| 3 | normal, filtro Críticos | `punto3_1_normal_criticos.png` |
| 3 | Rotación con el filtro activo | `punto3_2_rotacion_filtro_conservado.png` |
| 3 | threshold (R02 al 20% no es crítico) | `punto3_3_threshold_r02_al_20_no_critico.png` |
| 3 | low_battery (actualización reactiva) | `punto3_4_low_battery_reactivo.png` |
| 3 | Búsqueda + filtro | `punto3_busqueda_y_filtro.png` |
| 4 | En curso / aceptada / rechazada / desconocida | `punto4_1_en_curso.png` … `punto4_4_desconocida.png` |
| 4 | Sin reenvío al recuperar la comunicación | `punto4_5_sin_reenvio_tras_recuperar.png` |
| 4 | Rotación durante la solicitud / vuelta de segundo plano | `punto4_6_rotacion_durante_solicitud.png`, `punto4_7_vuelta_de_segundo_plano.png` |
| 4 | stale / working bloqueados | `punto4_8_stale_bloqueado_por_antiguedad.png`, `punto4_9_working_bloqueado_por_estado.png` |
| 4 | threshold: R02 al 20% habilitado | `punto4_10_threshold_r02_al_20_habilitado.png` |
| 4 | Más de 30 s sin actualizar | `punto4_11_supera_30s_bloqueado.png` |

## Limitaciones conocidas

- Filtro, búsqueda y resultados de solicitudes viven en el ViewModel: se pierden si el sistema mata el proceso (la consigna no exige persistir solicitudes).
- Los valores que llegan de la API (rango de batería, estados) no se validan antes de guardarlos en Room.
- No hay tests unitarios.
