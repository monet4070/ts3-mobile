package io.github.ts3mobile.app.updates

import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

internal data class PendingUpdateInstall(val release: UpdateRelease, val sessionId: Int? = null)

internal interface UpdateInstallRecords {
    suspend fun read(): PendingUpdateInstall?

    suspend fun write(record: PendingUpdateInstall)

    suspend fun clear()
}

/** Private cache metadata for one user-initiated install; a null session means it awaits permission. */
internal class UpdateInstallPersistence(directory: File) : UpdateInstallRecords {
    private val file = AtomicFile(File(directory, "pending-install.json"))

    override suspend fun read(): PendingUpdateInstall? =
        withContext(Dispatchers.IO) {
            try {
                val json = JSONObject(file.openRead().bufferedReader().use { it.readText() })
                decode(json)
            } catch (_: FileNotFoundException) {
                null
            } catch (error: JSONException) {
                discardUnreadable(error)
            } catch (error: IllegalArgumentException) {
                discardUnreadable(error)
            } catch (error: IOException) {
                discardUnreadable(error)
            }
        }

    override suspend fun write(record: PendingUpdateInstall) =
        withContext(Dispatchers.IO) {
            val release = record.release
            val json =
                JSONObject().apply {
                    put("versionCode", release.versionCode)
                    put("versionName", release.versionName)
                    put("name", release.name)
                    put("publishedAt", release.publishedAt)
                    put("prerelease", release.prerelease)
                    put("minSdk", release.minSdk)
                    put("apkSha256", release.apkSha256)
                    put("certificates", JSONArray(release.certificates))
                    put("apkUrl", release.apkUrl)
                    put("pageUrl", release.pageUrl)
                    put("awaitingPermission", record.sessionId == null)
                    if (record.sessionId != null) put("sessionId", record.sessionId)
                }
            val output =
                try {
                    file.startWrite()
                } catch (error: IOException) {
                    throw storageAwareFailure(error)
                }
            try {
                output.write(json.toString().toByteArray(Charsets.UTF_8))
                output.fd.sync()
                file.finishWrite(output)
            } catch (error: IOException) {
                file.failWrite(output)
                throw storageAwareFailure(error)
            }
        }

    override suspend fun clear() = withContext(Dispatchers.IO) { file.delete() }

    private fun discardUnreadable(error: Exception): PendingUpdateInstall? {
        System.err.println("TS3_UPDATE: pending install record unreadable: ${error.javaClass.simpleName}")
        file.delete()
        return null
    }

    private fun decode(json: JSONObject): PendingUpdateInstall {
        val digest = json.getString("apkSha256")
        val signers = json.getJSONArray("certificates")
        require(digest.matches(sha256Pattern) && signers.length() in 1..4)
        val certificates = (0 until signers.length()).map { signers.getString(it).also { hash -> require(hash.matches(sha256Pattern)) } }
        val versionCode = json.getLong("versionCode").also { require(it in 1..Int.MAX_VALUE.toLong()) }
        val pageUrl = json.getString("pageUrl").also { require(isOfficialReleasePage(it)) }
        val apkUrl = json.getString("apkUrl").also { require(isTrustedUpdateRedirect(it)) }
        val sessionId = if (json.getBoolean("awaitingPermission")) null else json.getInt("sessionId").also { require(it >= 0) }
        val release =
            UpdateRelease(
                name = json.getString("name"),
                versionName = json.getString("versionName"),
                versionCode = versionCode,
                prerelease = json.getBoolean("prerelease"),
                publishedAt = json.getString("publishedAt"),
                pageUrl = pageUrl,
                apkUrl = apkUrl,
                notes = "",
                minSdk = json.getInt("minSdk").also { require(it in 1..10_000) },
                certificates = certificates.toSet(),
                apkSha256 = digest,
            )
        return PendingUpdateInstall(release, sessionId)
    }
}
