package com.bluecom.app.data

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** Display-only history. No keys, PINs, member lists or audio are stored. */
@Entity(tableName = "recent_sessions")
data class RecentSession(
    @PrimaryKey val sessionId: Long,
    val name: String,
    val mode: String,
    val role: String,
    val lastActiveAt: Long,
)

@Dao
interface RecentSessionDao {
    @Query("SELECT * FROM recent_sessions ORDER BY lastActiveAt DESC LIMIT 10")
    fun recent(): Flow<List<RecentSession>>

    @Upsert
    suspend fun upsert(session: RecentSession)

    @Query("DELETE FROM recent_sessions")
    suspend fun clear()
}

@Database(entities = [RecentSession::class], version = 1, exportSchema = true)
abstract class BlueComDatabase : RoomDatabase() {
    abstract fun recentSessions(): RecentSessionDao
}
