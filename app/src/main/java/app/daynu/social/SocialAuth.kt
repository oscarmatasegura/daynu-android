package app.daynu.social

import android.content.Context
import android.util.Base64
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalAutofillManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.ClearCredentialException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import app.daynu.*
import app.daynu.R
import androidx.compose.ui.res.stringResource
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import java.security.MessageDigest
import java.security.SecureRandom

private enum class AuthMode { Login, Register, Verify, Recovery }

@Composable
internal fun SocialAuthScreen(client: SocialClient, busy: Boolean, run: SocialAction, onContinueOffline: () -> Unit) {
    val context = LocalContext.current
    val autofill = LocalAutofillManager.current
    var mode by remember { mutableStateOf(AuthMode.Login) }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    val address = email.trim()
    val registering = mode == AuthMode.Register
    val validAddress = android.util.Patterns.EMAIL_ADDRESS.matcher(address).matches()

    fun changeMode(next: AuthMode) {
        password = ""
        confirmation = ""
        code = ""
        mode = next
    }

    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        DaynuCard(
            modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth(),
            color = SurfaceLow,
            padding = 20.dp,
            spacing = 10.dp
        ) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Canvas(Modifier.size(width = 66.dp, height = 42.dp)) {
                        drawCircle(Gold, radius = 11.dp.toPx(), center = Offset(center.x, 13.dp.toPx()))
                        val horizon = Path().apply {
                            moveTo(2.dp.toPx(), size.height * .82f)
                            cubicTo(size.width * .44f, size.height * .52f,
                                size.width * .56f, size.height * 1.12f, size.width - 2.dp.toPx(), size.height * .82f)
                        }
                        drawPath(horizon, Lavender, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
                    }
                    Brand()
                }
            }
            Text(
                when (mode) {
                    AuthMode.Login -> stringResource(R.string.auth_welcome)
                    AuthMode.Register -> stringResource(R.string.auth_register_title)
                    AuthMode.Verify -> stringResource(R.string.auth_verify_title)
                    AuthMode.Recovery -> stringResource(R.string.auth_recovery_title)
                },
                Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.headlineMedium,
                color = Paper,
                textAlign = TextAlign.Center
            )
            when (mode) {
                AuthMode.Recovery -> RecoveryForm(client, null, busy, run, address) {}
                AuthMode.Verify -> {
                    Text(stringResource(R.string.auth_registration_hint, address), color = Muted)
                    CodeField(code, { code = it }, busy)
                    AuthButton(stringResource(R.string.auth_verify), !busy && code.length == 6) {
                        run { client.verifyRegistration(address, code) }
                    }
                    TextButton(onClick = { run { client.resendRegistration(address) } }, enabled = !busy) {
                        Text(stringResource(R.string.auth_resend))
                    }
                }
                else -> {
                    if (!registering) {
                        Text(stringResource(R.string.auth_tagline), Modifier.fillMaxWidth(), color = Muted, textAlign = TextAlign.Center)
                        Button(
                            onClick = { run { signInWithGoogle(context, client) } },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                            shape = DaynuPillShape,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFF4F1F9), contentColor = Color(0xFF20202A))
                        ) {
                            Image(painterResource(R.drawable.google_sign_in_mark), null, Modifier.size(20.dp))
                            Spacer(Modifier.width(10.dp))
                            Text(stringResource(R.string.auth_google), fontWeight = FontWeight.SemiBold)
                        }
                        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            HorizontalDivider(Modifier.weight(1f))
                            Text(stringResource(R.string.auth_or_email), Modifier.padding(horizontal = 10.dp), color = Muted)
                            HorizontalDivider(Modifier.weight(1f))
                        }
                    }
                    EmailField(email, { email = it }, busy, registering)
                    PasswordField(password, { password = it }, busy, stringResource(R.string.auth_password), registering)
                    if (registering) {
                        Text(stringResource(R.string.auth_min_password), color = Muted, fontSize = 13.sp)
                        PasswordField(confirmation, { confirmation = it }, busy, stringResource(R.string.auth_confirm_password), true)
                    } else {
                        TextButton(
                            onClick = { changeMode(AuthMode.Recovery) },
                            enabled = !busy, modifier = Modifier.align(Alignment.End)
                        ) { Text(stringResource(R.string.auth_forgot), color = Lavender) }
                    }
                    AuthButton(
                        if (registering) stringResource(R.string.auth_create) else stringResource(R.string.auth_login),
                        !busy && validAddress && if (registering) password.length >= 8 && password == confirmation else password.isNotEmpty()
                    ) {
                        run {
                            if (registering) {
                                client.register(address, password, context.getString(R.string.supported_locale))
                                changeMode(AuthMode.Verify)
                            } else {
                                client.signIn(address, password)
                                autofill?.commit()
                            }
                        }
                    }
                }
            }
            TextButton(
                onClick = { changeMode(if (mode == AuthMode.Login) AuthMode.Register else AuthMode.Login) },
                enabled = !busy, modifier = Modifier.align(Alignment.CenterHorizontally)
            ) { Text(if (mode == AuthMode.Login) stringResource(R.string.auth_register_action) else stringResource(R.string.auth_back_login), color = Lavender) }
            HorizontalDivider()
            TextButton(onClick = onContinueOffline, enabled = !busy, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text(stringResource(R.string.auth_offline), color = Muted)
            }
        }
    }
}

@Composable
internal fun RecoveryForm(
    client: SocialClient,
    account: SocialSession?,
    busy: Boolean,
    run: SocialAction,
    initialEmail: String = "",
    onSaved: () -> Unit
) {
    val autofill = LocalAutofillManager.current
    var email by remember { mutableStateOf(account?.email ?: initialEmail) }
    var sent by remember { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    val address = email.trim()

    if (account == null && !sent) EmailField(email, { email = it }, busy, false)
    if (!sent) {
        if (account != null) Text(stringResource(R.string.auth_delivery, address), color = Muted)
        AuthButton(stringResource(R.string.auth_send), !busy && android.util.Patterns.EMAIL_ADDRESS.matcher(address).matches()) {
            run { client.requestRecovery(address); sent = true }
        }
    } else {
        Text(stringResource(R.string.auth_recovery_hint, address), color = Muted)
        CodeField(code, { code = it }, busy)
        PasswordField(password, { password = it }, busy, stringResource(R.string.auth_new_password), true)
        PasswordField(confirmation, { confirmation = it }, busy, stringResource(R.string.auth_confirm_password), true)
        Text(stringResource(R.string.auth_min_password), color = Muted, fontSize = 13.sp)
        AuthButton(stringResource(R.string.auth_save_password), !busy && code.length == 6 && password.length >= 8 && password == confirmation) {
            run {
                client.resetPassword(address, code, password, account?.id)
                autofill?.commit()
                onSaved()
            }
        }
        TextButton(onClick = { run { client.requestRecovery(address); code = "" } }, enabled = !busy) {
            Text(stringResource(R.string.auth_another_code))
        }
    }
}

@Composable
private fun EmailField(value: String, change: (String) -> Unit, busy: Boolean, registering: Boolean) {
    OutlinedTextField(
        value, { change(it.take(254)) },
        modifier = Modifier.fillMaxWidth().semantics {
            contentType = ContentType.EmailAddress + if (registering) ContentType.NewUsername else ContentType.Username
        },
        enabled = !busy, singleLine = true, shape = RoundedCornerShape(14.dp),
        label = { Text(stringResource(R.string.auth_email)) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email)
    )
}

@Composable
private fun PasswordField(value: String, change: (String) -> Unit, busy: Boolean, label: String, isNew: Boolean) {
    var visible by remember { mutableStateOf(false) }
    OutlinedTextField(
        value, { change(it.take(256)) },
        modifier = Modifier.fillMaxWidth().semantics { contentType = if (isNew) ContentType.NewPassword else ContentType.Password },
        enabled = !busy, singleLine = true, shape = RoundedCornerShape(14.dp),
        label = { Text(label) },
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = { TextButton(onClick = { visible = !visible }, enabled = !busy) { Text(if (visible) stringResource(R.string.auth_hide) else stringResource(R.string.auth_show)) } },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
    )
}

@Composable
private fun CodeField(code: String, change: (String) -> Unit, busy: Boolean) {
    OutlinedTextField(
        code, { change(it.filter { digit -> digit in '0'..'9' }.take(6)) }, modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.auth_code)) },
        singleLine = true, enabled = !busy,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
    )
}

@Composable
private fun AuthButton(label: String, enabled: Boolean, action: () -> Unit) {
    DaynuPrimaryButton(action, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = enabled, shape = RoundedCornerShape(14.dp)) {
        Text(label, fontWeight = FontWeight.Bold)
    }
}

private suspend fun signInWithGoogle(context: Context, client: SocialClient) {
    val webClientId = BuildConfig.DAYNU_GOOGLE_WEB_CLIENT_ID
    if (webClientId.isBlank()) throw SocialError(0, context.getString(R.string.auth_google_unconfigured))
    val nonce = Base64.encodeToString(ByteArray(32).also(SecureRandom()::nextBytes),
        Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    val hash = MessageDigest.getInstance("SHA-256").digest(nonce.encodeToByteArray())
        .joinToString("") { "%02x".format(it) }
    val credential = requestGoogleCredential(context, webClientId, hash) ?: return
    client.signInWithGoogle(credential.idToken, nonce)
}

internal suspend fun requestGoogleCredential(
    context: Context,
    webClientId: String,
    nonce: String? = null
): GoogleIdTokenCredential? {
    val builder = GetSignInWithGoogleOption.Builder(webClientId)
    if (nonce != null) builder.setNonce(nonce)
    val option = builder.build()
    val credential = try {
        CredentialManager.create(context).getCredential(context, GetCredentialRequest(listOf(option))).credential
    } catch (_: GetCredentialCancellationException) {
        return null
    } catch (_: GetCredentialException) {
        throw SocialError(0, context.getString(R.string.auth_google_error))
    }
    if (credential !is CustomCredential || credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
        throw SocialError(0, context.getString(R.string.auth_google_invalid))
    }
    return try {
        GoogleIdTokenCredential.createFrom(credential.data)
    } catch (_: GoogleIdTokenParsingException) {
        throw SocialError(0, context.getString(R.string.auth_google_invalid))
    }
}

internal suspend fun clearGoogleCredentialState(context: Context) {
    try {
        CredentialManager.create(context).clearCredentialState(ClearCredentialStateRequest())
    } catch (_: ClearCredentialException) {
        // Local logout remains available if the provider cannot clear its state.
    }
}
