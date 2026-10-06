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
import com.dan.airbxl.i18n.K

/**
 * Carte « Compte » des réglages. Le compte est facultatif : il sert à retrouver ses réglages sur
 * tous ses appareils (téléphone, ordinateur). Toute la logique est dans AppController / AccountApi ;
 * ici, seulement l'affichage des trois états : lien de réinitialisation ouvert, connecté, déconnecté.
 */
@Composable
fun AccountSection(c: AppController) {
    val t = LocalTr.current
    val email = c.accountEmail
    when {
        c.resetToken != null -> NewPasswordForm(c)
        email != null -> SectionCard(t(K.ACCOUNT_TITLE), t(K.ACCOUNT_SUBTITLE_LOGGED_IN)) {
            Text(t(K.ACCOUNT_LOGGED_IN_AS, email))
            LoggedInActions(c)
            AccountMessage(c)
        }
        else -> LoginForm(c)
    }
}

/** Mot de passe : mêmes bornes que le serveur (AuthService), pour un retour immédiat. */
private const val MIN_PASSWORD = 10

/**
 * Formulaire de connexion / création de compte. Les boutons ne s'activent qu'avec une adresse plausible
 * et un mot de passe assez long : l'utilisateur voit tout de suite ce qui manque, sans aller-retour serveur.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LoginForm(c: AppController) {
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val ready = email.contains('@') && password.length >= MIN_PASSWORD && !c.accountBusy
    val t = LocalTr.current

    SectionCard(t(K.ACCOUNT_TITLE), t(K.ACCOUNT_SUBTITLE_LOGGED_OUT)) {
        OutlinedTextField(
            value = email, onValueChange = { email = it.trim() }, label = { Text(t(K.ACCOUNT_EMAIL)) },
            singleLine = true, modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
        )
        OutlinedTextField(
            value = password, onValueChange = { password = it }, label = { Text(t(K.ACCOUNT_PASSWORD, MIN_PASSWORD)) },
            singleLine = true, modifier = Modifier.fillMaxWidth(),
            visualTransformation = PasswordVisualTransformation(),
            // Touche « OK » du clavier Android = se connecter. (Sur Compose Web, la touche Entrée ne
            // déclenche ni onDone ni les événements clavier du champ : vérifié en e2e, d'où le bouton.)
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (ready) c.login(email, password) }),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { c.login(email, password) }, enabled = ready) { Text(t(K.ACCOUNT_LOGIN)) }
            OutlinedButton(onClick = { c.register(email, password) }, enabled = ready) { Text(t(K.ACCOUNT_REGISTER)) }
            TextButton(onClick = { c.requestPasswordReset(email) }, enabled = email.contains('@') && !c.accountBusy) {
                Text(t(K.ACCOUNT_FORGOT))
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
    val t = LocalTr.current
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { c.logout() }, enabled = !c.accountBusy) { Text(t(K.ACCOUNT_LOGOUT)) }
        if (!confirmDelete) {
            TextButton(onClick = { confirmDelete = true }, enabled = !c.accountBusy) { Text(t(K.ACCOUNT_DELETE)) }
        } else {
            Button(onClick = { c.deleteAccount() }, enabled = !c.accountBusy) { Text(t(K.ACCOUNT_DELETE_CONFIRM)) }
            TextButton(onClick = { confirmDelete = false }) { Text(t(K.ACCOUNT_CANCEL)) }
        }
    }
}

/** Formulaire « nouveau mot de passe », affiché quand l'appli est ouverte par le lien reçu par e-mail. */
@Composable
private fun NewPasswordForm(c: AppController) {
    var password by remember { mutableStateOf("") }
    val t = LocalTr.current
    SectionCard(t(K.ACCOUNT_NEW_PASSWORD_TITLE), t(K.ACCOUNT_NEW_PASSWORD_SUBTITLE)) {
        OutlinedTextField(
            value = password, onValueChange = { password = it }, label = { Text(t(K.ACCOUNT_NEW_PASSWORD_FIELD, MIN_PASSWORD)) },
            singleLine = true, modifier = Modifier.fillMaxWidth(),
            visualTransformation = PasswordVisualTransformation(),
        )
        Button(onClick = { c.confirmPasswordReset(password) }, enabled = password.length >= MIN_PASSWORD && !c.accountBusy) {
            Text(t(K.ACCOUNT_NEW_PASSWORD_SAVE))
        }
        AccountMessage(c)
    }
}

/** Message de résultat de la dernière action de compte (succès ou erreur), discret, sous les boutons. */
@Composable
private fun AccountMessage(c: AppController) {
    c.accountMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
}
