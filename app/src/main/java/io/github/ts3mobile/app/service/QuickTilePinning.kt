package io.github.ts3mobile.app.service

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import io.github.ts3mobile.app.R

internal enum class QuickTilePinOutcome {
    ADDED,
    ALREADY_ADDED,
    CANCELLED,
    UNAVAILABLE,
}

internal fun mapQuickTilePinResult(resultCode: Int): QuickTilePinOutcome =
    when (resultCode) {
        TILE_ADD_RESULT_ADDED -> QuickTilePinOutcome.ADDED
        TILE_ADD_RESULT_ALREADY_ADDED -> QuickTilePinOutcome.ALREADY_ADDED
        TILE_ADD_RESULT_NOT_ADDED -> QuickTilePinOutcome.CANCELLED
        else -> QuickTilePinOutcome.UNAVAILABLE
    }

internal fun requestAddQuickTile(
    context: Context,
    onResult: (QuickTilePinOutcome) -> Unit,
) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        onResult(QuickTilePinOutcome.UNAVAILABLE)
        return
    }
    val manager = context.getSystemService(StatusBarManager::class.java)
    if (manager == null) {
        onResult(QuickTilePinOutcome.UNAVAILABLE)
        return
    }
    runCatching {
        manager.requestAddTileService(
            ComponentName(context, Ts3QuickTileService::class.java),
            context.getString(R.string.quick_tile_label),
            Icon.createWithResource(context, R.drawable.ic_lucide_headphones),
            context.mainExecutor,
        ) { code ->
            onResult(mapQuickTilePinResult(code))
        }
    }.onFailure {
        onResult(QuickTilePinOutcome.UNAVAILABLE)
    }
}

internal const val TILE_ADD_RESULT_NOT_ADDED = 0
internal const val TILE_ADD_RESULT_ALREADY_ADDED = 1
internal const val TILE_ADD_RESULT_ADDED = 2
