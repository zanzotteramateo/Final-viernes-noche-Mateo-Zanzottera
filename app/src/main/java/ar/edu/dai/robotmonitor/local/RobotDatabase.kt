package ar.edu.dai.robotmonitor.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "robots")
data class RobotEntity(
    @PrimaryKey val id: String,
    val name: String,
    val sector: String,
    val battery: Int,
    val status: String,
    val updatedAt: Long
)

@Dao
interface RobotDao {
    @Query("SELECT * FROM robots ORDER BY id")
    fun observarTodos(): Flow<List<RobotEntity>>

    @Query("DELETE FROM robots")
    suspend fun eliminarTodos()

    // ABORT a propósito: un ID repetido en la respuesta hace fallar el lote entero y la
    // transacción vuelve atrás, sin dejar la flota a medias.
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertarTodos(robots: List<RobotEntity>)

    // null = nunca hubo una consulta exitosa (distingue carga inicial de flota vacía confirmada).
    @Query("SELECT lastSuccessAt FROM sync_state WHERE id = 0")
    fun observarUltimaSync(): Flow<Long?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun guardarSync(sync: SyncStateEntity)

    // Reemplazo atómico: se ve la flota vieja o la nueva completa, nunca un estado intermedio.
    @Transaction
    suspend fun reemplazarFlota(robots: List<RobotEntity>, sincronizadoEn: Long) {
        eliminarTodos()
        insertarTodos(robots)
        guardarSync(SyncStateEntity(lastSuccessAt = sincronizadoEn))
    }
}

/** Una sola fila: instante de la última consulta HTTP exitosa (aunque la lista fuera vacía). */
@Entity(tableName = "sync_state")
data class SyncStateEntity(
    @PrimaryKey val id: Int = 0,
    val lastSuccessAt: Long
)

// Versión 1: la app base nunca abrió esta base, así que este es el primer esquema real.
@Database(entities = [RobotEntity::class, SyncStateEntity::class], version = 1, exportSchema = false)
abstract class RobotDatabase : RoomDatabase() {
    abstract fun robotDao(): RobotDao

    companion object {
        @Volatile private var instance: RobotDatabase? = null
        fun get(context: Context): RobotDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext,
                RobotDatabase::class.java, "robots.db").build().also { instance = it }
        }
    }
}
