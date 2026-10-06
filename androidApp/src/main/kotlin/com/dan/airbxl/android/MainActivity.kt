package com.dan.airbxl.android

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import com.dan.airbxl.ui.App

/**
 * Écran unique de l'appli Android : il affiche l'interface Compose partagée (App) avec la plateforme
 * Android. Il porte aussi la demande d'autorisation des notifications (Android 13+), qui doit être
 * enregistrée par une activité.
 */
class MainActivity : ComponentActivity() {

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val platform = AndroidPlatform(this) {
            if (Build.VERSION.SDK_INT >= 33) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (!platform.notificationsAllowed()) platform.requestNotificationPermission()
        setContent { App(platform) }
    }
}
