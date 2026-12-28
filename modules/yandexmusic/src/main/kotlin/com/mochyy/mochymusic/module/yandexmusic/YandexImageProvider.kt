package com.mochyy.mochymusic.module.yandexmusic

/** Resolves Yandex Music cover templates ("avatars.yandex.net/.../%%") and Yandex ID avatar URLs. */
object YandexImageProvider {

    const val SIZE_SMALL = "200x200"
    const val SIZE_MEDIUM = "400x400"
    const val SIZE_LARGE = "600x600"
    const val SIZE_XL = "1000x1000"

    fun coverUrl(rawUri: String?, size: String = SIZE_LARGE): String? {
        val trimmed = rawUri?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val normalized = when {
            trimmed.startsWith("https://") -> trimmed
            trimmed.startsWith("http://") -> "https://" + trimmed.removePrefix("http://")
            trimmed.startsWith("//") -> "https:$trimmed"
            else -> "https://$trimmed"
        }
        return if ("%%" in normalized) {
            normalized.replace("%%", size)
        } else {
            normalized
        }
    }

    fun avatarUrl(avatarId: String?): String? {
        val clean = avatarId?.trim()?.takeIf { it.isNotEmpty() && it != "0/0-0" } ?: return null
        return if (clean.startsWith("http://") || clean.startsWith("https://")) {
            clean.replaceFirst("http://", "https://")
        } else {
            "https://avatars.yandex.net/get-yapic/$clean/islands-200"
        }
    }
}
