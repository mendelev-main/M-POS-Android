package com.mendelev.mpos.backend

import android.util.AtomicFile
import com.mendelev.mpos.telegram.TelegramSecretCipher
import java.io.File
import java.lang.ref.WeakReference
import kotlinx.coroutines.flow.*

class BackendSettingsStore(file: File,private val cipher: TelegramSecretCipher,private val authorized: ()->Boolean) {
    companion object {
        private val lock=Any()
        private val feeds=mutableMapOf<String,WeakReference<MutableStateFlow<BackendSettingsState>>>()
        private fun path(file: File)=try {file.canonicalPath} catch(_:Exception) {file.absoluteFile.normalize().path}
        private fun existing(file: File): MutableStateFlow<BackendSettingsState>? {
            feeds.entries.removeAll {it.value.get()==null}
            return feeds[path(file)]?.get()
        }
    }
    private val atomic=AtomicFile(file)
    fun read(): BackendSettings=synchronized(lock) {
        if(!atomic.baseFile.exists() && !File(atomic.baseFile.path+".bak").exists()) return@synchronized BackendSettings()
        BackendSettingsCodec.decode(cipher.decrypt(atomic.openRead().use {it.readBytes()}).toString(Charsets.UTF_8))
    }
    /** One shared active feed per file; authoritative read() deliberately remains uncached. */
    fun observe(): StateFlow<BackendSettingsState> = synchronized(lock) {
        (existing(atomic.baseFile) ?: MutableStateFlow(loadState()).also {feeds[path(atomic.baseFile)]=WeakReference(it)}).asStateFlow()
    }
    /** Foreground admission and trusted restore reload once, never on a two-second timer. */
    fun refreshState(): StateFlow<BackendSettingsState> = synchronized(lock) {
        val flow=existing(atomic.baseFile)
        if(flow==null) observe() else {flow.value=loadState();flow.asStateFlow()}
    }
    private fun loadState()=try {BackendSettingsState(read())} catch(_:Exception) {BackendSettingsState(failed=true)}
    fun save(input: BackendSettings): BackendSettings=synchronized(lock) {
        check(authorized()) {"Войдите в администрирование"}
        val valid=input.validated()
        check(read().revision==valid.revision) {"Настройки backend изменились. Откройте окно заново"}
        val saved=valid.copy(revision=Math.addExact(valid.revision,1))
        val bytes=cipher.encrypt(BackendSettingsCodec.encode(saved).toByteArray())
        val stream=atomic.startWrite()
        try {stream.write(bytes);atomic.finishWrite(stream)} catch(e:Exception) {atomic.failWrite(stream);throw e}
        existing(atomic.baseFile)?.value=BackendSettingsState(saved)
        saved
    }
}

/** Error states carry no raw exception, URL or credentials. */
data class BackendSettingsState(val settings: BackendSettings?=null,val failed: Boolean=false) {
    override fun toString()="BackendSettingsState(configured=${settings?.url?.isNotBlank()==true}, failed=$failed)"
}
