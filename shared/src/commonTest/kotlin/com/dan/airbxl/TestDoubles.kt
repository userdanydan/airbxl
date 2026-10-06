package com.dan.airbxl

import com.dan.airbxl.logic.AlertMessage
import com.dan.airbxl.logic.KeyValueStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

class MemoryStore(val map: MutableMap<String, String> = mutableMapOf()) : KeyValueStore {
    override fun get(key: String): String? = map[key]
    override fun put(key: String, value: String) { map[key] = value }
}

/** Plateforme factice : enregistre les appels au lieu de toucher au système. */
class FakePlatform(
    override val store: MemoryStore = MemoryStore(),
    var allowed: Boolean = true,
    override val languageTag: String = "fr-BE",
) : PlatformServices {
    override val name = "Test"
    override val sensors: Flow<SensorReading> = flowOf(SensorReading())
    override val supportsBackgroundAlerts = false

    val notified = mutableListOf<AlertMessage>()
    val closeReminders = mutableListOf<Long?>()
    var backgroundChecks: Boolean? = null

    override fun notificationsAllowed() = allowed
    override fun requestNotificationPermission() = Unit
    override fun notify(message: AlertMessage) { notified += message }
    override fun scheduleBackgroundChecks(enabled: Boolean) { backgroundChecks = enabled }
    override fun scheduleCloseReminder(atMs: Long?) { closeReminders += atMs }
}
