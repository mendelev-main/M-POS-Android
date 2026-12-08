package com.mendelev.mpos.scanner

import android.content.Context
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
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

    private val inputManager=checkNotNull(context.getSystemService(InputManager::class.java))
    private val store = context.getSharedPreferences("hid-product-scanners", Context.MODE_PRIVATE)
    private var configured = read()
    private val frames = mutableMapOf<Int, SkuScanFrame>()
    private var receiver: ((ScannerDevice, String) -> Unit)? = null
    private var enrollment = false
    private val handler=Handler(Looper.getMainLooper())
    private val timeouts=mutableMapOf<Int,Runnable>()
    private var problemReceiver: ((String) -> Unit)?=null

    fun listenForProblems(callback: (String) -> Unit): () -> Unit {
        problemReceiver=callback
        return {if(problemReceiver===callback) problemReceiver=null}
    }

    private fun read() = store.all.mapNotNull { (id, name) ->
        (name as? String)?.let { ScannerDevice(id, it) }
    }.sortedBy { it.name }

    fun devices() = configured

    private fun InputDevice.isScannerCandidate() = !isVirtual && descriptor.isNotBlank() &&
        supportsSource(InputDevice.SOURCE_KEYBOARD) && (isExternal || keyboardType==InputDevice.KEYBOARD_TYPE_ALPHABETIC)

    fun observeConnectedDevices(callback: (List<ScannerDevice>) -> Unit): () -> Unit {
        fun refresh() {
            callback(inputManager.inputDeviceIds.asIterable().mapNotNull {id->
                inputManager.getInputDevice(id)?.takeIf {it.isScannerCandidate()}?.let {ScannerDevice(it.descriptor,it.name)}
            }.distinctBy {it.descriptor}.sortedBy {it.name})
        }
        val listener=object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(deviceId: Int)=refresh()
            override fun onInputDeviceRemoved(deviceId: Int)=refresh()
            override fun onInputDeviceChanged(deviceId: Int)=refresh()
        }
        inputManager.registerInputDeviceListener(listener,handler)
        refresh()
        return {inputManager.unregisterInputDeviceListener(listener)}
    }

    fun save(device: ScannerDevice?, remove: ScannerDevice? = null) {
        val edit = store.edit()
        device?.let { edit.putString(it.descriptor, it.name) }
        remove?.let { edit.remove(it.descriptor) }
        edit.apply()
        configured = read()
        clearFrame()
    }

    fun listen(enrolling: Boolean = false, callback: (ScannerDevice, String) -> Unit): () -> Unit {
        clearFrame()
        receiver = callback
        enrollment = enrolling
        return {
            if (receiver === callback) {
                receiver = null
                enrollment = false
                clearFrame()
            }
        }
    }

    fun clearFrame() {
        timeouts.values.forEach(handler::removeCallbacks)
        timeouts.clear()
        frames.clear()
    }

    fun dispatch(event: KeyEvent, dialog: Boolean = false): Boolean {
        val device = event.device ?: return false
        val id = device.descriptor
        val registered = configured.any { it.descriptor == id }
        val learning = enrollment && device.isScannerCandidate()
        if (!registered && !learning) return false
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount != 0) return true
        val end = event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER ||
            event.keyCode == KeyEvent.KEYCODE_TAB
        if (!end && event.unicodeChar == 0) return true
        val deviceId=device.id
        timeouts.remove(deviceId)?.let(handler::removeCallbacks)
        val frame=frames.getOrPut(deviceId) {SkuScanFrame()}
        val hadInput=frame.hasInput
        val sku=frame.push(event.unicodeChar,event.eventTime,end)
        if(end) {
            frames.remove(deviceId)
            val target=receiver
            when {
                sku!=null && target!=null && (!dialog || learning) -> target(ScannerDevice(id,device.name),sku)
                sku!=null -> problemReceiver?.invoke("Для добавления товара откройте рабочую зону и закройте диалоги")
                hadInput -> problemReceiver?.invoke("Не удалось прочитать код полностью. Отсканируйте его ещё раз")
            }
        } else {
            val timeout=Runnable {
                frame.expire()
                timeouts.remove(deviceId)
                problemReceiver?.invoke("Сканер передал код без завершения. Установите суффикс Enter или Tab")
            }
            timeouts[deviceId]=timeout
            handler.postDelayed(timeout,700)
        }
        return true
    }
}
