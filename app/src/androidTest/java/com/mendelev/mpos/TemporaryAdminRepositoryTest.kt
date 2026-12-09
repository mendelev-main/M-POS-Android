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
    @Test fun temporarySessionCanEditStockCostAndUseAdministrativeRepositories()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext,CatalogDatabase::class.java).build()
        try {
            val repo=CatalogRepository(db);repo.initialize()
            val original=ProductInput("p",null,"Товар",null,"50","2","10",null,true,"seed",unit="kg",displayUnit="kg")
            repo.saveProduct(original);temporary()
            repo.saveProduct(original.copy(expectedRevision=1,expectedStockRevision=1,commandId="update",cost="3",stock="20"))
            assertEquals("3",repo.dao.product("p")!!.cost)
            assertEquals("20",repo.dao.balance("p")!!.quantity)
            val session=Administration.session
            val generation=session.state.value.generation
            val contacts=ManagementContactsRepository(db)
            contacts.save(ManagementContacts(),generation)
            assertNotNull(contacts.read())
            assertNotNull(StockReadRepository(db).snapshot(null))
            val permit=AdminAuthorization(session,generation)
            val context=InstrumentationRegistry.getInstrumentation().targetContext
            val file=java.io.File(context.cacheDir,"temporary-admin-${java.util.UUID.randomUUID()}.mposnative")
            val password="fixture-admin".toCharArray()
            try {
                kotlinx.coroutines.withContext(com.mendelev.mpos.data.backup.BackupPassword(password)) {
                    permit.write {com.mendelev.mpos.data.backup.NativeBackupRepository(context,db).export(android.net.Uri.fromFile(file).toString())}
                }
                assertTrue(file.length()>0)
            } finally {password.fill('\u0000');file.delete()}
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
