package app.toque.editeur

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.selected
import org.jetbrains.compose.web.dom.A
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H1
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Option
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Select
import org.jetbrains.compose.web.dom.Text

@Composable
fun SettingsScreen(app: AppState) {
    var settings by remember { mutableStateOf<WebSettings?>(null) }
    var loadError by remember { mutableStateOf("") }

    // Cookidoo state
    var ckEmail by remember { mutableStateOf("") }
    var ckPassword by remember { mutableStateOf("") }
    var ckRegion by remember { mutableStateOf("fr") }
    var ckBusy by remember { mutableStateOf(false) }
    var ckError by remember { mutableStateOf("") }

    // Spotify state
    var spClientId by remember { mutableStateOf("") }
    var spAuth by remember { mutableStateOf<SpotifyAuthStartResponse?>(null) }
    var spCallback by remember { mutableStateOf("") }
    var spBusy by remember { mutableStateOf(false) }
    var spError by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        try {
            val s = Api.settings()
            settings = s
            ckEmail = s.cookidoo.email
            ckRegion = s.cookidoo.region.ifBlank { "fr" }
            spClientId = s.spotify.clientId
        } catch (e: Throwable) {
            loadError = e.message ?: ""
        }
    }

    // Poll while Spotify auth is pending so phone-IP callback auto-completes the card.
    LaunchedEffect(spAuth, settings?.spotify?.loggedIn) {
        if (spAuth != null && settings?.spotify?.loggedIn == false) {
            while (spAuth != null && settings?.spotify?.loggedIn == false) {
                delay(2500)
                try {
                    val fresh = Api.settings()
                    settings = fresh
                    if (fresh.spotify.loggedIn) {
                        spAuth = null
                        spCallback = ""
                        spError = ""
                        app.message(tr("Connecté à Spotify : %s", fresh.spotify.user))
                    }
                } catch (_: Throwable) {
                }
            }
        }
    }

    Div({ classes(S.header) }) {
        H1({ classes(S.title) }) { Text(tr("Réglages")) }
        PillButton(tr("Mes recettes"), Icon.BACK, "ghost") { app.go("#/") }
    }

    if (loadError.isNotEmpty()) P({ classes(S.error) }) { Text(loadError) }
    val st = settings ?: run {
        if (loadError.isEmpty()) P({ classes(S.muted) }) { Text(tr("Chargement…")) }
        return
    }

    if (st.cookidoo.supported) {
        val ck = st.cookidoo
        Div({ classes(S.card) }) {
            Div({ classes(S.row); style { property("margin-bottom", "8px") } }) {
                Icon.Show(Icon.COOKIDOO, 24)
                H2({ style { property("margin", "0") } }) { Text(tr("Cookidoo")) }
            }
            if (ck.loggedIn) {
                Div({ classes(S.row); style { property("margin-top", "8px") } }) {
                    Chip(tr("Connecté : %s (%s)", ck.user, ck.region.uppercase()), "ok", Icon.CHECK)
                    Div({ classes(S.grow) }) {}
                    PillButton(tr("Déconnexion"), Icon.LOGOUT, "ghost", enabled = !ckBusy) {
                        ckBusy = true
                        ckError = ""
                        app.scope.launch {
                            try {
                                val updated = Api.cookidooLogout()
                                settings = settings?.copy(cookidoo = updated)
                            } catch (e: Throwable) {
                                ckError = e.message ?: tr("Erreur Cookidoo")
                            }
                            ckBusy = false
                        }
                    }
                }
            } else {
                P({ classes(S.muted) }) { Text(tr("Non connecté à Cookidoo")) }
                Div({ style { property("display", "grid"); property("gap", "12px"); property("margin-top", "12px") } }) {
                    if (ck.regions.isNotEmpty()) {
                        Field(tr("Région")) {
                            Select({
                                classes(S.input)
                                onChange { e -> e.value?.let { ckRegion = it } }
                            }) {
                                ck.regions.forEach { r ->
                                    Option(r.code, attrs = { if (r.code == ckRegion) selected() }) {
                                        Text(r.label)
                                    }
                                }
                            }
                        }
                    }
                    Field(tr("E-mail Cookidoo")) {
                        Input(InputType.Email) {
                            classes(S.input)
                            attr("autocomplete", "username")
                            value(ckEmail)
                            onInput { ckEmail = it.value; ckError = "" }
                        }
                    }
                    Field(tr("Mot de passe Cookidoo")) {
                        Input(InputType.Password) {
                            classes(S.input)
                            attr("autocomplete", "current-password")
                            value(ckPassword)
                            onInput { ckPassword = it.value; ckError = "" }
                        }
                    }
                }
                if (ckError.isNotEmpty()) P({ classes(S.error) }) { Text(ckError) }
                Div({ style { property("margin-top", "14px") } }) {
                    PillButton(
                        if (ckBusy) tr("Connexion à Cookidoo…") else tr("Se connecter"),
                        Icon.CHECK,
                        "primary",
                        enabled = ckEmail.isNotBlank() && ckPassword.isNotBlank() && !ckBusy,
                    ) {
                        ckBusy = true
                        ckError = ""
                        app.scope.launch {
                            try {
                                val updated = Api.cookidooLogin(ckEmail.trim(), ckPassword, ckRegion)
                                ckPassword = ""
                                settings = settings?.copy(cookidoo = updated)
                                app.message(tr("Connecté à Cookidoo : %s", updated.user))
                            } catch (e: Throwable) {
                                ckError = e.message ?: tr("Erreur Cookidoo")
                            }
                            ckBusy = false
                        }
                    }
                }
            }
        }
    }

    if (st.spotify.supported) {
        val sp = st.spotify
        Div({ classes(S.card) }) {
            Div({ classes(S.row); style { property("margin-bottom", "8px") } }) {
                Icon.Show(Icon.SPOTIFY, 24)
                H2({ style { property("margin", "0") } }) { Text(tr("Spotify")) }
            }
            if (sp.loggedIn) {
                Div({ classes(S.row); style { property("margin-top", "8px") } }) {
                    Chip(tr("Connecté : %s", sp.user), "ok", Icon.CHECK)
                    Div({ classes(S.grow) }) {}
                    PillButton(tr("Déconnexion"), Icon.LOGOUT, "ghost", enabled = !spBusy) {
                        spBusy = true
                        spError = ""
                        app.scope.launch {
                            try {
                                val updated = Api.spotifyLogout()
                                spAuth = null
                                spCallback = ""
                                settings = settings?.copy(spotify = updated)
                            } catch (e: Throwable) {
                                spError = e.message ?: tr("Erreur Spotify")
                            }
                            spBusy = false
                        }
                    }
                }
            } else {
                P({ classes(S.muted) }) {
                    Text(tr("Contrôlez Spotify Connect depuis le robot (nécessite Spotify Premium et votre propre Client ID sur developer.spotify.com/dashboard)."))
                }
                Div({ style { property("display", "grid"); property("gap", "12px"); property("margin-top", "12px") } }) {
                    Field(tr("Client ID Spotify")) {
                        Input(InputType.Text) {
                            classes(S.input, S.mono)
                            attr("autocomplete", "off")
                            attr("spellcheck", "false")
                            value(spClientId)
                            onInput { spClientId = it.value; spError = "" }
                        }
                    }
                    P({ classes(S.hint, S.mono) }) { Text(tr("URI de redirection : %s", sp.redirectUri)) }
                }
                Div({ style { property("margin-top", "12px") } }) {
                    PillButton(
                        tr("Préparer la connexion"),
                        Icon.SPOTIFY,
                        if (spAuth == null) "primary" else null,
                        enabled = spClientId.isNotBlank() && !spBusy,
                    ) {
                        spBusy = true
                        spError = ""
                        app.scope.launch {
                            try {
                                spAuth = Api.spotifyAuthStart(spClientId.trim())
                            } catch (e: Throwable) {
                                spError = e.message ?: tr("Erreur Spotify")
                            }
                            spBusy = false
                        }
                    }
                }
                spAuth?.let { auth ->
                    Div({ style { property("margin-top", "16px"); property("display", "grid"); property("gap", "10px") } }) {
                        P({ classes(S.muted) }) {
                            Text(
                                tr(
                                    "Ouvrez le lien ci-dessous dans un nouvel onglet, connectez-vous à Spotify, puis collez l'URL de redirection (ou remplacez 127.0.0.1 par %s).",
                                    auth.localIp.ifBlank { "192.168.x.x" },
                                ),
                            )
                        }
                        Div({ classes(S.row) }) {
                            A(href = auth.authUrl, {
                                classes(S.btn, S.primary)
                                attr("target", "_blank")
                                attr("rel", "noopener noreferrer")
                            }) {
                                Icon.Show(Icon.SPOTIFY, 20)
                                Text(tr("Ouvrir la connexion Spotify"))
                            }
                        }
                        Field(tr("Coller l'URL de rappel ou le code…")) {
                            Input(InputType.Text) {
                                classes(S.input, S.mono)
                                attr("autocomplete", "off")
                                attr("spellcheck", "false")
                                value(spCallback)
                                onInput { spCallback = it.value; spError = "" }
                            }
                        }
                        Div {
                            PillButton(
                                if (spBusy) tr("Connexion à Spotify…") else tr("Valider"),
                                Icon.CHECK,
                                "primary",
                                enabled = spCallback.isNotBlank() && !spBusy,
                            ) {
                                spBusy = true
                                spError = ""
                                app.scope.launch {
                                    try {
                                        val updated = Api.spotifyAuthComplete(spCallback.trim())
                                        spAuth = null
                                        spCallback = ""
                                        settings = settings?.copy(spotify = updated)
                                        app.message(tr("Connecté à Spotify : %s", updated.user))
                                    } catch (e: Throwable) {
                                        spError = e.message ?: tr("Erreur Spotify")
                                    }
                                    spBusy = false
                                }
                            }
                        }
                    }
                }
                if (spError.isNotEmpty()) P({ classes(S.error) }) { Text(spError) }
            }
        }
    }
}
