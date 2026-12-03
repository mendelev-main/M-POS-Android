package com.mendelev.mpos

import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.domain.management.IndirectExpense
import com.mendelev.mpos.domain.management.IndirectExpensePeriod
import org.junit.Assert.*
import org.junit.Test

class ManagementContactsCodecTest {
    @Test fun ownerNameRoundTripsAndOldContactsHaveNoName() {
        val old = ManagementContacts(owner=ManagementContact("owner","123","owner@example.com","123456"))
        val decoded = ManagementContactsCodec.decode(ManagementContactsCodec.encode(old),0)
        assertEquals("",decoded.owner.name)
        val edited = decoded.copy(owner=decoded.owner.copy(name="Анна Иванова"))
        assertEquals(edited,ManagementContactsCodec.decode(ManagementContactsCodec.encode(edited),0))
    }

    @Test fun ownerAndSeveralAdministratorsRoundTripIndependently() {
        val contacts=ManagementContacts(7,ManagementContact("owner","+375291234567","owner@example.com","123456"),
            listOf(ManagementContact("a","","+admin@example.com","-123"),ManagementContact("b","+375331234567")))
        assertEquals(contacts,ManagementContactsCodec.decode(ManagementContactsCodec.encode(contacts),7))
        assertEquals(ManagementContacts(),ManagementContactsCodec.decode(ManagementContactsCodec.encode(ManagementContacts()),0))
    }
    @Test fun duplicateIdsAndInvalidContactFieldsAreRejected() {
        listOf(
            ManagementContacts(administrators=listOf(ManagementContact("owner"))),
            ManagementContacts(administrators=listOf(ManagementContact("a"),ManagementContact("a"))),
            ManagementContacts(owner=ManagementContact("other")),
            ManagementContacts(owner=ManagementContact("owner",email="broken")),
            ManagementContacts(owner=ManagementContact("owner",telegramId="user_name"))
        ).forEach {assertTrue(runCatching {ManagementContactsCodec.encode(it)}.isFailure)}
    }

    @Test fun expensesRoundTripInMinorUnitsAndPreserveOwner() {
        val old = ManagementContacts(owner=ManagementContact("owner",name="Иван Петров"))
        val loaded = ManagementContactsCodec.decode(ManagementContactsCodec.encode(old),0)
        assertTrue(loaded.indirectExpenses.isEmpty())
        val expenses = listOf(
            IndirectExpense("power","Электроэнергия",150000,IndirectExpensePeriod.MONTH),
            IndirectExpense("water","Водоснабжение",20050,IndirectExpensePeriod.SHIFT))
        val current = loaded.copy(indirectExpenses=expenses)
        assertEquals(current,ManagementContactsCodec.decode(ManagementContactsCodec.encode(current),0))
        assertTrue(runCatching {ManagementContactsCodec.encode(current.copy(indirectExpenses=expenses+expenses.first()))}.isFailure)
        assertTrue(runCatching {ManagementContactsCodec.encode(current.copy(indirectExpenses=listOf(expenses.first().copy(amountMinor=0))))}.isFailure)
    }
}
