package com.mendelev.mpos.scanner

import android.content.Context
import android.view.InputDevice
import android.view.KeyEvent

internal data class ScannerDevice(val descriptor: String, val name: String)

internal class ScannerInput private constructor(context: Context) {
    companion object {
        @Volatile private var instance: ScannerInput? = null
        fun get(context: Context) = instance ?: synchronized(this) {
            instance ?: ScannerInput(context.applicationContext).also { instance = it }
        }
    }

    private val store = context.getSharedPreferences("hid-product-scanners", Context.MODE_PRIVATE)
    private var configured = read()
    private val frames = mutableMapOf<Int, SkuScanFrame>()
    private var receiver: ((ScannerDevice, String) -> Unit)? = null
    private var enrollment = false

    private fun read() = store.all.mapNotNull { (id, name) ->
        (name as? String)?.let { ScannerDevice(id, it) }
    }.sortedBy { it.name }

    fun devices() = configured

    fun save(device: ScannerDevice?, remove: ScannerDevice? = null) {
        val edit = store.edit()
        device?.let { edit.putString(it.descriptor, it.name) }
        remove?.let { edit.remove(it.descriptor) }
        edit.apply()
        configured = read()
        frames.clear()
    }

    fun listen(enrolling: Boolean = false, callback: (ScannerDevice, String) -> Unit): () -> Unit {
        frames.clear()
        receiver = callback
        enrollment = enrolling
        return {
            if (receiver === callback) {
                receiver = null
                enrollment = false
                frames.clear()
            }
        }
    }

    fun clearFrame() = frames.clear()

    fun dispatch(event: KeyEvent, dialog: Boolean = false): Boolean {
        val device = event.device ?: return false
        val id = device.descriptor
        val registered = configured.any { it.descriptor == id }
        val learning = !dialog && enrollment && device.isExternal && !device.isVirtual &&
            device.supportsSource(InputDevice.SOURCE_KEYBOARD)
        if (!registered && !learning) return false
        val target = receiver
        if (dialog || target == null || event.action != KeyEvent.ACTION_DOWN || event.repeatCount != 0) return true
        val end = event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
        if (!end && event.unicodeChar == 0) return true
        val frame = frames.getOrPut(device.id) { SkuScanFrame() }
        val sku = frame.push(event.unicodeChar, event.eventTime, end)
        if (end) frames.remove(device.id)
        if (sku != null) target(ScannerDevice(id, device.name), sku)
        return true
    }
}
