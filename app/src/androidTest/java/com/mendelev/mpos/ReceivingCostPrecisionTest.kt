package com.mendelev.mpos

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.domain.catalog.*
import com.mendelev.mpos.domain.warehouse.*
import com.mendelev.mpos.feature.products.ProductDraft
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal

class ReceivingCostPrecisionTest {
    @Test fun receivingCardManualEditAndNextReceivingKeepSubunitCost()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext,CatalogDatabase::class.java).build()
        try {
            val catalog=CatalogRepository(db);catalog.initialize();ensureReceivingShift(db)
            for((base,display) in listOf("g" to "kg","ml" to "l","piece" to "piece")) {
                val id="product-$base"
                catalog.saveProduct(ProductDraft(id=id,name="Товар $base",unit=base,displayUnit=display,cost="50",stock="1",stockEdited=true).input())
                val receiving=ReceivingRepository(db)
                suspend fun accept(suffix: String,total: String) {
                    val s=receiving.snapshot();val p=s.products.single {it.id==id}
                    val d=ReceivingDraft("invoice-$id-$suffix",null,invoiceNumber=suffix,lines=listOf(ReceivingLine(p,"1",display,"",display,total)))
                    val rev=s.records.singleOrNull {it.orderId==d.key}?.revision ?: 0
                    receiving.commit(ReceivingCommand("save-$id-$suffix",s.ownerId,d.key,rev,d))
                    val command=ReceivingPostCommand("post-$id-$suffix",s.ownerId,rev+1,d)
                    val posted=ReceivingPostingRepository(db)
                    val result=posted.commit(command)
                    assertEquals(result,posted.commit(command))
                }
                suspend fun displayed(): BigDecimal {
                    val p=db.catalog().product(id)!!
                    return p.cost.toBigDecimal()*quantityUnit(display).convert(BigDecimal.ONE,quantityUnit(base))
                }
                accept("first","27")
                assertEquals(0,BigDecimal("27").compareTo(displayed()))
                val p=db.catalog().product(id)!!
                catalog.saveProduct(ProductDraft(id=id,expectedRevision=p.revision,name=p.name,unit=base,displayUnit=display,cost="26.57",commandId="manual-$id").input())
                assertEquals(0,BigDecimal("26.57").compareTo(displayed()))
                accept("second","27.13")
                assertEquals(0,BigDecimal("27.13").compareTo(displayed()))
                assertEquals(2,ReceivingPostingRepository(db).history().count {it.draft.lines.single().product.id==id})
            }
        } finally {db.close()}
    }
}
