package com.dan.airbxl.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.dan.airbxl.AppController

/**
 * Carte « Compte » des réglages. Le compte est facultatif : il sert à retrouver ses réglages sur
 * tous ses appareils (téléphone, ordinateur). Toute la logique est dans AppController / AccountApi ;
 * ici, seulement l'affichage des trois états : lien de réinitialisation ouvert, connecté, déconnecté.
 */
@Composable
fun AccountSection(c: AppController) {
    val email = c.accountEmail
    when {
        c.resetToken != null -> NewPasswordForm(c)
        email != null -> SectionCard("Compte", "Vos réglages sont synchronisés sur tous vos appareils.") {
            Text("Connecté : $email")
            LoggedInActions(c)
            AccountMessage(c)
        }
        else -> LoginForm(c)
    }
}

/** Mot de passe : mêmes bornes que le serveur (AuthService), pour un retour immédiat. */
private const val MIN_PASSWORD = 10

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LoginForm(c: AppController) {
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val ready = email.contains('@') && password.length >= MIN_PASSWORD && !c.accountBusy

    SectionCard("Compte", "Facultatif : retrouvez vos réglages sur votre téléphone et votre ordinateur.") {
        OutlinedTextField(
            value = email, onValueChange = { email = it.trim() }, label = { Text("Adresse e-mail") },
            singleLine = true, modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
        )
        OutlinedTextField(
            value = password, onValueChange = { password = it }, label = { Text("Mot de passe ($MIN_PASSWORD caractères min.)") },
            singleLine = true, modifier = Modifier.fillMaxWidth(),
            visualTransformation = PasswordVisualTransformation(),
            // Touche « OK » du clavier Android = se connecter. (Sur Compose Web, la touche Entrée ne
            // déclenche ni onDone ni les événements clavier du champ : vérifié en e2e, d'où le bouton.)
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (ready) c.login(email, password) }),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { c.login(email, password) }, enabled = ready) { Text("Se connecter") }
            OutlinedButton(onClick = { c.register(email, password) }, enabled = ready) { Text("Créer un compte") }
            TextButton(onClick = { c.requestPasswordReset(email) }, enabled = email.contains('@') && !c.accountBusy) {
                Text("Mot de passe oublié")
            }
        }
        AccountMessage(c)
    }
}

/** La suppression demande un second clic : elle est définitive (droit à l'effacement). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LoggedInActions(c: AppController) {
    var confirmDelete by remember { mutableStateOf(false) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { c.logout() }, enabled = !c.accountBusy) { Text("Se déconnecter") }
        if (!confirmDelete) {
            TextButton(onClick = { confirmDelete = true }, enabled = !c.accountBusy) { Text("Supprimer mon compte") }
        } else {
            Button(onClick = { c.deleteAccount() }, enabled = !c.accountBusy) { Text("Confirmer la suppression définitive") }
            TextButton(onClick = { confirmDelete = false }) { Text("Annuler") }
        }
    }
}

@Composable
private fun NewPasswordForm(c: AppController) {
    var password by remember { mutableStateOf("") }
    SectionCard("Nouveau mot de passe", "Lien reçu par e-mail, valable 1 heure. Toutes vos sessions seront fermées.") {
        OutlinedTextField(
            value = password, onValueChange = { password = it }, label = { Text("Nouveau mot de passe ($MIN_PASSWORD caractères min.)") },
            singleLine = true, modifier = Modifier.fillMaxWidth(),
            visualTransformation = PasswordVisualTransformation(),
        )
        Button(onClick = { c.confirmPasswordReset(password) }, enabled = password.length >= MIN_PASSWORD && !c.accountBusy) {
            Text("Enregistrer le mot de passe")
        }
        AccountMessage(c)
    }
}

@Composable
private fun AccountMessage(c: AppController) {
    c.accountMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
}
