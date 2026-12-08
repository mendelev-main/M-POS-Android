package com.mendelev.mpos.domain.warehouse

import com.mendelev.mpos.domain.catalog.*

/** Command captures the saved invoice and the complete economic baseline approved by the operator. */
data class ReceivingPostCommand(val commandId: String,val actorId: String,val revision: Long,val draft: ReceivingDraft,val overageConfirmed: Boolean=false,val costPolicy: Int=4) {
    fun validate() {
        PurchaseDraftRules.id(commandId);PurchaseDraftRules.id(actorId);require(costPolicy in 1..4)
        if(revision<1) throw CatalogFailure("receiving","Сначала сохраните черновик")
        if(draft.lines.any {it.scanAmountUnreviewed}) throw CatalogFailure("receiving","Нужно проверить все строки сумм")
        ReceivingRules.validate(draft.copy(working=false))
    }
    fun fingerprint(): String {
        validate()
        return CatalogRules.fingerprint("receiving.post.v$costPolicy",ReceivingCommand("payload",actorId,draft.key,revision,draft).fingerprint(),overageConfirmed)
    }
}
/** Immutable posting snapshot. Current product metadata is never used to reconstruct history. */
data class PostedReceiving(val id: String,val commandId: String,val actorId: String,val at: Long,val draftRevision: Long,val draft: ReceivingDraft,val overageConfirmed: Boolean,
    val costPolicy: Int=4,val result: ReceivingPreview=ReceivingPostingRules.preview(draft,draft.order,draft.lines.map {it.product},costPolicy),val receivedByName: String="",val receivedZone: String="") {
    fun command()=ReceivingPostCommand(commandId,actorId,draftRevision,draft,overageConfirmed,costPolicy)
}

/** Policy4 keeps base-unit precision. Policies1–3 remain immutable historical calculations. */
object ReceivingPostingRules {
    fun preview(d: ReceivingDraft,o: PurchaseOrder?,products: List<ReceivingProduct>,costPolicy: Int=4): ReceivingPreview {
        require(costPolicy in 1..4)
        val result=when(costPolicy) {
            1->ReceivingRules.preview(d,o,products)
            4->ReceivingRules.preview(d,o,products,12,java.math.RoundingMode.HALF_EVEN,replaceCost=true)
            else->ReceivingRules.preview(d,o,products,2,java.math.RoundingMode.HALF_UP,replaceCost=costPolicy==3)
        }
        val quantities=result.lines.associate {it.productId to it.actual.toBigDecimal()}
        d.lines.forEach {line->quantities.getValue(line.product.id).takeIf {it.signum()>0}?.let {dynamicReceivingPrice(line,it)}}
        result.lines.forEach {l->
            if(costPolicy==1 && l.actual.toBigDecimal().signum()>0 && l.newCost.toBigDecimal().signum()==0 &&
                (l.totalMinor>0 || (!l.noStockTracking && l.oldStock.toBigDecimal().signum()>0 && l.oldCost.toBigDecimal().signum()>0)))
                throw CatalogFailure("precision","Себестоимость «${l.name}» слишком мала для точности склада. Приход не проведён")
        }
        return result
    }
    fun validate(r: PostedReceiving) {
        PurchaseDraftRules.id(r.id);require(r.at>=0);r.command().validate()
        require(r.receivedByName.length<=512 && r.receivedByName.none {it.isISOControl()})
        if(r.receivedZone.isNotEmpty()) java.time.ZoneId.of(r.receivedZone)
        val p=preview(r.draft,r.draft.order,r.draft.lines.map {it.product},r.costPolicy)
        require(r.result==p) {"Изменения прихода не соответствуют сохранённым фактам"}
        if(p.hasOverage && !r.overageConfirmed) throw CatalogFailure("overage","Подтвердите превышение заказа")
    }
}
