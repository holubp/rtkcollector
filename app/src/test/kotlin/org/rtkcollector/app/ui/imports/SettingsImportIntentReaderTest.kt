package org.rtkcollector.app.ui.imports

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.rtkcollector.app.ui.SettingsImportOperation
import org.rtkcollector.app.ui.SettingsImportOutcome
import org.rtkcollector.app.profile.SecretStoreImportOutcome
import androidx.activity.ComponentActivity
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class SettingsImportIntentReaderTest {
    @Test fun `rotation and Activity finish cannot lose a late credential failure or admit a duplicate restore`() {
        val controller = org.robolectric.Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        try {
            val first = SettingsImportOperation
            first.confirm {
                entered.countDown()
                check(release.await(10, TimeUnit.SECONDS))
                SettingsImportOutcome(0, SecretStoreImportOutcome.ACTIVATION_FAILED)
            }
            main.idle()
            check(entered.await(5, TimeUnit.SECONDS))
            controller.recreate()
            controller.get().finish()
            controller.pause().stop().destroy()
            val next = SettingsImportOperation
            check(first === next && next.busy)
            next.confirm { error("duplicate restore") }
            release.countDown()
            val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (next.completed == null && System.nanoTime() < end) { main.idle(); Thread.sleep(10) }
            assertEquals(SecretStoreImportOutcome.ACTIVATION_FAILED, next.completed?.getOrThrow()?.secretStoreOutcome)
            val reopened = org.robolectric.Robolectric.buildActivity(ComponentActivity::class.java).setup()
            next.consumed(SecretStoreImportOutcome.ACTIVATION_FAILED.userMessage)
            check(!next.busy && next.completed == null)
            val notice = next.notice?.result as org.rtkcollector.app.profile.SettingsImportValidationResult.Invalid
            assertEquals(SecretStoreImportOutcome.ACTIVATION_FAILED.userMessage, notice.message)
            reopened.pause().stop().destroy()
        } finally { release.countDown(); SettingsImportOperation.consumed(null) }
    }

    @Test fun `provider refuses an expired backup even if activity cleanup never ran`() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val folder = context.cacheDir.resolve("settings-backups").apply { mkdirs() }
        val now = System.currentTimeMillis()
        for (created in listOf(now, now - 600_000)) {
            val name = org.rtkcollector.app.share.settingsBackupFileName(created, true)
            val file = folder.resolve(name)
            file.writeText("synthetic")
            try {
                val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                val provider = requireNotNull(org.robolectric.shadows.ShadowContentResolver.getProvider(uri))
                if (created == now) {
                    requireNotNull(provider.openFile(uri, "r")).close()
                } else {
                    kotlin.test.assertFailsWith<java.io.FileNotFoundException> { provider.openFile(uri, "r") }
                }
            } finally { file.delete() }
        }
    }

    @Test
    fun `extracts action view data uri`() {
        val uri = Uri.parse("content://example/settings.json")
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/json")

        assertEquals(uri, settingsImportUriFromIntent(intent))
    }

    @Test
    fun `extracts action send stream uri`() {
        val uri = Uri.parse("content://example/settings.json")
        val intent = Intent(Intent.ACTION_SEND)
            .setType("application/json")
            .putExtra(Intent.EXTRA_STREAM, uri)

        assertEquals(uri, settingsImportUriFromIntent(intent))
    }

    @Test
    fun `extracts action send clip data uri`() {
        val uri = Uri.parse("content://example/settings.json")
        val intent = Intent(Intent.ACTION_SEND)
            .setType("application/json")
            .apply {
                clipData = ClipData.newRawUri("settings", uri)
            }

        assertEquals(uri, settingsImportUriFromIntent(intent))
    }

    @Test
    fun `rejects unsupported uri schemes`() {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.test/settings.json"))
            .setType("application/json")

        assertNull(settingsImportUriFromIntent(intent))
    }

    @Test
    fun `rejects file uri imports`() {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("file:///sdcard/Download/settings.json"))
            .setType("application/json")

        assertNull(settingsImportUriFromIntent(intent))
    }

    @Test
    fun `ignores launcher intent`() {
        assertNull(settingsImportUriFromIntent(Intent(Intent.ACTION_MAIN)))
    }

    @Test
    fun `ignores action send without stream`() {
        assertNull(settingsImportUriFromIntent(Intent(Intent.ACTION_SEND).setType("application/json")))
    }
}
