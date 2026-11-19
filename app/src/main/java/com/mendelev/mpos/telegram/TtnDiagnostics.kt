package com.mendelev.mpos.telegram

import kotlinx.coroutines.CancellationException

/** Stable support codes; never includes exception messages, credentials or document contents. */
internal enum class TtnStage(val code:String,val label:String) {
    SETTINGS("SETTINGS","Не удалось прочитать настройки Telegram"),
    READ("READ","Не удалось прочитать сохранённую накладную"),
    CALC("CALC","Не удалось подготовить строки накладной"),
    LAYOUT("LAYOUT","Не удалось разметить изображение накладной"),
    PAGE("PAGE","Не удалось создать страницу накладной"),
    QUEUE("QUEUE","Не удалось прочитать или сохранить журнал отправки")
}
internal inline fun <T> ttnStep(stage:TtnStage,block:()->T):T = try {block()}
catch(e:CancellationException) {throw e}
catch(e:TelegramFailure) {throw e}
catch(e:Exception) {
    val kind=when(e) {
        is org.json.JSONException->"JSON"
        is IllegalArgumentException->"VALUE"
        is java.io.IOException->"IO"
        is IllegalStateException->"STATE"
        else->"OTHER"
    }
    throw TelegramFailure("ТТН [${stage.code}/$kind]: ${stage.label}. Отправка не подтверждена")
}
