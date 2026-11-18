package com.mendelev.mpos

import androidx.test.platform.app.InstrumentationRegistry
import com.mendelev.mpos.backend.*
import com.mendelev.mpos.telegram.TelegramSecretCipher
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class BackendSettingsFeedTest {
    private class Cipher: TelegramSecretCipher {
        var reads=0;var fail=false
        override fun encrypt(bytes: ByteArray): ByteArray {if(fail) error("injected");return bytes}
        override fun decrypt(bytes: ByteArray): ByteArray {reads++;return bytes}
    }
    @Test fun activeFeedIsSharedAndSuccessfulSavePublishesAfterDiskCommitOnly() {
        val file=File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,"feed-${UUID.randomUUID()}");val cipher=Cipher()
        try {
            fun store()=BackendSettingsStore(file,cipher) {true}
            val a=store();val saved=a.save(BackendSettings(url="https://example.org",deviceKey="fixture-only-key",datasetId="old"))
            val first=a.observe();val second=store().observe();assertEquals(1,cipher.reads)
            repeat(100) {assertEquals(saved,first.value.settings);assertEquals(saved,second.value.settings)}
            assertEquals(1,cipher.reads)
            val next=store().save(saved.copy(deviceName="Новое имя"));assertEquals(next,first.value.settings);assertEquals(next,second.value.settings)
            val bytes=file.readBytes();cipher.fail=true
            assertTrue(runCatching {store().save(next.copy(deviceName="Не записано"))}.isFailure)
            assertArrayEquals(bytes,file.readBytes());assertEquals(next,first.value.settings)
            cipher.fail=false;assertTrue(runCatching {store().save(saved)}.isFailure);assertEquals(next,first.value.settings)
        } finally {file.delete()}
    }
    @Test fun foregroundRefreshDetectsCorruptionAndTrustedRestoreReplacesEqualRevisionSettings() {
        val file=File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,"refresh-${UUID.randomUUID()}");val cipher=Cipher()
        try {
            val store=BackendSettingsStore(file,cipher) {true}
            val saved=store.save(BackendSettings(url="https://example.org",deviceKey="fixture-only-key",datasetId="old"));val flow=store.observe()
            file.writeText("broken");store.refreshState();assertTrue(flow.value.failed);assertNull(flow.value.settings)
            val restored=saved.copy(url="https://other.example.org",deviceKey="restored-fixture-key",datasetId="new")
            file.writeText(BackendSettingsCodec.encode(restored));BackendSettingsStore(file,cipher) {false}.refreshState()
            assertEquals(restored,flow.value.settings);assertFalse(flow.value.failed)
            assertFalse(flow.value.toString().contains(restored.deviceKey))
            file.writeText("broken-again");assertTrue(runCatching {store.read()}.isFailure) // No cached authority.
        } finally {file.delete()}
    }
}
