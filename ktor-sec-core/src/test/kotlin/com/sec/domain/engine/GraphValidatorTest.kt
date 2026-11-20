package com.sec.domain.engine

import com.sec.domain.model.ExecutionStatus
import com.sec.domain.model.StateNode
import com.sec.domain.model.StateType
import com.sec.domain.model.Transition
import com.sec.domain.model.WorkflowDefinition
import com.sec.domain.model.WorkflowValidationException
import com.sec.infrastructure.yaml.YamlWorkflowLoader
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class GraphValidatorTest {

    private val validator = GraphValidator()

    @Test
    fun `should reject workflow when initial_state does not exist`() {
        val def = WorkflowDefinition(
            name = "invalid-init",
            version = "1.0.0",
            initialState = "MISSING",
            states = mapOf(
                "END_OK" to StateNode(name = "END_OK", type = StateType.END, terminalStatus = ExecutionStatus.COMPLETED)
            ),
            checksumSha256 = "abc",
            rawYaml = ""
        )

        assertThrows(WorkflowValidationException::class.java) {
            validator.validate(def)
        }
    }

    @Test
    fun `should reject workflow when transition target is unknown`() {
        val def = WorkflowDefinition(
            name = "invalid-target",
            version = "1.0.0",
            initialState = "START",
            states = mapOf(
                "START" to StateNode(
                    name = "START",
                    type = StateType.TASK,
                    transitions = listOf(Transition(target = "GHOST"))
                ),
                "END_OK" to StateNode(name = "END_OK", type = StateType.END, terminalStatus = ExecutionStatus.COMPLETED)
            ),
            checksumSha256 = "abc",
            rawYaml = ""
        )

        assertThrows(WorkflowValidationException::class.java) {
            validator.validate(def)
        }
    }

    @Test
    fun `should reject workflow without any end state`() {
        val def = WorkflowDefinition(
            name = "no-end",
            version = "1.0.0",
            initialState = "WAIT",
            states = mapOf(
                "WAIT" to StateNode(
                    name = "WAIT",
                    type = StateType.ASYNC_WAIT,
                    timeoutMs = 1000L,
                    onTimeout = WorkflowDefinition.COMPENSATE_TARGET,
                    transitions = listOf(Transition(target = "WAIT"))
                )
            ),
            checksumSha256 = "abc",
            rawYaml = ""
        )

        assertThrows(WorkflowValidationException::class.java) {
            validator.validate(def)
        }
    }

    @Test
    fun `should reject workflow with infinite synchronous task cycle`() {
        val def = WorkflowDefinition(
            name = "sync-cycle",
            version = "1.0.0",
            initialState = "STEP_A",
            states = mapOf(
                "STEP_A" to StateNode(
                    name = "STEP_A",
                    type = StateType.TASK,
                    transitions = listOf(Transition(target = "STEP_B"))
                ),
                "STEP_B" to StateNode(
                    name = "STEP_B",
                    type = StateType.TASK,
                    transitions = listOf(Transition(target = "STEP_A"))
                ),
                "END_OK" to StateNode(name = "END_OK", type = StateType.END, terminalStatus = ExecutionStatus.COMPLETED)
            ),
            checksumSha256 = "abc",
            rawYaml = ""
        )

        assertThrows(WorkflowValidationException::class.java) {
            validator.validate(def)
        }
    }

    @Test
    fun `should reject workflow with unreachable dead state`() {
        val def = WorkflowDefinition(
            name = "dead-state",
            version = "1.0.0",
            initialState = "START",
            states = mapOf(
                "START" to StateNode(
                    name = "START",
                    type = StateType.TASK,
                    transitions = listOf(Transition(target = "END_OK"))
                ),
                "ORPHAN" to StateNode(
                    name = "ORPHAN",
                    type = StateType.TASK,
                    transitions = listOf(Transition(target = "END_OK"))
                ),
                "END_OK" to StateNode(name = "END_OK", type = StateType.END, terminalStatus = ExecutionStatus.COMPLETED)
            ),
            checksumSha256 = "abc",
            rawYaml = ""
        )

        assertThrows(WorkflowValidationException::class.java) {
            validator.validate(def)
        }
    }

    @Test
    fun `should reject workflow when no end state is reachable from initial_state`() {
        val def = WorkflowDefinition(
            name = "unreachable-end",
            version = "1.0.0",
            initialState = "WAIT_LOOP",
            states = mapOf(
                "WAIT_LOOP" to StateNode(
                    name = "WAIT_LOOP",
                    type = StateType.ASYNC_WAIT,
                    timeoutMs = 1000L,
                    onTimeout = WorkflowDefinition.COMPENSATE_TARGET,
                    transitions = listOf(Transition(target = "WAIT_LOOP"))
                ),
                "UNREACHABLE_END" to StateNode(
                    name = "UNREACHABLE_END",
                    type = StateType.END,
                    terminalStatus = ExecutionStatus.COMPLETED
                )
            ),
            checksumSha256 = "abc",
            rawYaml = ""
        )

        assertThrows(WorkflowValidationException::class.java) {
            validator.validate(def)
        }
    }

    @Test
    fun `should reject workflow with shadowed transition after catch-all`() {
        val def = WorkflowDefinition(
            name = "shadowed",
            version = "1.0.0",
            initialState = "START",
            states = mapOf(
                "START" to StateNode(
                    name = "START",
                    type = StateType.TASK,
                    transitions = listOf(
                        Transition(condition = null, target = "END_OK"),
                        Transition(condition = "payload.ok == true", target = "END_OK")
                    )
                ),
                "END_OK" to StateNode(name = "END_OK", type = StateType.END, terminalStatus = ExecutionStatus.COMPLETED)
            ),
            checksumSha256 = "abc",
            rawYaml = ""
        )

        assertThrows(WorkflowValidationException::class.java) {
            validator.validate(def)
        }
    }

    @Test
    fun `should reject workflow with dead-end async_wait state`() {
        val def = WorkflowDefinition(
            name = "dead-end-wait",
            version = "1.0.0",
            initialState = "START",
            states = mapOf(
                "START" to StateNode(
                    name = "START",
                    type = StateType.TASK,
                    transitions = listOf(
                        Transition(condition = "payload.ok == true", target = "END_OK"),
                        Transition(target = "TRAPPED_WAIT")
                    )
                ),
                "TRAPPED_WAIT" to StateNode(
                    name = "TRAPPED_WAIT",
                    type = StateType.ASYNC_WAIT,
                    timeoutMs = 1000L,
                    onTimeout = "TRAPPED_WAIT",
                    transitions = listOf(Transition(target = "TRAPPED_WAIT"))
                ),
                "END_OK" to StateNode(name = "END_OK", type = StateType.END, terminalStatus = ExecutionStatus.COMPLETED)
            ),
            checksumSha256 = "abc",
            rawYaml = ""
        )

        assertThrows(WorkflowValidationException::class.java) {
            validator.validate(def)
        }
    }

    @Test
    fun `should load and validate bundled pix-cashout and pix-refund workflows`() {
        val loader = YamlWorkflowLoader(validator) { "http://localhost:8081" }
        val dir = java.io.File("../ktor-sec-server/src/main/resources/workflows")
        val workflows = dir.listFiles { f -> f.isFile && f.name.endsWith(".yml") }!!
            .sortedBy { it.name }
            .map { loader.parseAndValidate(it.readText(Charsets.UTF_8)) }
        assertEquals(listOf("pix-cashout", "pix-refund"), workflows.map { it.name })
    }
}
