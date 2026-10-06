package com.dan.airbxl.android

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.dan.airbxl.PlatformServices
import com.dan.airbxl.SensorReading
import com.dan.airbxl.logic.AlertMessage
import com.dan.airbxl.logic.KeyValueStore
import com.dan.airbxl.nowMs
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import java.util.concurrent.TimeUnit

/**
 * Services Android pour l'appli partagée : stockage (SharedPreferences), capteurs d'ambiance du téléphone,
 * notifications (canal « Alertes fenêtres »), et tâches de fond WorkManager (vérification toutes les
 * ~15 min même appli fermée, rappel de fermeture à heure précise).
 */
class AndroidPlatform(
    context: Context,
    /** Fourni par l'activité pour demander la permission de notification (Android 13+). */
    private val permissionRequester: (() -> Unit)? = null,
) : PlatformServices {
    private val ctx = context.applicationContext
    private val prefs = ctx.getSharedPreferences("airbxl", Context.MODE_PRIVATE)
    private val workManager get() = WorkManager.getInstance(ctx)

    override val name = "Android"

    override val languageTag: String = java.util.Locale.getDefault().toLanguageTag()

    override val store = object : KeyValueStore {
        override fun get(key: String): String? = prefs.getString(key, null)
        override fun put(key: String, value: String) = prefs.edit().putString(key, value).apply()
    }

    override val supportsBackgroundAlerts = true

    override val sensors: Flow<SensorReading> = callbackFlow {
        val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        var reading = SensorReading()
        trySend(reading)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                val v = e.values.firstOrNull()?.toDouble() ?: return
                reading = when (e.sensor.type) {
                    Sensor.TYPE_AMBIENT_TEMPERATURE -> reading.copy(temperature = v)
                    Sensor.TYPE_RELATIVE_HUMIDITY -> reading.copy(humidity = v)
                    Sensor.TYPE_PRESSURE -> reading.copy(pressure = v)
                    else -> reading
                }
                trySend(reading)
            }

            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
        }
        listOf(Sensor.TYPE_AMBIENT_TEMPERATURE, Sensor.TYPE_RELATIVE_HUMIDITY, Sensor.TYPE_PRESSURE)
            .mapNotNull { sm.getDefaultSensor(it) }
            .forEach { sm.registerListener(listener, it, SensorManager.SENSOR_DELAY_NORMAL) }
        awaitClose { sm.unregisterListener(listener) }
    }

    override fun notificationsAllowed(): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    override fun requestNotificationPermission() {
        permissionRequester?.invoke()
    }

    override fun notify(message: AlertMessage) {
        if (!notificationsAllowed()) return
        ensureChannel(ctx)
        val intent = PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(message.title)
            .setContentText(message.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message.body))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(intent)
            .setAutoCancel(true)
            .build()
        val id = if (message.kind == AlertMessage.Kind.OPEN) 1 else 2
        try {
            NotificationManagerCompat.from(ctx).notify(id, notification)
        } catch (_: SecurityException) {
        }
    }

    /**
     * Vérification périodique (WorkManager, ~15 min, minimum imposé par Android) seulement si au moins une
     * alerte est activée et avec du réseau ; sinon on l'annule pour économiser la batterie.
     */
    override fun scheduleBackgroundChecks(enabled: Boolean) {
        if (!enabled) {
            workManager.cancelUniqueWork(AirCheckWorker.NAME)
            return
        }
        val request = PeriodicWorkRequestBuilder<AirCheckWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        workManager.enqueueUniquePeriodicWork(AirCheckWorker.NAME, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /** Rappel de fermeture : tâche unique programmée à l'heure dite (remplace la précédente ; null = annuler). */
    override fun scheduleCloseReminder(atMs: Long?) {
        if (atMs == null) {
            workManager.cancelUniqueWork(CloseReminderWorker.NAME)
            return
        }
        val request = OneTimeWorkRequestBuilder<CloseReminderWorker>()
            .setInitialDelay((atMs - nowMs()).coerceAtLeast(0), TimeUnit.MILLISECONDS)
            .build()
        workManager.enqueueUniqueWork(CloseReminderWorker.NAME, ExistingWorkPolicy.REPLACE, request)
    }

    companion object {
        const val CHANNEL_ID = "window_alerts"

        /**
         * Créé ou mis à jour à chaque fois : Android garde l'importance choisie par l'utilisateur mais
         * met à jour le nom et la description, qui suivent ainsi la langue du téléphone (res/values-*).
         */
        fun ensureChannel(ctx: Context) {
            ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID, ctx.getString(R.string.channel_alerts_name), NotificationManager.IMPORTANCE_DEFAULT,
                ).apply { description = ctx.getString(R.string.channel_alerts_description) }
            )
        }
    }
}
