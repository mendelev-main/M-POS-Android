package com.mendelev.mpos

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.mendelev.mpos.core.access.Administration
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.domain.shift.ShiftRules
import com.mendelev.mpos.domain.staff.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ManagementEmployeeTest {
    @Test fun oldCashierCanCloseAfterLosingAdmissionAndRateIsPrivate(): Unit = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext,CatalogDatabase::class.java).build()
        try {
            val shifts = ShiftRepository(db)
            shifts.initialize()
            val staff = EmployeeRepository(db)
            val owner = staff.snapshot().ownerId
            val generation = Administration.session.state.value.generation
            staff.commit(EmployeeCommand("staff-create",owner,EmployeeAction.Save("anna",null,"Анна","123","employee")))
            assertTrue(staff.snapshot().employees.single().cashierEligible)
            val before = shifts.snapshot()
            val shiftId = shifts.open("first-shift",before.revision,before.last?.id,"anna")
            val profile = EmployeeManagement("Бармен","123456",EmployeePay(7000,EmployeePayPeriod.SHIFT))
            val configured = EmployeeCommand("deny",owner,EmployeeAction.Configure("anna",1,"Анна","123",false,profile))
            staff.commit(configured)
            staff.commit(configured)
            val active = shifts.snapshot()
            assertEquals(shiftId,active.active?.id)
            assertFalse(staff.snapshot().employees.single().cashierEligible)
            assertEquals(EmployeeManagement(),staff.snapshot().employees.single().management)
            assertEquals(profile,staff.managementSnapshot(generation).employees.single().management)
            val document = db.workspace().document(EmployeeCodec.KEY)!!
            assertEquals(profile,EmployeeCodec.decode(document.payload).single().management)
            assertEquals(2L,EmployeeCodec.decode(document.payload).single().revision)
            val savedHistory = EmployeeCodec.decode(document.payload).single().payHistory
            assertEquals(profile.pay,savedHistory.single().pay)
            assertTrue(staff.snapshot().employees.single().payHistory.isEmpty())
            assertEquals(savedHistory,staff.managementSnapshot(generation).employees.single().payHistory)
            val closed = shifts.close("close",shiftId,active.revision,ShiftRules.token(active),active.currentCash,"anna")
            val after = shifts.snapshot()
            try {
                shifts.open("must-not-open",after.revision,closed,"anna")
                fail("A blocked cashier reopened the register")
            } catch(e: CatalogFailure) {
                assertEquals("employee",e.kind)
            }
            Administration.session.logout()
            try {
                staff.managementSnapshot(generation)
                fail("Management data was read without authorization")
            } catch(e: CatalogFailure) {
                assertEquals("access",e.kind)
            }
        } finally {
            db.close()
        }
    }
}
