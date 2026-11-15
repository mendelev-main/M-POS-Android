package com.mendelev.mpos.data.backup

import com.mendelev.mpos.core.access.AdminAuthorization
import com.mendelev.mpos.core.access.Administration
import kotlinx.coroutines.currentCoroutineContext
import kotlin.coroutines.AbstractCoroutineContextElement

/** Ephemeral operation-only override for restoring a backup created with a former password. */
internal class BackupPassword(val value: CharArray): AbstractCoroutineContextElement(Key) {
    companion object Key: kotlin.coroutines.CoroutineContext.Key<BackupPassword>
    override fun toString()="BackupPassword(REDACTED)"
}
internal suspend fun backupPassword(permit: AdminAuthorization): CharArray =
    currentCoroutineContext()[BackupPassword]?.value?.takeIf {it.isNotEmpty()}?.copyOf()
        ?: Administration.session.copyBackupCredential(permit)
