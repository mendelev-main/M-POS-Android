package com.mendelev.mpos.data.local

import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.smartx.SmartXEvidence
import com.mendelev.mpos.smartx.SmartXTarget
import org.json.JSONObject

internal data class SmartXAttempt(
    val operationId: String,
    val target: SmartXTarget,
    val amount: Long,
    val evidence: SmartXEvidence? = null,
    val method: String = "card",
    val saleFailure: String? = null,
    val hasPaymentEvidence: Boolean = false,
    val splitPartId: Long? = null,
    val chequeId: String? = null
) {
    fun json(): JSONObject = target.json().put("operationId", operationId).put("amount", amount).put("method", method).put("saleFailure", saleFailure)
        .also { if (hasPaymentEvidence) it.put("hasPaymentEvidence", true) }
        .put("splitPartId", splitPartId).put("chequeId", chequeId)
        .also { j -> evidence?.let {
            j.put("uid", it.uid).put("receipt", it.receipt).put("rrn", it.rrn)
        } }

    companion object {
        const val FIELD = "smartx"
        fun from(payload: JSONObject): SmartXAttempt? = if (!payload.has(FIELD)) null else payload.getJSONObject(FIELD).let { j ->
            SmartXAttempt(j.getString("operationId"), SmartXTarget.fromJson(j),
                j.getLong("amount"), if (!j.has("uid")) null else SmartXEvidence(j.getString("uid"), j.getString("receipt"),
                    j.optString("rrn").takeIf { it.isNotBlank() }), j.optString("method","card"),
                j.optString("saleFailure").takeIf { it.isNotBlank() }, j.optBoolean("hasPaymentEvidence"),
                if (j.has("splitPartId")) j.getLong("splitPartId") else null,
                j.optString("chequeId").takeIf { it.isNotBlank() })
        }
    }
}

internal class SmartXCheckout(private val db: CatalogDatabase) {
    suspend fun load(): SmartXAttempt? = db.workspace().document("checkout")?.let { SmartXAttempt.from(JSONObject(it.payload)) }

    suspend fun requireNone() {
        check(db.inTransaction())
        if (load() != null) throw CatalogFailure("smartx", "Сначала проверьте результат оплаты картой в окне оплаты")
    }

    /** Updates metadata without replacing the checkout inputs or changing the sale's replay identity. */
    suspend fun replace(expected: SmartXAttempt?, next: SmartXAttempt?) {
        check(db.inTransaction())
        val doc = requireNotNull(db.workspace().document("checkout"))
        val json = JSONObject(doc.payload)
        check(!json.optBoolean("discarded") && SmartXAttempt.from(json) == expected)
        if (next == null) json.remove(SmartXAttempt.FIELD) else json.put(SmartXAttempt.FIELD, next.json())
        db.workspace().put(doc.copy(payload = json.toString()))
    }
}
