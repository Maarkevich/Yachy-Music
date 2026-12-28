// Yandex ID OAuth 2.0 Device Flow sign-in form: no password ever enters Yachy Music.

package com.mochyy.mochymusic.ui.screens.settings.integrations.yandex

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.module.AccountState
import com.mochyy.mochymusic.module.yandexmusic.YandexDeviceCode
import com.mochyy.mochymusic.module.yandexmusic.YandexDevicePollResult
import com.mochyy.mochymusic.ui.screens.settings.integrations.discord.DiscordCard
import com.mochyy.mochymusic.ui.screens.settings.integrations.discord.DiscordCardTitle
import com.mochyy.mochymusic.ui.screens.settings.integrations.discord.DiscordColors
import com.mochyy.mochymusic.ui.screens.settings.integrations.discord.DiscordTextField
import com.mochyy.mochymusic.ui.theme.CircleShape
import com.mochyy.mochymusic.ui.theme.RoundedCornerShape
import com.mochyy.mochymusic.viewmodels.ModulesViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * OAuth 2.0 Device Flow sign-in for Yandex Music.
 * Users confirm login in their own system browser on Yandex ID — passwords are never entered in Yachy Music.
 */
@Composable
internal fun YandexSignInForm(
    @Suppress("UNUSED_PARAMETER") navController: NavController,
    modulesViewModel: ModulesViewModel,
    onConnected: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val serviceName = stringResource(R.string.yandex_music_name)

    var loadingCode by remember { mutableStateOf(false) }
    var deviceCode by remember { mutableStateOf<YandexDeviceCode?>(null) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var pollJob by remember { mutableStateOf<Job?>(null) }

    var showTokenFallback by rememberSaveable { mutableStateOf(false) }
    var tokenInput by rememberSaveable { mutableStateOf("") }
    var verifyingToken by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose { pollJob?.cancel() }
    }

    fun openVerificationBrowser(url: String) {
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.onFailure {
            Toast.makeText(context, url, Toast.LENGTH_LONG).show()
        }
    }

    fun copyUserCode(code: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("Yandex ID code", code))
        Toast.makeText(context, context.getString(R.string.yandex_code_copied), Toast.LENGTH_SHORT).show()
    }

    fun cancelFlow() {
        pollJob?.cancel()
        pollJob = null
        deviceCode = null
        statusMessage = null
        loadingCode = false
    }

    fun startDeviceFlow() {
        pollJob?.cancel()
        loadingCode = true
        errorMessage = null
        statusMessage = null
        pollJob = scope.launch {
            val codeResult = modulesViewModel.startYandexDeviceAuth()
            loadingCode = false
            val code = codeResult.getOrElse { e ->
                errorMessage = e.message ?: context.getString(R.string.yandex_auth_failed)
                return@launch
            }
            deviceCode = code
            statusMessage = context.getString(R.string.yandex_auth_waiting)
            copyUserCode(code.userCode)
            openVerificationBrowser(code.verificationUrl)

            var intervalMs = code.intervalSec.coerceIn(3, 15) * 1000L
            val deadline = System.currentTimeMillis() + code.expiresInSec * 1000L
            try {
                while (isActive && System.currentTimeMillis() < deadline) {
                    delay(intervalMs)
                    when (val outcome = modulesViewModel.pollYandexDeviceAuth(code.deviceCode)) {
                        YandexDevicePollResult.Pending -> Unit
                        YandexDevicePollResult.SlowDown -> intervalMs = (intervalMs + 5_000L).coerceAtMost(30_000L)
                        is YandexDevicePollResult.Authorized -> {
                            deviceCode = null
                            statusMessage = null
                            Toast.makeText(
                                context,
                                context.getString(R.string.module_signed_in, serviceName),
                                Toast.LENGTH_SHORT,
                            ).show()
                            onConnected()
                            return@launch
                        }
                        YandexDevicePollResult.Expired -> {
                            deviceCode = null
                            statusMessage = null
                            errorMessage = context.getString(R.string.yandex_auth_expired)
                            return@launch
                        }
                        YandexDevicePollResult.Denied -> {
                            deviceCode = null
                            statusMessage = null
                            errorMessage = context.getString(R.string.yandex_auth_denied)
                            return@launch
                        }
                        is YandexDevicePollResult.Error -> {
                            errorMessage = outcome.message
                        }
                    }
                }
                if (isActive) {
                    deviceCode = null
                    statusMessage = null
                    errorMessage = context.getString(R.string.yandex_auth_expired)
                }
            } catch (e: CancellationException) {
                throw e
            }
        }
    }

    DiscordCard {
        DiscordCardTitle(stringResource(R.string.yandex_sign_in_title))
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.yandex_sign_in_desc),
            color = DiscordColors.Secondary,
            fontSize = 12.sp,
            lineHeight = 17.sp,
        )

        val activeCode = deviceCode
        if (activeCode != null) {
            Spacer(Modifier.height(14.dp))
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(DiscordColors.Field)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                Text(
                    text = stringResource(R.string.yandex_enter_code_label),
                    color = DiscordColors.Secondary,
                    fontSize = 12.sp,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = activeCode.userCode,
                    color = Color(0xFFFFCC00),
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    letterSpacing = 3.sp,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = activeCode.verificationUrl,
                    color = DiscordColors.Secondary,
                    fontSize = 12.sp,
                )
                Spacer(Modifier.height(12.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .height(40.dp)
                            .clip(CircleShape)
                            .background(Color.White)
                            .clickable { openVerificationBrowser(activeCode.verificationUrl) },
                    ) {
                        Text(
                            text = stringResource(R.string.yandex_open_browser),
                            color = Color.Black,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .height(40.dp)
                            .clip(CircleShape)
                            .background(DiscordColors.FieldSelected)
                            .clickable { copyUserCode(activeCode.userCode) },
                    ) {
                        Text(
                            text = stringResource(R.string.yandex_copy_code),
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = Color(0xFFFFCC00),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = statusMessage ?: stringResource(R.string.yandex_auth_waiting),
                        color = DiscordColors.Secondary,
                        fontSize = 12.sp,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.yt_sync_cancel),
                    color = Color(0xFFFF6961),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable { cancelFlow() }
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }
        } else {
            Spacer(Modifier.height(12.dp))
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .clip(CircleShape)
                    .background(if (loadingCode) DiscordColors.FieldSelected else Color(0xFFFFCC00))
                    .clickable(enabled = !loadingCode) { startDeviceFlow() },
            ) {
                if (loadingCode) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = Color.White,
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = stringResource(R.string.yandex_requesting_code),
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                } else {
                    Text(
                        text = stringResource(R.string.yandex_sign_in_button),
                        color = Color.Black,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }

        errorMessage?.let { err ->
            Spacer(Modifier.height(10.dp))
            Text(
                text = err,
                color = Color(0xFFFF6961),
                fontSize = 12.sp,
                lineHeight = 16.sp,
            )
        }

        Spacer(Modifier.height(12.dp))
        Text(
            text = stringResource(
                if (showTokenFallback) R.string.yandex_hide_token_option else R.string.yandex_use_token_option,
            ),
            color = DiscordColors.Secondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
                .clickable { showTokenFallback = !showTokenFallback }
                .padding(vertical = 4.dp),
        )

        if (showTokenFallback) {
            Spacer(Modifier.height(8.dp))
            DiscordTextField(
                value = tokenInput,
                onValueChange = { tokenInput = it; errorMessage = null },
                hint = stringResource(R.string.yandex_token_hint),
            )
            Spacer(Modifier.height(10.dp))
            val canSubmitToken = !verifyingToken && tokenInput.trim().length >= 16
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(42.dp)
                    .clip(CircleShape)
                    .background(if (canSubmitToken) Color.White else DiscordColors.Field)
                    .clickable(enabled = canSubmitToken) {
                        verifyingToken = true
                        errorMessage = null
                        scope.launch {
                            val result = modulesViewModel.connectYandexWithToken(tokenInput.trim())
                            verifyingToken = false
                            when (result) {
                                is AccountState.SignedIn -> {
                                    tokenInput = ""
                                    Toast.makeText(
                                        context,
                                        context.getString(R.string.module_signed_in, serviceName),
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                    onConnected()
                                }
                                is AccountState.Expired -> errorMessage = result.reason
                                AccountState.SignedOut -> errorMessage = context.getString(R.string.yandex_auth_failed)
                            }
                        }
                    },
            ) {
                if (verifyingToken) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = Color.Black,
                    )
                } else {
                    Text(
                        text = stringResource(R.string.yandex_token_connect_button),
                        color = if (canSubmitToken) Color.Black else DiscordColors.Secondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}
