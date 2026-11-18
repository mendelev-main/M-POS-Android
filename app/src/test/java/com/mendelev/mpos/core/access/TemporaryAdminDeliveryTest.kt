package com.mendelev.mpos.core.access

import com.mendelev.mpos.feature.access.TemporaryAdminAccess
import com.mendelev.mpos.telegram.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TemporaryAdminDeliveryTest {
    @Test fun ownerDeliveryAndConfigurationChangeGuard()=runBlocking {
        var binding="dataset-owner-v1";var captured=""
        val s=AdminSession(PasswordVerifier {false}) {0}
        val owner=TelegramSettings(botToken="1:fixture-token-not-real-123456",chatId="123",ownerChatId="123",threadId="")
        val access=TemporaryAdminAccess({owner to binding},s,TelegramTransport {settings,message->
            assertEquals("123",settings.chatId);assertEquals("",settings.threadId)
            captured=Regex("<code>([0-9]{4})</code>").find(message.text)!!.groupValues[1]
            binding="changed-owner"
        })
        assertTrue(access.available());assertTrue(runCatching {access.request()}.isFailure)
        assertFalse(s.loginTemporary(captured.toCharArray(),"dataset-owner-v1"))
    }
    @Test fun deliverySuccessEnablesOnlyReturnedCodeWithoutFullPassword()=runBlocking {
        var captured="";val s=AdminSession(PasswordVerifier {false}) {0}
        val access=TemporaryAdminAccess({TelegramSettings(chatId="123") to "owner"},s,TelegramTransport {_,message->
            captured=Regex("<code>([0-9]{4})</code>").find(message.text)!!.groupValues[1]
        })
        access.request();assertTrue(access.login(captured.toCharArray()))
        try {assertEquals(AdminAccess.TEMPORARY,s.state.value.access)} finally {s.logout()}
    }
}
