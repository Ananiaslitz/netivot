package com.sec.domain.engine

import com.sec.infrastructure.yaml.YamlWorkflowLoader
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class InputSchemaValidatorTest {

    private val loader = YamlWorkflowLoader()

    @Test
    fun `parses input_schema from YAML and validates required, types, ranges, and pattern`() {
        val yaml = """
            name: schema-demo
            version: "1.0.0"
            initial_state: STEP_1
            input_schema:
              required:
                - amount
                - pix_key
              properties:
                amount:
                  type: number
                  minimum: 0.01
                  maximum: 10000.0
                pix_key:
                  type: string
                  min_length: 3
                  pattern: "^[a-zA-Z0-9@.+-]+$"
            states:
              STEP_1:
                type: end
                terminal_status: COMPLETED
        """.trimIndent()

        val def = loader.parseAndValidate(yaml)
        assertNotNull(def.inputSchema)
        assertEquals(listOf("amount", "pix_key"), def.inputSchema!!.required)

        // Valid payload
        InputSchemaValidator.validate(
            JsonObject(
                mapOf(
                    "amount" to JsonPrimitive(150.50),
                    "pix_key" to JsonPrimitive("alice@netivot.io")
                )
            ),
            def.inputSchema
        )

        // Missing required field
        assertThrows<IllegalArgumentException> {
            InputSchemaValidator.validate(
                JsonObject(mapOf("amount" to JsonPrimitive(100.0))),
                def.inputSchema
            )
        }

        // Below minimum
        assertThrows<IllegalArgumentException> {
            InputSchemaValidator.validate(
                JsonObject(
                    mapOf(
                        "amount" to JsonPrimitive(0.0),
                        "pix_key" to JsonPrimitive("alice@netivot.io")
                    )
                ),
                def.inputSchema
            )
        }

        // Wrong type (string instead of number)
        assertThrows<IllegalArgumentException> {
            InputSchemaValidator.validate(
                JsonObject(
                    mapOf(
                        "amount" to JsonPrimitive("100"),
                        "pix_key" to JsonPrimitive("alice@netivot.io")
                    )
                ),
                def.inputSchema
            )
        }

        // Pattern mismatch
        assertThrows<IllegalArgumentException> {
            InputSchemaValidator.validate(
                JsonObject(
                    mapOf(
                        "amount" to JsonPrimitive(50.0),
                        "pix_key" to JsonPrimitive("invalid key with spaces!")
                    )
                ),
                def.inputSchema
            )
        }
    }
}
