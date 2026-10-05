package com.dan.airbxl.android

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.dan.airbxl.AirChecker

/** Vérification périodique : télécharge les données, calcule le score et notifie si l'état change. */
class AirCheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        AirChecker(AndroidPlatform(applicationContext)).runBackgroundCheck()
        Result.success()
    } catch (_: Exception) {
        Result.retry()
    }

    companion object {
        const val NAME = "air_check"
    }
}

/** Rappel « fermez les fenêtres » après la durée d'aération conseillée. */
class CloseReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        AirChecker(AndroidPlatform(applicationContext)).fireCloseReminderIfDue()
        return Result.success()
    }

    companion object {
        const val NAME = "close_reminder"
    }
}
