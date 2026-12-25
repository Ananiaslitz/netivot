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

        // 3. Verify transitions, targets, shadowing, on_timeout, and CEL syntax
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
            if (node.type == StateType.TIMER) {
                if (node.durationMs == null || node.durationMs <= 0) {
                    throw WorkflowValidationException(
                        "Workflow '${definition.name}' timer state '$stateName' must specify positive duration_ms"
                    )
                }
                if (node.onTimeout == null && node.transitions.isEmpty()) {
                    throw WorkflowValidationException(
                        "Workflow '${definition.name}' timer state '$stateName' must declare on_timeout or a transition"
                    )
                }
                val timerOnTimeout = node.onTimeout
                if (timerOnTimeout != null &&
                    timerOnTimeout != WorkflowDefinition.COMPENSATE_TARGET &&
                    !definition.states.containsKey(timerOnTimeout)
                ) {
                    throw WorkflowValidationException(
                        "Workflow '${definition.name}' timer state '$stateName' has invalid on_timeout target '$timerOnTimeout'"
                    )
                }
            }
            if (node.type == StateType.CHILD_WORKFLOW && node.childWorkflow.isNullOrBlank()) {
                throw WorkflowValidationException(
                    "Workflow '${definition.name}' child_workflow state '$stateName' must specify child_workflow"
                )
            }
            if (node.type == StateType.MAP) {
                if (node.itemsPath.isNullOrBlank()) {
                    throw WorkflowValidationException(
                        "Workflow '${definition.name}' map state '$stateName' must specify items_path"
                    )
                }
                if (node.maxConcurrency != null && node.maxConcurrency <= 0) {
                    throw WorkflowValidationException(
                        "Workflow '${definition.name}' map state '$stateName' max_concurrency must be positive"
                    )
                }
                if (node.action == null) {
                    throw WorkflowValidationException(
                        "Workflow '${definition.name}' map state '$stateName' must specify action"
                    )
                }
            }

            if (node.type == StateType.HUMAN_TASK) {
                val slaMs = node.humanTask?.slaMs
                if (slaMs != null && slaMs <= 0) {
                    throw WorkflowValidationException(
                        "Workflow '${definition.name}' human_task state '$stateName' must specify positive sla_ms"
                    )
                }
                val breachTarget = node.humanTask?.onSlaBreach
                if (breachTarget != null &&
                    breachTarget != WorkflowDefinition.COMPENSATE_TARGET &&
                    !definition.states.containsKey(breachTarget)
                ) {
                    throw WorkflowValidationException(
                        "Workflow '${definition.name}' human_task state '$stateName' has invalid on_sla_breach '$breachTarget'"
                    )
                }
                if (node.transitions.isEmpty()) {
                    throw WorkflowValidationException(
                        "Workflow '${definition.name}' human_task state '$stateName' must have at least one transition"
                    )
                }
            }

            if (node.type == StateType.END && (node.transitions.isNotEmpty() || node.onTimeout != null)) {
                throw WorkflowValidationException(
                    "Workflow '${definition.name}' end state '$stateName' must not declare transitions or on_timeout"
                )
            }
            if ((node.type == StateType.TASK || node.type == StateType.PARALLEL || node.type == StateType.CHILD_WORKFLOW || node.type == StateType.MAP) && node.transitions.isEmpty()) {
                throw WorkflowValidationException(
                    "Workflow '${definition.name}' state '$stateName' must have at least one transition"
                )
            }
            if (node.type == StateType.PARALLEL && node.branches.isEmpty()) {
                throw WorkflowValidationException(
                    "Workflow '${definition.name}' parallel state '$stateName' must define at least one branch"
                )
            }

            var seenUnconditional = false
            for (transition in node.transitions) {
                if (seenUnconditional) {
                    throw WorkflowValidationException(
                        "Workflow '${definition.name}' state '$stateName' has unreachable shadowed transition to '${transition.target}' after an unconditional transition"
                    )
                }
                if (transition.condition == null) {
                    seenUnconditional = true
                }

                if (transition.target != WorkflowDefinition.COMPENSATE_TARGET &&
                    !definition.states.containsKey(transition.target)
                ) {
                    throw WorkflowValidationException(
                        "Workflow '${definition.name}' state '$stateName' has transition to unknown target '${transition.target}'"
                    )
                }
                transition.condition?.let { expr ->
                    if (node.type == StateType.TIMER) {
                        throw WorkflowValidationException(
                            "Workflow '${definition.name}' timer state '$stateName' must not declare conditional transitions"
                        )
                    }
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

        // 4. Verify forward reachability from initialState AND co-reachability to END/COMPENSATE (no dead-ends/livelocks)
        validateReachabilityAndCoReachability(definition)

        // 5. Reject infinite cycles without a wait (async_wait) or terminal (end) state (iterative DFS)
        detectSynchronousCycles(definition)
    }

    private fun validateReachabilityAndCoReachability(definition: WorkflowDefinition) {
        val visited = HashSet<String>(definition.states.size)
        val queue = ArrayDeque<String>()
        visited.add(definition.initialState)
        queue.addLast(definition.initialState)

        // Build reverse adjacency graph G^T for co-reachability check
        val reverseAdj = HashMap<String, MutableList<String>>(definition.states.size)
        val coQueue = ArrayDeque<String>()
        val coReachable = HashSet<String>(definition.states.size)

        while (queue.isNotEmpty()) {
            val stateName = queue.removeFirst()
            val node = definition.states[stateName] ?: continue
            var canTerminateDirectly = node.type == StateType.END

            for (transition in node.transitions) {
                val target = transition.target
                if (target == WorkflowDefinition.COMPENSATE_TARGET) {
                    canTerminateDirectly = true
                } else {
                    reverseAdj.getOrPut(target) { mutableListOf() }.add(stateName)
                    if (visited.add(target)) queue.addLast(target)
                }
            }

            val onTimeout = node.onTimeout ?: node.humanTask?.onSlaBreach
            if (onTimeout != null) {
                if (onTimeout == WorkflowDefinition.COMPENSATE_TARGET) {
                    canTerminateDirectly = true
                } else {
                    reverseAdj.getOrPut(onTimeout) { mutableListOf() }.add(stateName)
                    if (visited.add(onTimeout)) queue.addLast(onTimeout)
                }
            }

            if (canTerminateDirectly && coReachable.add(stateName)) {
                coQueue.addLast(stateName)
            }
        }

        val unreachable = definition.states.keys - visited
        if (unreachable.isNotEmpty()) {
            throw WorkflowValidationException(
                "Workflow '${definition.name}' contains unreachable dead states: ${unreachable.sorted()}"
            )
        }

        while (coQueue.isNotEmpty()) {
            val curr = coQueue.removeFirst()
            for (pred in reverseAdj[curr].orEmpty()) {
                if (coReachable.add(pred)) {
                    coQueue.addLast(pred)
                }
            }
        }

        val deadEnds = visited - coReachable
        if (deadEnds.isNotEmpty()) {
            throw WorkflowValidationException(
                "Workflow '${definition.name}' contains dead-end states with no path to an end/compensate state: ${deadEnds.sorted()}"
            )
        }
    }

    private fun detectSynchronousCycles(definition: WorkflowDefinition) {
        val visitStates = definition.states.keys.associateWith { VisitState.UNVISITED }.toMutableMap()
        val stack = ArrayDeque<Pair<String, Int>>()

        for (startState in definition.states.keys) {
            if (visitStates[startState] != VisitState.UNVISITED) continue
            val startNode = definition.states[startState] ?: continue
            val isSync = startNode.type == StateType.TASK || startNode.type == StateType.PARALLEL ||
                startNode.type == StateType.CHILD_WORKFLOW || startNode.type == StateType.MAP
            if (!isSync || startNode.action?.taskQueue != null) {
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
                val targetIsSync = targetNode.type == StateType.TASK || targetNode.type == StateType.PARALLEL ||
                    targetNode.type == StateType.CHILD_WORKFLOW || targetNode.type == StateType.MAP
                if (!targetIsSync || targetNode.action?.taskQueue != null) continue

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
