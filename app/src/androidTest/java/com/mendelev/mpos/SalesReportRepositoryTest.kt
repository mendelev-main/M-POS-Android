package com.mendelev.mpos

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import com.mendelev.mpos.core.access.*
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.domain.catalog.*
import com.mendelev.mpos.domain.report.*
import com.mendelev.mpos.domain.sale.*
import com.mendelev.mpos.domain.workspace.*
import com.mendelev.mpos.domain.shift.ShiftRules
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.math.BigInteger
import java.time.*
import java.util.UUID

class SalesReportRepositoryTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    private fun clock(day: String)=Clock.fixed(Instant.parse(day+"T12:00:00Z"),ZoneOffset.UTC)
    private fun period(day: String,to: String=day)=ReportPeriod(LocalDate.parse(day),LocalDate.parse(to),ZoneId.of("Europe/Minsk"))
    private suspend fun seed(db: CatalogDatabase): String {
        val catalog=CatalogRepository(db);catalog.initialize()
        catalog.saveProduct(ProductInput("p",null,"Товар",null,"20","1","10",null,true,"product"))
        val work=WorkspaceRepository(db);work.initialize()
        val shifts=ShiftRepository(db,clock("2026-10-30"));shifts.initializeCashierFixture()
        val initial=shifts.snapshot();shifts.open("open",initial.revision,null,initial.ownerId)
        work.cart(CartAction.Add("p",1,emptySet(),null,"line"),"add",work.snapshot().cart.sessionId)
        val before=work.snapshot();work.cart(CartAction.SetDetails(OrderDetails(type="delivery"),before.cartRevision),"delivery",before.cart.sessionId)
        val w=work.snapshot();val s=shifts.snapshot()
        val draft=CheckoutRepository(db).save(0,CheckoutDraft("sale",w.cart.sessionId,w.cartRevision,s.active!!.id,s.revision,s.ownerId,
            delivery=DeliveryCharge("courier","Курьер",500,1),parts=listOf(PaymentInput("cash",1000,1500),PaymentInput("card",1500))))
        return SaleRepository(db,clock("2026-10-30")).commit(draft)
    }
    @Test fun realSaleRefundReopenAndLiveCatalogChangesKeepHistoricalReadOnlyTotals()=runBlocking {
        val name="report-${UUID.randomUUID()}.db";fun open()=Room.databaseBuilder(context,CatalogDatabase::class.java,name).build()
        var db=open()
        try {
            val id=seed(db)
            val refunds=RefundRepository(db,clock("2026-10-31"));val actor=db.catalog().config()!!.ownerId
            refunds.commit("refund",refunds.preview(id,actor))
            val product=db.catalog().product("p")!!;db.catalog().updateProduct(product.copy(name="Другое",price="999",cost="999",revision=product.revision+1))
            val before=tables(db);val repo=SalesReportRepository(db,clock("2026-11-01"))
            val yesterday=repo.snapshot(period("2026-10-30"));val today=repo.snapshot(period("2026-10-31"));val both=repo.snapshot(period("2026-10-30","2026-10-31"))
            assertEquals(BigInteger.valueOf(2500),yesterday.sales.total);assertEquals(BigInteger.valueOf(500),yesterday.sales.delivery)
            assertEquals(BigInteger.valueOf(1000),yesterday.sales.cash);assertEquals(BigInteger.valueOf(1500),yesterday.sales.card)
            assertEquals(BigInteger.valueOf(-2500),today.net.total);assertEquals(0L,today.saleCount);assertEquals(1L,today.refundCount)
            assertEquals(BigInteger.ZERO,both.net.total);assertEquals(BigInteger.valueOf(2500),both.averageSale)
            val yd=requireNotNull(yesterday.details);val td=requireNotNull(today.details)
            assertEquals(listOf("Товар"),yd.products.single().names)
            assertEquals("Без категории",yd.categories.single().names.single())
            assertEquals(BigInteger.valueOf(100),yd.saleCost)
            assertEquals(BigInteger.valueOf(2400),yd.profit)
            assertEquals(BigInteger.valueOf(-2400),td.profit)
            assertEquals(yd.employees.single().id,td.employees.single().id)
            assertEquals(BigInteger.valueOf(2500),td.employees.single().refunds)
            assertEquals(BigInteger.ZERO,requireNotNull(both.details).profit)
            assertEquals(24,yesterday.trend!!.size)
            assertEquals(24,today.trend!!.size)
            assertEquals(2,both.trend!!.size)
            val saleHour=yesterday.trend.single {it.revenue.signum()!=0}
            val refundHour=today.trend.single {it.revenue.signum()!=0}
            assertEquals(BigInteger.valueOf(2500),saleHour.revenue)
            assertEquals(BigInteger.valueOf(2400),saleHour.profit)
            assertEquals(BigInteger.valueOf(-2500),refundHour.revenue)
            assertEquals(BigInteger.valueOf(-2400),refundHour.profit)
            assertEquals(BigInteger.valueOf(2400),ReportAnalytics.grossProfit(yesterday))
            assertEquals(BigInteger.valueOf(2500),ReportAnalytics.fulfillment(yesterday).single {it.label=="Доставка"}.amount)
            assertEquals(BigInteger.valueOf(-2500),ReportAnalytics.fulfillment(today).single {it.label=="Доставка"}.amount)
            assertEquals(1L,yd.employees.single().checks)
            assertEquals(0L,td.employees.single().checks)
            assertEquals("Товар",yesterday.consumption!!.single().names.single())
            assertEquals(0,"1".toBigDecimal().compareTo(yesterday.consumption!!.single().netConsumption))
            assertEquals(0,"-1".toBigDecimal().compareTo(today.consumption!!.single().netConsumption))
            assertEquals(before,tables(db));db.close();db=open()
            assertEquals(both,SalesReportRepository(db,clock("2026-11-01")).snapshot(period("2026-10-30","2026-10-31")))
            assertEquals(before,tables(db))
        } finally {db.close();context.deleteDatabase(name)}
    }
    @Test fun emptyReadDoesNotInitializeStorageAndLogoutRevokesCapturedAuthority()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            val repo=SalesReportRepository(db,clock("2026-11-01"));val p=period("2026-10-30")
            assertEquals(BigInteger.ZERO,repo.snapshot(p).net.total);assertNull(db.catalog().config())
            val emptyBefore=tables(db)
            try {repo.snapshot(period("2026-11-02"));fail()} catch(e: CatalogFailure) {assertEquals("report",e.kind)}
            assertEquals(emptyBefore,tables(db));assertNull(db.catalog().config())
            val old=AdminForms(this).permit();val before=tables(db)
            Administration.session.logout()
            try {repo.snapshot(p);fail()} catch(e: CatalogFailure) {assertEquals("access",e.kind)}
            assertTrue(Administration.session.login("fixture-admin".toCharArray()))
            try {old.write {repo.snapshot(p)};fail()} catch(e: CatalogFailure) {assertEquals("access",e.kind)}
            assertEquals(BigInteger.ZERO,repo.snapshot(p).net.total);assertEquals(before,tables(db))
        } finally {db.close()}
    }
    @Test fun corruptReceiptTotalsAndRefundHashFailWithoutWritingReplacementData()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            val id=seed(db);val repo=SalesReportRepository(db,clock("2026-11-01"));val p=period("2026-10-30","2026-10-31")
            db.openHelper.writableDatabase.execSQL("UPDATE receipts SET total=2499 WHERE id=?",arrayOf(id))
            var before=tables(db)
            try {repo.snapshot(p);fail()} catch(e: CatalogFailure) {assertEquals("report",e.kind)}
            assertEquals(before,tables(db))
            db.openHelper.writableDatabase.execSQL("UPDATE receipts SET total=2500 WHERE id=?",arrayOf(id))
            val refunds=RefundRepository(db,clock("2026-10-31"));refunds.commit("refund",refunds.preview(id,db.catalog().config()!!.ownerId))
            db.openHelper.writableDatabase.execSQL("UPDATE refunds SET receiptHash='broken'")
            before=tables(db)
            try {repo.snapshot(p);fail()} catch(e: CatalogFailure) {assertEquals("report",e.kind)}
            assertEquals(before,tables(db))
        } finally {db.close()}
    }
    @Test fun crossShiftCashAndFinancialLedgerDiscrepanciesAreReadOnly()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            val id=seed(db);val owner=db.catalog().config()!!.ownerId
            val oldRepo=ShiftRepository(db,clock("2026-10-30"));val old=oldRepo.snapshot()
            oldRepo.close("close-report",old.active!!.id,old.revision,ShiftRules.token(old),1000,owner)
            val shifts=ShiftRepository(db,clock("2026-10-31"));val closed=shifts.snapshot()
            val next=shifts.open("open-report",closed.revision,closed.last!!.id,owner)
            val refunds=RefundRepository(db,clock("2026-10-31"));refunds.commit("refund-report",refunds.preview(id,owner))
            val repo=SalesReportRepository(db,clock("2026-11-01"))
            var before=tables(db)
            val all=repo.snapshot(period("2026-10-30","2026-10-31"))
            assertEquals(2,all.stock!!.checked);assertTrue(all.stock.issues.isEmpty())
            val first=all.shifts!!.single {it.shift.id==old.active!!.id};val second=all.shifts.single {it.shift.id==next}
            assertEquals(BigInteger.valueOf(2500),first.sales);assertEquals(BigInteger.ZERO,first.refunds)
            assertEquals(true,first.savedCashMatches);assertEquals(BigInteger.valueOf(1000),first.calculatedCash)
            assertEquals(BigInteger.ZERO,second.sales);assertEquals(BigInteger.valueOf(2500),second.refunds)
            assertEquals(BigInteger.ZERO,second.calculatedCash)
            assertEquals(listOf(next),repo.snapshot(period("2026-10-31")).shifts!!.map {it.shift.id})
            assertEquals(before,tables(db))
            db.openHelper.writableDatabase.execSQL("UPDATE stock_movements SET delta='-2',createdAt=? WHERE source='sale'",arrayOf(period("2026-11-03").start))
            before=tables(db)
            val mismatch=repo.snapshot(period("2026-10-30"))
            assertEquals(0,mismatch.stock!!.checked);assertEquals(1,mismatch.stock.issues.size)
            assertEquals(before,tables(db))
            db.openHelper.writableDatabase.execSQL("UPDATE shifts SET expectedCash=499 WHERE id=?",arrayOf(old.active!!.id))
            before=tables(db)
            assertEquals(false,repo.snapshot(period("2026-10-30")).shifts!!.single {it.shift.id==old.active!!.id}.savedCashMatches)
            assertEquals(before,tables(db))
        } finally {db.close()}
    }
    @Test fun boundedReaderMatchesFrozenOracleForCrossDayRefundsAndShiftWindows()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            val id=seed(db);val owner=db.catalog().config()!!.ownerId
            RefundRepository(db,clock("2026-10-31")).let {it.commit("return-oracle",it.preview(id,owner))}
            val shift=db.sales().receipt(id)!!.shiftId
            val periods=listOf(period("2026-10-29"),period("2026-10-30"),period("2026-10-31"),period("2026-10-30","2026-10-31"))
            val before=tables(db)
            for(p in periods) for(window in listOf(null,ReportReadWindow(p.start,p.endExclusive-1),ReportReadWindow(p.start,p.endExclusive-1,shift),ReportReadWindow(p.start,p.start,shift))) {
                val expected=db.withTransaction {db.legacySalesReportOracle(p,clock("2026-11-01"),window)}
                val actual=db.withTransaction {db.readSalesReport(p,clock("2026-11-01"),window)}
                assertEquals(window?.shiftId!=null,actual.shiftExpenseContext)
                assertEquals("$p / $window",expected,actual.copy(shiftExpenseContext=false))
            }
            assertEquals(before,tables(db))
            // A linked movement with a damaged timestamp must still be reconciled.
            db.openHelper.writableDatabase.execSQL("UPDATE stock_movements SET createdAt=? WHERE source='sale'",arrayOf(period("2026-11-03").start))
            db.catalog().movement(MovementEntity("extra-report","p","0.0004","sale","extra-report-command",period("2026-10-30").start,"unknown-receipt"))
            val p=period("2026-10-30")
            assertEquals(db.withTransaction {db.legacySalesReportOracle(p,clock("2026-11-01"))},SalesReportRepository(db,clock("2026-11-01")).snapshot(p))
        } finally {db.close()}
    }
    @Test fun hundredsOfOldOriginalsAreFetchedInBatchesAndUnrelatedPayloadIsNotDecoded()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            val id=seed(db);val owner=db.catalog().config()!!.ownerId
            RefundRepository(db,clock("2026-10-31")).let {it.commit("return-batch",it.preview(id,owner))}
            val sale=db.sales().receipt(id)!!;val refund=db.refunds().forReceipt(id)!!
            val oldAt=period("2026-10-01").start+1000;val at=period("2026-10-31").start+1000
            db.withTransaction {
                db.shifts().insert(ShiftEntity("old-report","register","old-actor","История",oldAt-1,"Europe/Minsk",0,null,oldAt+1,0,0,0,null))
                val active=db.shifts().shift(sale.shiftId)!!;db.shifts().update(active.copy(openingCash=1_000_000))
                repeat(405) {i->
                    val sid="batch-sale-$i"
                    db.sales().insert(sale.copy(id=sid,commandId="sale-command-$i",sessionId="session-$i",shiftId="old-report",number=i.toLong(),createdAt=oldAt))
                    db.refunds().insert(refund.copy(id="batch-refund-$i",receiptId=sid,commandId="return-command-$i",createdAt=at))
                }
            }
            val p=period("2026-10-31");val before=tables(db)
            val expected=db.withTransaction {db.legacySalesReportOracle(p,clock("2026-11-01"))}
            val actual=SalesReportRepository(db,clock("2026-11-01")).snapshot(p)
            assertEquals(expected,actual);assertEquals(406L,actual.refundCount);assertEquals(0L,actual.saleCount);assertEquals(before,tables(db))
            // Outside event range, unrelated to selected returns and outside overlapping shifts.
            db.sales().insert(sale.copy(id="unrelated-corrupt",commandId="unrelated-command",sessionId="unrelated-session",shiftId="old-report",number=999,createdAt=oldAt,payload="broken"))
            val unchanged=tables(db)
            assertEquals(actual,SalesReportRepository(db,clock("2026-11-01")).snapshot(p));assertEquals(unchanged,tables(db))
        } finally {db.close()}
    }
    @Test fun financialStockQueryScansLedgerOnceAndSeeksEventTimeIndexes()=runBlocking {
        val reads=java.util.Collections.synchronizedList(mutableListOf<Pair<String,List<Any?>>>())
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).setQueryCallback({sql,args->
            if(sql.startsWith("SELECT m.* FROM stock_movements m")) reads.add(sql to args.toList())
        },java.util.concurrent.Executor {it.run()}).build()
        try {
            seed(db)
            SalesReportRepository(db,clock("2026-11-01")).snapshot(period("2026-10-30"))
            assertEquals(1,reads.size)
            val (query,args)=reads.single()
            val plan=db.openHelper.readableDatabase.query("EXPLAIN QUERY PLAN $query",args.toTypedArray()).use {c->buildList {while(c.moveToNext()) add(c.getString(3))}}
            assertEquals(plan.toString(),1,plan.count {it.contains("SCAN m")})
            assertTrue(plan.toString(),plan.any {it.contains("SEARCH r") && it.contains("createdAt")})
            assertTrue(plan.toString(),plan.any {it.contains("SEARCH f") && it.contains("createdAt")})
        } finally {db.close()}
    }
    private fun tables(db: CatalogDatabase): Map<String,List<List<String?>>> {
        val sql=db.openHelper.readableDatabase
        val names=sql.query("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' ORDER BY name").use {c->buildList {while(c.moveToNext()) add(c.getString(0))}}
        return names.associateWith {name->sql.query("SELECT * FROM \"$name\" ORDER BY rowid").use {c->buildList {while(c.moveToNext()) add((0 until c.columnCount).map {if(c.isNull(it)) null else c.getString(it)})}}}
    }
    @Test fun capturedReportIsCoherentAndComputesWithoutAnOpenDatabase(): Unit=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java).build()
        try {
            seed(db);val p=period("2026-10-30");val c=clock("2026-11-01")
            val expected=db.withTransaction {db.legacySalesReportOracle(p,c)}
            val captured=db.withTransaction {db.captureSalesReport(p,c)}
            db.withTransaction {db.openHelper.writableDatabase.execSQL("UPDATE products SET name='changed after capture',cost='999'")}
            db.close()
            assertEquals(expected,captured())
        } finally {db.close()}
    }

    @Test fun logoutDoesNotWaitForRoomSnapshotAndStaleReportIsRejected(): Unit=runBlocking {
        val entered=java.util.concurrent.CountDownLatch(1);val release=java.util.concurrent.CountDownLatch(1)
        val pause=java.util.concurrent.atomic.AtomicBoolean(false)
        val db=Room.inMemoryDatabaseBuilder(context,CatalogDatabase::class.java)
            .setQueryCallback({sql,_->if(sql.contains("FROM receipts",ignoreCase=true) && pause.compareAndSet(true,false)) {
                entered.countDown();check(release.await(5,java.util.concurrent.TimeUnit.SECONDS))
            }},java.util.concurrent.Executor {it.run()}).build()
        try {
            seed(db);val before=tables(db);pause.set(true)
            val report=async(Dispatchers.IO) {runCatching {SalesReportRepository(db,clock("2026-11-01")).snapshot(period("2026-10-30"))}}
            try {
                assertTrue(withContext(Dispatchers.IO) {entered.await(5,java.util.concurrent.TimeUnit.SECONDS)})
                withTimeout(1000) {Administration.session.logout()}
                assertTrue(Administration.session.login("fixture-admin".toCharArray()))
            } finally {release.countDown()}
            assertTrue(report.await().exceptionOrNull() is CatalogFailure)
            assertEquals(before,tables(db))
        } finally {release.countDown();db.close()}
    }

}
