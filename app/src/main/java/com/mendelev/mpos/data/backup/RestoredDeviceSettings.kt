package com.mendelev.mpos.data.backup

import android.content.Context
import android.util.AtomicFile
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.data.recovery.AppDataset
import com.mendelev.mpos.domain.backup.WebSettingsMapping
import com.mendelev.mpos.backend.*
import com.mendelev.mpos.telegram.*
import org.json.JSONObject
import org.json.JSONArray
import java.io.File

/** Roll forward before opening application UI. An interrupted apply has no marker and is repeated. */
internal object RestoredDeviceSettings {
    private fun marker(c: Context)=File(c.noBackupFilesDir,"restored-settings-applied-"+AppDataset.paths(c).id)
    private fun write(file: File,bytes: ByteArray) {
        file.parentFile?.mkdirs();val a=AtomicFile(file);val out=a.startWrite()
        try {out.write(bytes);a.finishWrite(out)} catch(e:Exception) {a.failWrite(out);throw e}
    }
    suspend fun apply(context: Context,db: CatalogDatabase=CatalogDatabase.get(context)) {
        if(marker(context).exists()) return
        val raw=db.workspace().document(WebSettingsMapping.DEVICE)?.payload ?: return
        WebSettingsMapping.validate(raw)
        val j=WebSettingsMapping.decode(raw)
        val backend=WebSettingsMapping.backend(j,AppDataset.paths(context).id)
        val telegram=WebSettingsMapping.telegram(j).let {it.copy(receivingDataset=if(it.receivingTtn) AppDataset.paths(context).id else "")}
        val printers=WebSettingsMapping.printers(j)
        write(File(context.noBackupFilesDir,"backend-settings-v1.enc"),TelegramKeystoreCipher("mpos.backend.settings.v1").encrypt(BackendSettingsCodec.encode(backend).toByteArray()))
        BackendSettingsStore(File(context.noBackupFilesDir,"backend-settings-v1.enc"),TelegramKeystoreCipher("mpos.backend.settings.v1")) {false}.refreshState()
        write(File(context.noBackupFilesDir,"telegram-settings-v1.enc"),TelegramKeystoreCipher().encrypt(TelegramSettingsCodec.encode(telegram).toByteArray()))
        val runtime=db.workspace().documentsByPrefix(NativeRuntimeSnapshot.PREFIX)
        if(runtime.isNotEmpty()) NativeRuntimeSnapshot.restore(context,runtime.associate {it.id to it.payload})
        else if(backend.url.isNotBlank() && backend.deviceKey.isNotBlank()) {
            val state=JSONObject().put("version",1).put("availabilityRevision",0).put("overload",j.optBoolean("demandOverload"))
            write(File(context.noBackupFilesDir,"backend-publication-${backend.target()}-${backend.datasetId}.enc"),TelegramKeystoreCipher("mpos.backend.publication.v1").encrypt(state.toString().toByteArray()))
        }
        PrinterSettingsStore(File(context.filesDir,"printer-configurations-v1.json")) {false}.restore(printers)
        check(context.getSharedPreferences("mpos-appearance",Context.MODE_PRIVATE).edit().putString("theme",j.getString("theme")).commit())
        write(marker(context),byteArrayOf(1))
    }
    /** Capture current edited settings in native backups, without mutating the active DB. */
    fun capture(context: Context,base: String?=null): String {
        val j=base?.let(WebSettingsMapping::decode) ?: JSONObject().put("version",1).put("source","native")
            .put("company",JSONObject()).put("telegram",JSONObject()).put("network",JSONObject())
            .put("printerSettings",JSONObject()).put("printer",JSONObject())
        j.put("theme",context.getSharedPreferences("mpos-appearance",Context.MODE_PRIVATE).getString("theme","light"))
        val backend=BackendSettingsStore(File(context.noBackupFilesDir,"backend-settings-v1.enc"),TelegramKeystoreCipher("mpos.backend.settings.v1")) {false}.read()
        j.put("backendNative",JSONObject(BackendSettingsCodec.encode(backend)))
        j.put("demandOverload",if(backend.url.isNotBlank() && backend.deviceKey.isNotBlank()) BackendPublication(context).demand(backend) else false)
        val telegram=TelegramSettingsStore(File(context.noBackupFilesDir,"telegram-settings-v1.enc"),TelegramKeystoreCipher()) {false}.read()
        j.put("telegramNative",JSONObject(TelegramSettingsCodec.encode(telegram)))
        // openRead recovers AtomicFile .bak; absent settings must clear stale imported values.
        val printers=PrinterSettingsStore(File(context.filesDir,"printer-configurations-v1.json")) {false}.portableSnapshot()
        j.put("printersNative",JSONArray(printers))
        return WebSettingsMapping.envelope(j).also(WebSettingsMapping::validate)
    }
}
