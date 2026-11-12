package com.sec.cli

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WorkflowCliTest {

    @Test
    fun `validatePath should validate all bundled workflows and generate Mermaid`() {
        val defs = WorkflowCli.validatePath("../ktor-sec-server/src/main/resources/workflows")
        assertTrue(defs.any { it.name == "pix-cashout" })
        assertTrue(defs.any { it.name == "pix-refund" })

        val mermaid = WorkflowCli.toMermaid(defs.first { it.name == "pix-cashout" })
        assertTrue(mermaid.contains("flowchart TD"))
        assertTrue(mermaid.contains("VALIDATE_ACCOUNT"))
        assertTrue(mermaid.contains("HOLD_FUNDS"))
        assertTrue(mermaid.contains("DISPATCH_SPI"))
    }

    @Test
    fun `evalCel should evaluate CEL expression against inline JSON`() {
        assertTrue(
            WorkflowCli.evalCel(
                "payload.refund_amount > payload.remaining_amount",
                """{"refund_amount": 150.0, "remaining_amount": 100.0}"""
            )
        )
        assertFalse(
            WorkflowCli.evalCel(
                "payload.refund_amount > payload.remaining_amount",
                """{"refund_amount": 50.0, "remaining_amount": 100.0}"""
            )
        )
    }
}
