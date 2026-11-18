package com.mendelev.mpos

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.mendelev.mpos.core.access.*
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.domain.catalog.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TemporaryAdminRepositoryTest {
    private suspend fun temporary():AdminSession {
        val s=Administration.session;s.logout();var code=""
        s.requestTemporaryCode("fixture") {code=it.concatToString()}
        assertTrue(s.loginTemporary(code.toCharArray(),"fixture"));return s
    }
    @Test fun sensitiveProductWritesDeniedButOrdinaryCatalogEditingStillWorks()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext,CatalogDatabase::class.java).build()
        try {
            val repo=CatalogRepository(db);repo.initialize()
            val original=ProductInput("p",null,"Товар",null,"50","2","10",null,true,"seed",unit="kg",displayUnit="kg")
            repo.saveProduct(original);temporary()
            val before=repo.dao.product("p");val stock=repo.dao.balance("p")
            for(change in listOf(original.copy(cost="3"),original.copy(stock="20"))) {
                val error=runCatching {repo.saveProduct(change.copy(expectedRevision=1,expectedStockRevision=1,commandId="denied-${change.cost}-${change.stock}"))}.exceptionOrNull()
                assertTrue(error is CatalogFailure);assertEquals(before,repo.dao.product("p"));assertEquals(stock,repo.dao.balance("p"))
            }
            // Unit conversion changes only presentation, not base cost/stock.
            repo.saveProduct(original.copy(expectedRevision=1,expectedStockRevision=1,stockEdited=false,commandId="rename",name="Новое имя",price="60",displayUnit="g",cost="0.002",stock="10000"))
            assertEquals("Новое имя",repo.dao.product("p")!!.name);assertEquals("2",repo.dao.product("p")!!.cost);assertEquals(stock,repo.dao.balance("p"))
            val permit=AdminAuthorization(Administration.session,Administration.session.state.value.generation)
            val context=InstrumentationRegistry.getInstrumentation().targetContext
            assertTrue(runCatching {permit.write {com.mendelev.mpos.data.backup.NativeBackupRepository(context,db).export("content://invalid")}}.exceptionOrNull() is CatalogFailure)
            assertTrue(runCatching {permit.write {com.mendelev.mpos.data.backup.NativeRecoveryPreparation(context,db).prepare("content://invalid")}}.exceptionOrNull() is CatalogFailure)
            assertTrue(runCatching {ManagementContactsRepository(db).save(ManagementContacts(),Administration.session.state.value.generation)}.exceptionOrNull() is CatalogFailure)
            assertTrue(runCatching {ManagementContactsRepository(db).read()}.exceptionOrNull() is CatalogFailure)
            assertTrue(runCatching {StockReadRepository(db).snapshot(null)}.exceptionOrNull() is CatalogFailure)
            assertTrue(runCatching {Administration.session.copyBackupCredential(AdminAuthorization(Administration.session,Administration.session.state.value.generation))}.exceptionOrNull() is CatalogFailure)
        } finally {Administration.session.logout();db.close()}
    }
    @Test fun expirationDuringTransactionRollsBack()=runBlocking {
        val saved=Administration.session;var now=0L
        val session=AdminSession(PasswordVerifier {true}) {now};Administration.session=session
        val db=Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext,CatalogDatabase::class.java).build()
        try {
            session.login(charArrayOf('x'));val repo=CatalogRepository(db);repo.initialize()
            val input=ProductInput("p",null,"Товар",null,"2","0","0",null,true,"seed")
            repo.saveProduct(input);temporary()
            val before=repo.dao.product("p")
            assertTrue(runCatching {db.adminTransaction {db.catalog().updateProduct(before!!.copy(name="Changed"));now=30*60_000}}.exceptionOrNull() is CatalogFailure)
            assertEquals(before,repo.dao.product("p"))
        } finally {session.logout();Administration.session=saved;db.close()}
    }
}
