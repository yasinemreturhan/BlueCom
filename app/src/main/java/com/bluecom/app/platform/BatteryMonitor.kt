package com.bluecom.app.platform

import android.content.Context
import android.os.BatteryManager
import com.bluecom.session.BatteryInfo
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Current battery level, used to decide whether this phone should offer to relay. */
@Singleton
class BatteryMonitor @Inject constructor(@ApplicationContext private val context: Context) {
    private val manager = context.getSystemService(BatteryManager::class.java)

    fun read(): BatteryInfo? {
        val m = manager ?: return null
        val percent = m.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        if (percent !in 0..100) return null
        return BatteryInfo(percent, m.isCharging)
    }
}
