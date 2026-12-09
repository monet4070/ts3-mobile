package io.github.ts3mobile.app.updates

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class UpdateInstallPersistenceTest {
    @Test fun pendingReleaseSurvivesCreatingANewStoreAndRecordClearsWithoutAffectingApk() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val directory = Files.createTempDirectory(context.cacheDir.toPath(), "update-record-test").toFile()
            try {
                val release = updateUiRelease().copy(notes = "")
                val first = UpdateInstallPersistence(directory)
                first.write(PendingUpdateInstall(release))
                val second = UpdateInstallPersistence(directory)
                assertEquals(PendingUpdateInstall(release), second.read())
                second.write(PendingUpdateInstall(release, 42))
                assertEquals(PendingUpdateInstall(release, 42), first.read())
                val apk = updateApkFile(directory, release.apkSha256).apply { writeText("fixture") }
                first.clear()
                assertNull(second.read())
                assertTrue(apk.isFile)
                File(directory, "pending-install.json").writeText("broken json")
                assertNull(second.read())
                assertEquals(listOf(apk), directory.listFiles().orEmpty().toList())
            } finally {
                directory.deleteRecursively()
            }
        }
}
