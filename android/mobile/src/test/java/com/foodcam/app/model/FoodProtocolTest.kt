/** 关键协议测试：有效类别、非法输入、私有地址及旧结果去重。 */
package com.foodcam.app.model

import org.junit.Assert.*
import org.junit.Test

class FoodProtocolTest {
    @Test fun allLabelsAreRecognizedAndFitDefaultMtu() {
        assertEquals(7, FoodProtocol.labels.size)
        FoodProtocol.labels.forEach { (label, name) ->
            val packet = "OK:$label"
            assertTrue(packet.toByteArray().size <= 20)
            assertEquals(FoodProtocol.Message.Result(label, name), FoodProtocol.parse(packet))
        }
    }
    @Test fun malformedAndUnknownLabelsAreRejected() {
        listOf("", "OK:toast", "OK:rice\n", "OK:rice extra", "OK:大米饭", "ERR:", "x".repeat(21)).forEach {
            assertEquals(it, FoodProtocol.Message.Invalid, FoodProtocol.parse(it))
        }
        assertTrue(FoodProtocol.parse("ERR:HTTP_401") is FoodProtocol.Message.Failure)
        assertEquals(FoodProtocol.Message.Busy, FoodProtocol.parse("BUSY"))
    }
    @Test fun previewAcceptsOnlyNumericPrivateAddresses() {
        listOf("192.168.43.27", "10.2.3.4", "172.16.0.2", "172.31.255.254").forEach { assertEquals(it, FoodProtocol.privateIp(it)) }
        listOf("8.8.8.8", "127.0.0.1", "169.254.1.2", "172.15.1.2", "172.32.1.2", "192.168.1.300",
            "192.168.01.1", "192.168.1.2:80", "example.com", "http://192.168.1.2", "10.1.2.3/stream").forEach { assertNull(it, FoodProtocol.privateIp(it)) }
    }
    @Test fun previousResultsAreNotSavedAsNewRecognition() {
        val session = RecognitionSession()
        val result = FoodProtocol.Message.Result("rice", "大米饭")
        assertFalse(session.observe(result))
        assertTrue(session.begin())
        assertFalse(session.begin())
        assertFalse(session.observe(FoodProtocol.Message.Busy))
        assertTrue(session.observe(result))
        assertFalse(session.observe(result))
        assertFalse(session.pending)
    }
    @Test fun terminalWithoutBusyIsConservativeAndErrorsReleaseSession() {
        val session = RecognitionSession()
        session.begin()
        assertFalse(session.observe(FoodProtocol.Message.Result("rice", "大米饭")))
        assertTrue(session.begin())
        session.observe(FoodProtocol.Message.Busy)
        assertFalse(session.observe(FoodProtocol.Message.Failure("WIFI", "offline")))
        assertFalse(session.pending)
        session.begin(); session.reset()
        assertFalse(session.pending)
    }
}
