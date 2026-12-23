package com.bluecom.app.di

import android.content.Context
import android.os.SystemClock
import androidx.room.Room
import com.bluecom.app.data.BlueComDatabase
import com.bluecom.app.data.RecentSessionDao
import com.bluecom.app.data.UserPreferencesRepository
import com.bluecom.app.platform.BatteryMonitor
import com.bluecom.audio.AudioEngine
import com.bluecom.session.SessionManager
import com.bluecom.transport.ConnectionManager
import com.bluecom.transport.SwitchableTransport
import com.bluecom.transport.TransportKind
import com.bluecom.transport.ble.BleTransport
import com.bluecom.transport.nearby.NearbyTransport
import com.bluecom.transport.wifidirect.WifiDirectTransport
import com.google.android.gms.nearby.Nearby
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import javax.inject.Qualifier
import javax.inject.Singleton

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    @ApplicationScope
    fun applicationScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Provides
    @Singleton
    fun transport(@ApplicationContext context: Context): SwitchableTransport = SwitchableTransport(
        transports = mapOf(
            TransportKind.NEARBY_CONNECTIONS to NearbyTransport(context, Nearby.getConnectionsClient(context)),
            TransportKind.WIFI_DIRECT to WifiDirectTransport(context),
            TransportKind.BLE to BleTransport(context),
        ),
        initial = TransportKind.NEARBY_CONNECTIONS,
    )

    @Provides
    @Singleton
    fun connectionManager(
        transport: SwitchableTransport,
        preferences: UserPreferencesRepository,
        @ApplicationScope scope: CoroutineScope,
    ): ConnectionManager = ConnectionManager(
        transport = transport,
        identity = preferences::identity,
        clockMs = SystemClock::elapsedRealtime,
        scope = scope,
    )

    @Provides
    @Singleton
    fun sessionManager(
        connections: ConnectionManager,
        preferences: UserPreferencesRepository,
        battery: BatteryMonitor,
        @ApplicationScope scope: CoroutineScope,
    ): SessionManager = SessionManager(
        connections = connections,
        identity = preferences::identity,
        clockMs = SystemClock::elapsedRealtime,
        scope = scope,
        battery = battery::read,
    )

    @Provides
    @Singleton
    fun audioEngine(@ApplicationContext context: Context): AudioEngine = AudioEngine(context)

    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context): BlueComDatabase =
        Room.databaseBuilder(context, BlueComDatabase::class.java, "bluecom.db").build()

    @Provides
    fun recentSessions(db: BlueComDatabase): RecentSessionDao = db.recentSessions()
}
