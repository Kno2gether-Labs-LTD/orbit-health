package dev.avijit.orbit.server.api

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SmallMultipartTest {
    private fun body(vararg parts: String) = (parts.joinToString("") { "--XyZ\r\n$it\r\n" } + "--XyZ--\r\n").toByteArray(Charsets.ISO_8859_1)

    @Test fun readsQuotedAndBareNamesWithFilenames() {
        val b = body(
            "Content-Disposition: form-data; name=\"meta\"\r\nContent-Type: application/json\r\n\r\n{\"kind\":\"MEAL\"}",
            "Content-Disposition: form-data; filename=\"p.jpg\"; name=photo\r\nContent-Type: image/jpeg\r\n\r\nAB\r\nCD",
        )
        val parts = SmallMultipart.parse(b, "XyZ")!!
        assertEquals("{\"kind\":\"MEAL\"}", parts.getValue("meta").toString(Charsets.UTF_8))
        assertArrayEquals("AB\r\nCD".toByteArray(), parts.getValue("photo"))
    }

    @Test fun refusesMalformedBodiesAndOtherTypes() {
        assertNull(SmallMultipart.parse("no boundary here".toByteArray(), "XyZ"))
        assertNull(SmallMultipart.parse("--XyZ\r\nContent-Disposition: form-data; name=a\r\n\r\nunterminated".toByteArray(), "XyZ"))
        assertEquals("XyZ", SmallMultipart.boundary("multipart/form-data; boundary=\"XyZ\""))
        assertNull(SmallMultipart.boundary("application/json"))
        assertNull(SmallMultipart.boundary("multipart/form-data"))
    }
}
