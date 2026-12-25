package com.sec.domain.model

enum class StateType {
    TASK,
    ASYNC_WAIT,
    PARALLEL,
    TIMER,
    CHILD_WORKFLOW,
    MAP,
    HUMAN_TASK,
    END
}

data class ActionSpec(
    val method: String = "POST",
    val url: String = "",
    val timeoutMs: Long = 5000L,
    val retries: Int = 0,
    val compensation: ActionSpec? = null,
    val taskQueue: String? = null
)

data class Transition(
    val condition: String? = null,
    val target: String
)

data class HumanTaskSpec(
    val title: String,
    val assignee: String? = null,
    val candidateGroups: List<String> = emptyList(),
    val slaMs: Long? = null,
    val onSlaBreach: String? = null,
    val formSchemaJson: String? = null
)

data class StateNode(
    val name: String,
    val type: StateType,
    val action: ActionSpec? = null,
    val branches: List<ActionSpec> = emptyList(),
    val compensation: ActionSpec? = null,
    val timeoutMs: Long? = null,
    val onTimeout: String? = null,
    val terminalStatus: ExecutionStatus? = null,
    val transitions: List<Transition> = emptyList(),
    val durationMs: Long? = null,
    val childWorkflow: String? = null,
    val itemsPath: String? = null,
    val maxConcurrency: Int? = null,
    val humanTask: HumanTaskSpec? = null
)

data class InputPropertySchema(
    val type: String, // string, number, integer, boolean, object, array
    val minimum: Double? = null,
    val maximum: Double? = null,
    val minLength: Int? = null,
    val maxLength: Int? = null,
    val pattern: String? = null
)

data class InputSchema(
    val required: List<String> = emptyList(),
    val properties: Map<String, InputPropertySchema> = emptyMap()
)

data class WorkflowDefinition(
    val name: String,
    val version: String,
    val initialState: String,
    val states: Map<String, StateNode>,
    val checksumSha256: String,
    val rawYaml: String,
    val inputSchema: InputSchema? = null
) {
    companion object {
        const val COMPENSATE_TARGET = "COMPENSATE"
    }
}
