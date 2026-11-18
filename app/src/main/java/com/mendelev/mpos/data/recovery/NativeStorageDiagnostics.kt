package com.mendelev.mpos.data.recovery

import android.content.Context
import com.mendelev.mpos.core.access.AdminAuthorization
import com.mendelev.mpos.core.access.Administration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Opt-in diagnostics, never startup work. Does not open Room, initialize AppDataset, or decrypt settings.
 * Reports managed private files only (not SAF exports, code cache, APKs, external storage or Keystore).
 */
class NativeStorageDiagnostics(context: Context) {
    private val data = context.applicationContext.dataDir.canonicalFile.toPath()

    suspend fun inspect(expected: AdminAuthorization? = null): ManagedStorageReport =
        Administration.session.readAuthorized(expected,com.mendelev.mpos.core.access.AdminCapability.BACKUP) {
            withContext(Dispatchers.IO) {
                val coroutine = currentCoroutineContext()
                val permit = checkNotNull(coroutine[AdminAuthorization])
                val operations = StorageOperations.live.snapshot()
                val process = AppDataset.storageObservation()
                val report = StorageOwnershipInspector(mapOf(
                    StorageArea.FILES to data.resolve("files"),
                    StorageArea.DATABASES to data.resolve("databases"),
                    StorageArea.NO_BACKUP to data.resolve("no_backup"),
                    StorageArea.CACHE to data.resolve("cache"),
                ), process, AppDataset.runtime.processId, operations,
                    check = { coroutine.ensureActive(); permit.requireCurrent() }).inspect()
                val after = StorageOperations.live.snapshot()
                val processAfter = AppDataset.storageObservation()
                StorageOwnershipInspector.finish(report, operations, after, process, processAfter)
            }
        }
}
