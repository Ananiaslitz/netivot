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
    fun `UuidV7 should generate strictly monotonic RFC 9562 UUIDs even within the same millisecond`() {
        val uuids = (1..500).map { UuidV7.generate() }
        for (i in 1 until uuids.size) {
            assertEquals(7, uuids[i].version())
            assertEquals(2, uuids[i].variant())
            assertTrue(uuids[i].toString() > uuids[i - 1].toString(), "Expected ${uuids[i]} > ${uuids[i - 1]}")
        }
    }

    @Test
    fun `JsonMerge should deep merge nested JsonObjects, support mergeAll, and enforce maxBytes and maxDepth`() {
        val base = buildJsonObject {
            put("nested", buildJsonObject { put("a", JsonPrimitive(1)) })
        }
        val overlay1 = buildJsonObject {
            put("nested", buildJsonObject { put("b", JsonPrimitive(2)) })
        }
        val overlay2 = buildJsonObject {
            put("extra", JsonPrimitive("ok"))
        }

        val merged = JsonMerge.mergeAll(base, listOf(overlay1, overlay2))
        val nested = merged["nested"]!!.jsonObject
        assertEquals(JsonPrimitive(1), nested["a"])
        assertEquals(JsonPrimitive(2), nested["b"])
        assertEquals(JsonPrimitive("ok"), merged["extra"])

        assertThrows(WorkflowValidationException::class.java) {
            JsonMerge.merge(base, overlay1, maxBytes = 10)
        }
        assertThrows(WorkflowValidationException::class.java) {
            JsonMerge.merge(base, overlay1, maxDepth = 0)
        }
    }
}
