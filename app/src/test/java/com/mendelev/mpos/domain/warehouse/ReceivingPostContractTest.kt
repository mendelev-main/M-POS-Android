package com.mendelev.mpos.domain.warehouse

import org.junit.Assert.*
import org.junit.Test

class ReceivingPostContractTest {
    @Test fun subunitStorageNeverTurnsTwentySevenPerKgOrLitreIntoThirty() {
        for((base,invoiceUnit) in listOf("g" to "kg","ml" to "l","kg" to "kg","l" to "l","piece" to "piece")) {
            val subunit=base in setOf("g","ml")
            val p=ReceivingProduct("p","Товар",base,1,1,if(subunit) "1000" else "1",if(subunit) "0.05" else "50",false)
            val d=ReceivingDraft("invoice",null,lines=listOf(ReceivingLine(p,"1",invoiceUnit,"",invoiceUnit,"27")))
            val r=ReceivingPostingRules.preview(d,null,listOf(p))
            assertEquals(if(subunit) "0.027" else "27",r.lines.single().newCost)
            assertEquals(2700L,r.totalMinor)
            if(subunit) {
                assertEquals("0.03",ReceivingPostingRules.preview(d,null,listOf(p),3).lines.single().newCost)
                val old=PostedReceiving("old","legacy","owner",1,1,d,false,costPolicy=3)
                ReceivingPostingRules.validate(old)
                assertEquals(old,com.mendelev.mpos.data.local.PostedReceivingCodec.decode(com.mendelev.mpos.data.local.PostedReceivingCodec.encode(listOf(old))).single())
            }
        }
    }
    @Test fun latestReceivedUnitCostReplacesAllStockCostAndKeepsLegacyValuation() {
        val o=order()
        val p=ReceivingProduct("p","Молоко","l",2,1,"10","20",false)
        val d=ReceivingRules.open("r",o,listOf(p)).let {it.copy(lines=it.lines.map {l->l.copy(total="270")})}
        val current=ReceivingPostingRules.preview(d,o,listOf(p)).lines.single()
        assertEquals("20",current.newStock);assertEquals("27",current.newCost)
        assertEquals("20",p.cost);assertEquals("10",p.stock)
        assertEquals("23.5",ReceivingPostingRules.preview(d,o,listOf(p),2).lines.single().newCost)
        assertEquals("23.5",ReceivingPostingRules.preview(d,o,listOf(p),1).lines.single().newCost)
        val old=PostedReceiving("old","old-command","owner",1,1,d,false,costPolicy=2)
        assertEquals(old,com.mendelev.mpos.data.local.PostedReceivingCodec.decode(com.mendelev.mpos.data.local.PostedReceivingCodec.encode(listOf(old))).single())
        ReceivingPostingRules.validate(old)
        for(stock in listOf("0","-5","100")) {
            val product=p.copy(stock=stock)
            val invoice=d.copy(lines=d.lines.map {it.copy(product=product)})
            assertEquals("27",ReceivingPostingRules.preview(invoice,o,listOf(product)).lines.single().newCost)
        }
        val untracked=p.copy(noStockTracking=true)
        val invoice=d.copy(lines=d.lines.map {it.copy(product=untracked)})
        assertEquals("27",ReceivingPostingRules.preview(invoice,o,listOf(untracked)).lines.single().newCost)
        assertNotEquals(ReceivingPostCommand("c","owner",1,d,costPolicy=2).fingerprint(),ReceivingPostCommand("c","owner",1,d).fingerprint())
    }
    private fun order()=PurchaseOrderRules.create("o",PurchaseDraft("d","s",1,"Поставка",listOf(PurchaseLine("p",1,"Молоко","l","10","bottle","1000","ml"))),1)
    @Test fun receivedOrderIsTerminalAndKeepsRequestIdentity() {
        val o=order();val received=o.copy(status="received",revision=2,updatedAt=2,receivingId="r",receivedAt=2,receivedBy="owner")
        PurchaseOrderRules.validate(received)
        assertEquals(o.source,received.source);assertEquals(o.expectedQuantities,received.expectedQuantities);assertEquals("Принят",purchaseOrderStatus(received))
        assertTrue(PurchaseOrderRules.text(received).contains("Поставка принята"))
        try {PurchaseOrderMutationRules.apply(received,PurchaseOrderCommand("cancel","owner","o",2,PurchaseOrderAction.Cancel),3);fail()} catch(_:com.mendelev.mpos.domain.catalog.CatalogFailure) {}
        try {PurchaseOrderRules.validate(received.copy(receivingId=null));fail()} catch(_:Exception) {}
        try {PurchaseOrderRules.validate(o.copy(receivingId="r"));fail()} catch(_:Exception) {}
    }
    @Test fun postingFingerprintCapturesFactsBaselineRevisionAndExplicitApproval() {
        val o=order();val p=ReceivingProduct("p","Молоко","l",2,1,"10","2",false)
        val d=ReceivingRules.open("r",o,listOf(p)).let {it.copy(lines=it.lines.map {l->l.copy(total="40")})}
        val c=ReceivingPostCommand("cmd","owner",1,d)
        assertEquals(c.fingerprint(),c.copy(commandId="retry-id").fingerprint())
        assertNotEquals(c.fingerprint(),c.copy(overageConfirmed=true).fingerprint())
        assertNotEquals(c.fingerprint(),c.copy(revision=2).fingerprint())
        assertNotEquals(c.fingerprint(),c.copy(draft=d.copy(invoiceNumber="changed")).fingerprint())
        assertNotEquals(c.fingerprint(),c.copy(draft=d.copy(lines=d.lines.map {it.copy(product=p.copy(stockRevision=2))})).fingerprint())
        try {c.copy(revision=0).validate();fail()} catch(_:com.mendelev.mpos.domain.catalog.CatalogFailure) {}
    }
    @Test fun costPolicyKeepsBasePrecisionAndPreservesLegacyPolicies() {
        val o=order();val p=ReceivingProduct("p","Молоко","l",2,1,"0","0",false)
        fun draft(q: String,total: String)=ReceivingRules.open("r",o,listOf(p)).let {it.copy(lines=it.lines.map {l->l.copy(quantity=q,total=total)})}
        val d=draft("3","10")
        assertEquals("3.333333333333",ReceivingPostingRules.preview(d,o,listOf(p)).lines.single().newCost)
        assertEquals("3.33",ReceivingPostingRules.preview(d,o,listOf(p),3).lines.single().newCost)
        assertEquals("3.333333333333",ReceivingPostingRules.preview(d,o,listOf(p),1).lines.single().newCost)
        val tie=draft("2","2.01")
        assertEquals("1.005",ReceivingPostingRules.preview(tie,o,listOf(p)).lines.single().newCost)
        assertEquals(1000L,ReceivingPostingRules.preview(d,o,listOf(p)).totalMinor)
        val tiny=draft("999999999999999999","0.01")
        assertEquals("0",ReceivingPostingRules.preview(tiny,o,listOf(p)).lines.single().newCost)
        try {ReceivingPostingRules.preview(tiny,o,listOf(p),1);fail()} catch(_:com.mendelev.mpos.domain.catalog.CatalogFailure) {}
        val hugeCost=draft("0.000000000001","92233720368547758.07")
        try {ReceivingPostingRules.preview(hugeCost,o,listOf(p));fail()} catch(_:com.mendelev.mpos.domain.catalog.CatalogFailure) {}
        val free=draft("3","0");assertEquals("0",ReceivingPostingRules.preview(free,o,listOf(p)).lines.single().newCost)
        val over=draft("12","48")
        try {ReceivingPostingRules.validate(PostedReceiving("receipt","cmd","owner",1,1,over,false));fail()} catch(_:com.mendelev.mpos.domain.catalog.CatalogFailure) {}
        ReceivingPostingRules.validate(PostedReceiving("receipt","cmd","owner",1,1,over,true))
    }

}
