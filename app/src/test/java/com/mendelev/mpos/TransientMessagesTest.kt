package com.mendelev.mpos
import com.mendelev.mpos.core.ui.TransientMessages
import kotlinx.coroutines.test.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.*
import org.junit.Test
@OptIn(ExperimentalCoroutinesApi::class)
class TransientMessagesTest {
    @Test fun resultIsRetainedUntilExitAnimationStarts()=runTest {
        val messages=TransientMessages(this)
        messages.show("Товар сохранён");runCurrent()
        advanceTimeBy(TransientMessages.VISIBLE_MS-1)
        assertEquals("Товар сохранён",messages.state.value?.message)
        assertFalse(messages.state.value!!.isError)
        advanceTimeBy(1);runCurrent();assertNull(messages.state.value)
        assertEquals(1500L,TransientMessages.VISIBLE_MS+TransientMessages.EXIT_MS)
    }
    @Test fun aRepeatedMessageRestartsTheTimer()=runTest {
        val messages=TransientMessages(this)
        messages.show("Товар сохранён");runCurrent()
        advanceTimeBy(1000);messages.show("Товар сохранён");runCurrent()
        advanceTimeBy(300);runCurrent();assertNotNull(messages.state.value)
        advanceTimeBy(TransientMessages.VISIBLE_MS-300);runCurrent();assertNull(messages.state.value)
    }
    @Test fun cancelOldResultAndDeliverErrorTone()=runTest {
        val messages=TransientMessages(this)
        messages.show("Сохранено");runCurrent();advanceTimeBy(1000)
        messages.clear();assertNull(messages.state.value)
        messages.show("Не удалось сохранить",isError=true);runCurrent()
        advanceTimeBy(300);runCurrent()
        assertTrue(messages.state.value!!.isError)
        advanceTimeBy(TransientMessages.VISIBLE_MS-300);runCurrent();assertNull(messages.state.value)
    }
}
