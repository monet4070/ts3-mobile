package io.github.ts3mobile.app.settings

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

enum class ChatImagePreviewMode(val storageKey: String) {
    ALWAYS("always"),
    WIFI_ONLY("wifi_only"),
    MANUAL("manual"),
    ;

    companion object {
        fun fromStorageKey(value: String?): ChatImagePreviewMode = entries.firstOrNull { it.storageKey == value } ?: WIFI_ONLY
    }
}

internal object ChatImagePreviewPreferences {
    private const val PREFS_NAME = "ts3_chat_image_preview"
    private const val KEY_MODE = "mode"

    fun read(context: Context): ChatImagePreviewMode {
        val raw =
            try {
                context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_MODE, null)
            } catch (_: Exception) {
                null
            }
        return ChatImagePreviewMode.fromStorageKey(raw)
    }

    fun write(
        context: Context,
        mode: ChatImagePreviewMode,
    ) {
        try {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_MODE, mode.storageKey)
                .apply()
        } catch (_: Exception) {
            // Non-critical UI preference; fail closed to default on storage error.
        }
    }

    fun shouldAutoPreview(
        context: Context,
        mode: ChatImagePreviewMode = read(context),
    ): Boolean =
        when (mode) {
            ChatImagePreviewMode.ALWAYS -> true
            ChatImagePreviewMode.MANUAL -> false
            ChatImagePreviewMode.WIFI_ONLY -> isUnmeteredWifi(context)
        }

    internal fun isUnmeteredWifi(context: Context): Boolean =
        try {
            val manager = context.applicationContext.getSystemService(ConnectivityManager::class.java)
            val network = manager?.activeNetwork
            val caps = if (network != null) manager.getNetworkCapabilities(network) else null
            caps != null &&
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        } catch (_: Exception) {
            false
        }
}
