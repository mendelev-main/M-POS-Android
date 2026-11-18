package com.mendelev.mpos.feature.access

import android.content.Context
import com.mendelev.mpos.core.access.Administration
import com.mendelev.mpos.telegram.*
import com.mendelev.mpos.data.recovery.AppDataset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/** Manual one-shot delivery. Never starts report workers or persists a code. */
class TemporaryAdminAccess internal constructor(private val load:()->Pair<TelegramSettings,String>,
    private val session:com.mendelev.mpos.core.access.AdminSession=Administration.session,
    private val transport:TelegramTransport=TelegramHttpTransport()) {
    constructor(context:Context):this({target(context.applicationContext)})
    companion object {private fun target(context:Context): Pair<TelegramSettings,String> {
        check(AppDataset.runtime.blocking.value==null) {"Дождитесь завершения восстановления"}
        val dataset=AppDataset.paths(context).id
        val settings=TelegramSettingsStore(File(context.noBackupFilesDir,"telegram-settings-v1.enc"),TelegramKeystoreCipher(),{dataset}) {false}.read()
        require(settings.botToken.isNotBlank() && Regex("[1-9][0-9]*").matches(settings.ownerChatId)) {"В Telegram не настроен владелец"}
        val binding=MessageDigest.getInstance("SHA-256").digest("$dataset|${settings.revision}|${settings.botToken}|${settings.ownerChatId}".toByteArray()).joinToString("") {"%02x".format(it)}
        return settings.copy(chatId=settings.ownerChatId,threadId="") to binding
    }
    }
    suspend fun available()=withContext(Dispatchers.IO) {runCatching {load();true}.getOrDefault(false)}
    suspend fun request()=withContext(Dispatchers.IO) {
        val (settings,binding)=load()
        session.requestTemporaryCode(binding) {code->
            transport.send(settings,TelegramMessage("🔐 Временный доступ M-POS\nКод: <code>${code.concatToString()}</code>\nОднократный вход в течение 5 минут. Ограниченная сессия — 30 минут."))
            check(load().second==binding) {"Настройки изменились. Запросите новый код"}
        }
    }
    suspend fun login(code:CharArray):Boolean=try {withContext(Dispatchers.IO) {session.loginTemporary(code,load().second)}} finally {code.fill('\u0000')}
}
