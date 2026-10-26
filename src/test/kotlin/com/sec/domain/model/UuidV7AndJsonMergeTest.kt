package com.sec.domain.model

import com.sec.domain.engine.JsonMerge
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class UuidV7AndJsonMergeTest {

    @Test
    fun `UuidV7 should generate RFC 9562 version 7 variant 2 UUIDs in monotonic order`() {
        val u1 = UuidV7.generate()
        Thread.sleep(2)
        val u2 = UuidV7.generate()

        assertEquals(7, u1.version())
        assertEquals(2, u1.variant())
        assertEquals(7, u2.version())
        assertEquals(2, u2.variant())
        assertTrue(u2.toString() > u1.toString(), "Expected $u2 > $u1")
    }

    @Test
    fun `JsonMerge should deep merge nested JsonObjects and enforce maxBytes`() {
        val base = buildJsonObject {
            put("nested", buildJsonObject { put("a", JsonPrimitive(1)) })
        }
        val overlay = buildJsonObject {
            put("nested", buildJsonObject { put("b", JsonPrimitive(2)) })
        }

        val merged = JsonMerge.merge(base, overlay)
        val nested = merged["nested"]!!.jsonObject
        assertEquals(JsonPrimitive(1), nested["a"])
        assertEquals(JsonPrimitive(2), nested["b"])

        assertThrows(WorkflowValidationException::class.java) {
            JsonMerge.merge(base, overlay, maxBytes = 10)
        }
    }
}
