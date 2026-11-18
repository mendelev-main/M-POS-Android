package com.mendelev.mpos

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.domain.report.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal
import java.time.*
import kotlin.random.Random

class AnalyticsWarehouseOracleTest {
    @Test fun streamingReducerEqualsFrozenListReducerAcrossUnitsSignsAndBoundaries() {
        val random=Random(42)
        for(zone in listOf("Europe/Minsk","Europe/Berlin")) for(day in listOf("2026-03-29","2026-10-25")) repeat(40) {scenario->
            val p=ReportPeriod(LocalDate.parse(day),LocalDate.parse(day),ZoneId.of(zone))
            val units=listOf("kg","l","piece")
            val rows=List(10) {i->WarehouseProduct("p$i","Товар $i",units[i%3],BigDecimal.ZERO,BigDecimal("2.350000000007"))}
            val movements=List(250) {i->val product=rows[random.nextInt(rows.size)]
                val time=listOf(p.start-1,p.start,p.start+1,p.endExclusive-1,p.endExclusive,p.endExclusive+1)[random.nextInt(6)]
                val sources=if(scenario%2==0) listOf("opening","product_card","sale","refund","receiving","inventory") else listOf("opening","product_card","sale","refund","receiving","inventory","unknown")
                val source=sources[random.nextInt(sources.size)]
                val raw=BigDecimal(random.nextInt(-100,101)).movePointLeft(5)
                val delta=if(scenario%2!=0) raw else when(source) {"sale"->-raw.abs();"receiving","refund"->raw.abs();else->raw}
                WarehouseMovement("m$i",product.id,time,source,delta,if(scenario%3==0 && random.nextInt(8)==0) null else product.unit)
            }.sortedWith(compareBy({it.at},{it.id}))
            val products=rows.mapIndexed {i,r->r.copy(current=if(i%4==0) null else movements.filter {it.productId==r.id}.fold(BigDecimal.ZERO) {a,m->a+m.delta}+if(i%5==0) BigDecimal.ONE else BigDecimal.ZERO)}
            val invoices=List(20) {i->WarehousePurchase("p${i%10}",p.start+i,BigDecimal("1.50004"),units[i%3],353)}
            val expected=LegacyWarehouseReports.build(p,products,movements,invoices)
            val ledger=WarehouseLedger(p,products);movements.shuffled(random).forEach(ledger::add)
            assertEquals(expected,ledger.finish(invoices));assertEquals(expected,WarehouseReports.build(p,products,movements,invoices))
        }
    }
    @Test fun receivingSelectionPreservesLegacyAndModernFactsAndWarehouseOracle()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext,CatalogDatabase::class.java).build()
        try {
            val original=seedLegacyPostedReceiving(db)
            val day=LocalDate.of(1970,1,1);val p=ReportPeriod(day,day,ZoneOffset.UTC)
            val store=PostedReceivingRecordStore(db)
            assertEquals(listOf(original),store.between(1,1));assertTrue(store.between(2,3).isEmpty())
            val expected=db.withTransaction {db.legacyWarehouseOracle(p)}
            assertEquals(expected,db.withTransaction {db.warehouseReport(p)})
            store.upgradeOnStartup()
            assertEquals(listOf(original),store.between(1,1));assertTrue(store.between(2,3).isEmpty())
            assertEquals(expected,db.withTransaction {db.warehouseReport(p)})
            // Out-of-range payload is not decoded; a malformed routing timestamp is never hidden.
            val key=PostedReceivingRecordStore.PREFIX+original.id
            val doc=db.workspace().document(key)!!
            val root=org.json.JSONObject(doc.payload);root.getJSONArray("items").getJSONObject(0).put("at",9999999999999L).put("invoice",org.json.JSONObject())
            db.workspace().put(doc.copy(payload=root.toString()))
            assertTrue(store.between(1,1).isEmpty())
            for(invalid in listOf<Any>(java.math.BigInteger("9223372036854775808"),-1L,org.json.JSONObject.NULL)) {
                root.getJSONArray("items").getJSONObject(0).put("at",invalid);db.workspace().put(doc.copy(payload=root.toString()))
                assertTrue(runCatching {store.between(1,1)}.isFailure)
            }
            root.getJSONArray("items").getJSONObject(0).remove("at");db.workspace().put(doc.copy(payload=root.toString()))
            assertTrue(runCatching {store.between(1,1)}.isFailure)
        } finally {db.close()}
    }
}
