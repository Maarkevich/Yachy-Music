package com.mochyy.mochymusic.module.yandexmusic

import com.mochyy.mochymusic.module.AccountState
import com.mochyy.mochymusic.module.yandexmusic.YandexApiClient.Companion.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull

/** Fetches and validates Yandex Music account and Yandex Plus subscription status. */
class YandexAccountRepository(
    private val api: YandexApiClient,
    private val auth: YandexAuthManager,
) {
    fun fetchStatus(): YandexApiResult<YandexAccountStatus> {
        return when (val res = api.getJson("/account/status")) {
            is YandexApiResult.Ok -> {
                val root = res.data as? JsonObject
                    ?: return YandexApiResult.HttpError(500, "Malformed /account/status response")
                val account = root["account"] as? JsonObject
                    ?: return YandexApiResult.Unauthorized("Account object missing in /account/status")
                val uid = (account["uid"] as? JsonPrimitive)?.longOrNull
                    ?: return YandexApiResult.Unauthorized("Missing account uid")
                val login = account.str("login").orEmpty()
                val displayName = account.str("displayName")?.takeIf { it.isNotBlank() }
                    ?: account.str("fullName")?.takeIf { it.isNotBlank() }
                    ?: login.ifBlank { "Yandex ID" }
                val fullName = account.str("fullName")?.takeIf { it.isNotBlank() }
                val region = (account["region"] as? JsonPrimitive)?.content
                val avatarUrl = YandexImageProvider.avatarUrl(account.str("avatarId"))

                val plusObj = root["plus"] as? JsonObject
                val hasPlusFlag = (plusObj?.get("hasPlus") as? JsonPrimitive)?.booleanOrNull == true
                val subscriptionObj = root["subscription"] as? JsonObject
                val hasAutoSub = (subscriptionObj?.get("autoRenewable") as? JsonArray)?.isNotEmpty() == true
                val hasNonAutoSub = (subscriptionObj?.get("nonAutoRenewableRemainder") as? JsonObject)
                    ?.let { (it["days"] as? JsonPrimitive)?.longOrNull ?: 0L }
                    ?.let { it > 0L } == true
                val hasPlus = hasPlusFlag || hasAutoSub || hasNonAutoSub
                val planLabel = if (hasPlus) "Yandex Plus" else "Free"

                val status = YandexAccountStatus(
                    uid = uid,
                    login = login,
                    displayName = displayName,
                    fullName = fullName,
                    avatarUrl = avatarUrl,
                    hasPlus = hasPlus,
                    subscriptionLabel = planLabel,
                    region = region,
                )
                auth.saveAccountStatus(status)
                YandexApiResult.Ok(status)
            }
            is YandexApiResult.Unauthorized -> res
            is YandexApiResult.HttpError -> res
            is YandexApiResult.NetworkError -> res
        }
    }

    fun verifyAccount(): AccountState {
        if (auth.accessToken == null) return AccountState.SignedOut
        return when (val res = fetchStatus()) {
            is YandexApiResult.Ok -> auth.accountState()
            is YandexApiResult.Unauthorized -> AccountState.Expired(res.message)
            is YandexApiResult.HttpError -> auth.accountState()
            is YandexApiResult.NetworkError -> auth.accountState()
        }
    }
}
