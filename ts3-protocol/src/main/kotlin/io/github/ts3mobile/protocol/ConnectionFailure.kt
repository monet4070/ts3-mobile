package io.github.ts3mobile.protocol

import com.github.manevolent.ts3j.command.CommandException
import com.github.manevolent.ts3j.command.CommandProcessException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.TimeoutException

private const val TS3_ERROR_CLIENT_IS_ONLINE = 521
private const val TS3_ERROR_SERVER_MAXCLIENTS_REACHED = 770
private const val TS3_ERROR_CLIENT_INVALID_PASSWORD = 781
private const val TS3_ERROR_SERVER_INVALID_PASSWORD = 783
private const val TS3_ERROR_CONNECTION_LOST = 1797
private const val TS3_ERROR_MAX_CLONES_REACHED = 3329
private const val TS3_ERROR_CLIENT_BANNED = 3331

private val ERROR_ID_REGEX = Regex("""\bid=(\d+)\b""")

fun Throwable.connectionFailureCategory(): ConnectionFailureCategory {
    val visited = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
    var current: Throwable? = this
    var sawNetwork = false
    while (current != null && visited.add(current)) {
        if (current is CommandException) {
            return classifyServerError(current.errorId, current.message)
        }
        if (current is CommandProcessException) {
            val nested = current.cause as? CommandException
            if (nested != null) {
                return classifyServerError(nested.errorId, nested.message ?: current.message)
            }
            val parsedId = ERROR_ID_REGEX.find(current.message.orEmpty())?.groupValues?.getOrNull(1)?.toIntOrNull() ?: -1
            return classifyServerError(parsedId, current.message)
        }
        val msg = current.message?.lowercase().orEmpty()
        when {
            "too many clones" in msg || "max_clones" in msg || "3329" in msg -> return ConnectionFailureCategory.CLONES_LIMIT
            "banned" in msg || "3331" in msg -> return ConnectionFailureCategory.BANNED
            "invalid server password" in msg || "invalid password" in msg -> return ConnectionFailureCategory.AUTHENTICATION
            "server is full" in msg || "maxclients" in msg -> return ConnectionFailureCategory.SERVER_FULL
        }
        if (current is SocketTimeoutException ||
            current is ConnectException ||
            current is UnknownHostException ||
            current is NoRouteToHostException ||
            current is SocketException ||
            current is TimeoutException ||
            current is InterruptedException ||
            current is IOException
        ) {
            sawNetwork = true
        }
        current = current.cause
    }
    return if (sawNetwork) ConnectionFailureCategory.NETWORK else ConnectionFailureCategory.UNKNOWN
}

fun Throwable.isRetryableConnectionFailure(): Boolean {
    val category = connectionFailureCategory()
    return when (category) {
        ConnectionFailureCategory.AUTHENTICATION,
        ConnectionFailureCategory.SERVER_FULL,
        ConnectionFailureCategory.BANNED,
        ConnectionFailureCategory.PROTOCOL,
        -> false
        ConnectionFailureCategory.NETWORK,
        ConnectionFailureCategory.CLONES_LIMIT,
        -> true
        ConnectionFailureCategory.NONE,
        ConnectionFailureCategory.UNKNOWN,
        -> this is IOException || this is TimeoutException || this is InterruptedException
    }
}

fun Throwable.sanitizedFailureTypes(maxDepth: Int = 4): String {
    val visited = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
    val names = ArrayList<String>(maxDepth.coerceAtLeast(1))
    var current: Throwable? = this
    while (current != null && names.size < maxDepth && visited.add(current)) {
        val simpleName = current.javaClass.simpleName.ifEmpty { current.javaClass.name.substringAfterLast('.') }
        names.add(simpleName)
        current = current.cause
    }
    return names.joinToString(" <- ")
}

internal fun Throwable.serverErrorCode(): Int? {
    val visited = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
    var current: Throwable? = this
    while (current != null && visited.add(current)) {
        if (current is CommandException) return current.errorId
        if (current is CommandProcessException) {
            val parsed = ERROR_ID_REGEX.find(current.message.orEmpty())?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (parsed != null) return parsed
        }
        current = current.cause
    }
    return null
}

internal fun classifyServerError(
    errorId: Int,
    message: String?,
): ConnectionFailureCategory {
    val lower = message?.lowercase().orEmpty()
    return when {
        errorId == TS3_ERROR_MAX_CLONES_REACHED ||
            errorId == TS3_ERROR_CLIENT_IS_ONLINE ||
            "too many clones" in lower
        -> ConnectionFailureCategory.CLONES_LIMIT
        errorId == TS3_ERROR_CLIENT_BANNED || "banned" in lower -> ConnectionFailureCategory.BANNED
        errorId == TS3_ERROR_CLIENT_INVALID_PASSWORD ||
            errorId == TS3_ERROR_SERVER_INVALID_PASSWORD ||
            "invalid password" in lower ||
            "invalid server password" in lower
        -> ConnectionFailureCategory.AUTHENTICATION
        errorId == TS3_ERROR_SERVER_MAXCLIENTS_REACHED || "maxclients" in lower -> ConnectionFailureCategory.SERVER_FULL
        errorId == TS3_ERROR_CONNECTION_LOST -> ConnectionFailureCategory.NETWORK
        else -> ConnectionFailureCategory.PROTOCOL
    }
}
