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

        // 2. Verify at least one END state exists (O(1) auxiliary space)
        if (definition.states.values.none { it.type == StateType.END }) {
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

            if ((node.type == StateType.TASK || node.type == StateType.PARALLEL) && node.transitions.isEmpty()) {
                throw WorkflowValidationException(
                    "Workflow '${definition.name}' state '$stateName' must have at least one transition"
                )
            }
            if (node.type == StateType.PARALLEL && node.branches.isEmpty()) {
                throw WorkflowValidationException(
                    "Workflow '${definition.name}' parallel state '$stateName' must define at least one branch"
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

        // 4. Verify reachability from initialState (no dead states) and at least one reachable END state
        validateReachabilityAndTermination(definition)

        // 5. Reject infinite cycles without a wait (async_wait) or terminal (end) state (iterative DFS)
        detectSynchronousCycles(definition)
    }

    private fun validateReachabilityAndTermination(definition: WorkflowDefinition) {
        val visited = HashSet<String>(definition.states.size)
        val queue = ArrayDeque<String>()
        visited.add(definition.initialState)
        queue.addLast(definition.initialState)

        var endReachable = false
        while (queue.isNotEmpty()) {
            val stateName = queue.removeFirst()
            val node = definition.states[stateName] ?: continue
            if (node.type == StateType.END) {
                endReachable = true
            }

            for (transition in node.transitions) {
                val target = transition.target
                if (target != WorkflowDefinition.COMPENSATE_TARGET && visited.add(target)) {
                    queue.addLast(target)
                }
            }

            val onTimeout = node.onTimeout
            if (onTimeout != null && onTimeout != WorkflowDefinition.COMPENSATE_TARGET && visited.add(onTimeout)) {
                queue.addLast(onTimeout)
            }
        }

        if (!endReachable) {
            throw WorkflowValidationException(
                "Workflow '${definition.name}' has no reachable 'end' state from initial_state '${definition.initialState}'"
            )
        }

        val unreachable = definition.states.keys - visited
        if (unreachable.isNotEmpty()) {
            throw WorkflowValidationException(
                "Workflow '${definition.name}' contains unreachable dead states: ${unreachable.sorted()}"
            )
        }
    }

    private fun detectSynchronousCycles(definition: WorkflowDefinition) {
        val visitStates = definition.states.keys.associateWith { VisitState.UNVISITED }.toMutableMap()
        val stack = ArrayDeque<Pair<String, Int>>()

        for (startState in definition.states.keys) {
            if (visitStates[startState] != VisitState.UNVISITED) continue
            val startNode = definition.states[startState] ?: continue
            if (startNode.type != StateType.TASK && startNode.type != StateType.PARALLEL) {
                visitStates[startState] = VisitState.VISITED
                continue
            }

            visitStates[startState] = VisitState.VISITING
            stack.addLast(startState to 0)

            while (stack.isNotEmpty()) {
                val (currentName, edgeIndex) = stack.removeLast()
                val currentNode = definition.states[currentName]!!

                if (edgeIndex >= currentNode.transitions.size) {
                    visitStates[currentName] = VisitState.VISITED
                    continue
                }

                stack.addLast(currentName to (edgeIndex + 1))
                val target = currentNode.transitions[edgeIndex].target
                if (target == WorkflowDefinition.COMPENSATE_TARGET) continue
                val targetNode = definition.states[target] ?: continue
                if (targetNode.type != StateType.TASK && targetNode.type != StateType.PARALLEL) continue

                when (visitStates[target]) {
                    VisitState.VISITING -> throw WorkflowValidationException(
                        "Workflow '${definition.name}' contains an infinite synchronous cycle involving state '$target' without an async_wait or end state"
                    )
                    VisitState.UNVISITED -> {
                        visitStates[target] = VisitState.VISITING
                        stack.addLast(target to 0)
                    }
                    VisitState.VISITED, null -> Unit
                }
            }
        }
    }
}
