package com.sec.domain.engine

import com.sec.domain.model.StateType
import com.sec.domain.model.WorkflowDefinition
import com.sec.domain.model.WorkflowValidationException

class GraphValidator(
    private val conditionEvaluator: ConditionEvaluator = ConditionEvaluator()
) {
    private enum class VisitState { UNVISITED, VISITING, VISITED }

    fun validate(definition: WorkflowDefinition) {
        if (definition.name.isBlank()) {
            throw WorkflowValidationException("Workflow name must not be blank")
        }
        if (definition.version.isBlank()) {
            throw WorkflowValidationException("Workflow '${definition.name}' version must not be blank")
        }
        if (definition.states.isEmpty()) {
            throw WorkflowValidationException("Workflow '${definition.name}' must define at least one state")
        }

        // 1. Verify initial_state exists
        if (!definition.states.containsKey(definition.initialState)) {
            throw WorkflowValidationException(
                "Workflow '${definition.name}' initial_state '${definition.initialState}' does not exist in states"
            )
        }

        // 2. Verify at least one END state exists
        val endStates = definition.states.values.filter { it.type == StateType.END }
        if (endStates.isEmpty()) {
            throw WorkflowValidationException(
                "Workflow '${definition.name}' must contain at least one state with type: end"
            )
        }

        // 3. Verify transitions, targets, on_timeout, and CEL syntax
        for ((stateName, node) in definition.states) {
            if (node.type == StateType.ASYNC_WAIT) {
                if (node.timeoutMs == null || node.timeoutMs <= 0) {
                    throw WorkflowValidationException(
                        "Workflow '${definition.name}' async_wait state '$stateName' must specify positive timeout_ms"
                    )
                }
                val onTimeout = node.onTimeout
                if (onTimeout != null &&
                    onTimeout != WorkflowDefinition.COMPENSATE_TARGET &&
                    !definition.states.containsKey(onTimeout)
                ) {
                    throw WorkflowValidationException(
                        "Workflow '${definition.name}' state '$stateName' has invalid on_timeout target '$onTimeout'"
                    )
                }
            }

            if (node.type == StateType.TASK && node.transitions.isEmpty()) {
                throw WorkflowValidationException(
                    "Workflow '${definition.name}' task state '$stateName' must have at least one transition"
                )
            }

            for (transition in node.transitions) {
                if (transition.target != WorkflowDefinition.COMPENSATE_TARGET &&
                    !definition.states.containsKey(transition.target)
                ) {
                    throw WorkflowValidationException(
                        "Workflow '${definition.name}' state '$stateName' has transition to unknown target '${transition.target}'"
                    )
                }
                transition.condition?.let { expr ->
                    try {
                        conditionEvaluator.validateSyntax(expr)
                    } catch (e: Exception) {
                        throw WorkflowValidationException(
                            "Workflow '${definition.name}' state '$stateName' has invalid CEL condition '$expr': ${e.message}"
                        )
                    }
                }
            }
        }

        // 4. Reject infinite cycles without a wait (async_wait) or terminal (end) state
        detectSynchronousCycles(definition)
    }

    private fun detectSynchronousCycles(definition: WorkflowDefinition) {
        val visitStates = definition.states.keys.associateWith { VisitState.UNVISITED }.toMutableMap()

        fun dfs(stateName: String) {
            val node = definition.states[stateName] ?: return
            if (node.type != StateType.TASK) {
                // ASYNC_WAIT pauses execution and END terminates it, breaking any synchronous infinite loop
                visitStates[stateName] = VisitState.VISITED
                return
            }

            visitStates[stateName] = VisitState.VISITING
            for (transition in node.transitions) {
                val target = transition.target
                if (target == WorkflowDefinition.COMPENSATE_TARGET) continue
                val targetNode = definition.states[target] ?: continue
                if (targetNode.type != StateType.TASK) continue

                when (visitStates[target]) {
                    VisitState.VISITING -> throw WorkflowValidationException(
                        "Workflow '${definition.name}' contains an infinite synchronous cycle involving state '$target' without an async_wait or end state"
                    )
                    VisitState.UNVISITED -> dfs(target)
                    VisitState.VISITED -> Unit
                    null -> Unit
                }
            }
            visitStates[stateName] = VisitState.VISITED
        }

        for (stateName in definition.states.keys) {
            if (visitStates[stateName] == VisitState.UNVISITED) {
                dfs(stateName)
            }
        }
    }
}
