package com.mendelev.mpos.data.local

import androidx.room.withTransaction
import com.mendelev.mpos.domain.backup.WebSettingsMapping
import org.json.JSONObject

/** The terminal payload is retained with the shift. The separate queue contains only unsent reports. */
internal data class SmartXZReport(
    val payload: String,
    val shiftNumber: Long?,
    val company: List<String>,
    val taxNumber: String
) {
    fun json() = JSONObject().put("payload",payload).put("shiftNumber",shiftNumber)
        .put("company",org.json.JSONArray(company)).put("taxNumber",taxNumber)

    companion object {
        fun fromJson(j: JSONObject): SmartXZReport {
            val payload=j.getString("payload")
            val terminal=JSONObject(payload)
            require(payload.length<=128*1024 && terminal.getInt("resultCode")==200 &&
                terminal.getString("type")=="Z_REPORT" && terminal.getString("registerNumberSKO").isNotBlank())
            val names=j.getJSONArray("company")
            require(names.length()<=3)
            return SmartXZReport(payload,j.optLong("shiftNumber").takeIf {it>0},
                (0 until names.length()).map {names.getString(it).also {text->require(text.length<=500)}},
                j.getString("taxNumber").also {require(it.length<=100)})
        }
    }
}

internal class SmartXZReportStore(private val db: CatalogDatabase) {
    companion object {
        const val PREFIX="smartx-z-report:"
        const val QUEUE="smartx-z-outbox:"
        fun owns(id: String) = id.startsWith(PREFIX) || id.startsWith(QUEUE)
        fun destination(payload: String): String = JSONObject(payload).getString("destination")
            .also {require(it.matches(Regex("[a-f0-9]{64}")))}
    }

    suspend fun record(shiftId: String,attempt: RegisterAttempt,recipient: String?) {
        check(db.inTransaction())
        val raw=attempt.zReport ?: return
        val terminal=JSONObject(raw)
        check(terminal.getString("registerNumberSKO")==attempt.target.register)
        val company=db.workspace().document(WebSettingsMapping.COMPANY)
            ?.let {runCatching {JSONObject(it.payload)}.getOrNull()}
        fun companyText(key: String) = company?.takeUnless {it.isNull(key)}?.optString(key)?.trim().orEmpty()
        val names=listOf(companyText("legalName"),companyText("establishmentName"),
            companyText("address").ifBlank {companyText("deliveryAddress")})
            .filter {it.isNotBlank()}.distinct().map {it.take(500)}
        val snapshot=SmartXZReport(raw,attempt.terminalShiftNumber,names,
            companyText("unp").ifBlank {companyText("taxId")}.take(100))
        val encoded=snapshot.json()
        SmartXZReport.fromJson(encoded)
        db.workspace().put(WorkspaceDocument(PREFIX+shiftId,1,encoded.toString()))
        if (recipient!=null) {
            val pending=JSONObject().put("destination",recipient).toString()
            destination(pending)
            db.workspace().put(WorkspaceDocument(QUEUE+shiftId,1,pending))
        }
    }

    suspend fun find(shiftId: String): SmartXZReport? = db.workspace().document(PREFIX+shiftId)
        ?.let {SmartXZReport.fromJson(JSONObject(it.payload))}

    suspend fun pending(recipient: String): List<String> = db.workspace().documentsByPrefix(QUEUE)
        .filter {destination(it.payload)==recipient}.map {it.id.removePrefix(QUEUE)}

    suspend fun isPending(shiftId: String,recipient: String): Boolean =
        db.workspace().document(QUEUE+shiftId)?.let {destination(it.payload)==recipient}==true

    suspend fun sent(shiftId: String,recipient: String) = db.withTransaction {
        val key=QUEUE+shiftId
        val pending=db.workspace().document(key) ?: return@withTransaction
        if(destination(pending.payload)==recipient) db.workspace().delete(key)
    }
}
