package com.sec.cli

import com.sec.domain.engine.ConditionEvaluator
import com.sec.domain.engine.GraphValidator
import com.sec.domain.model.StateType
import com.sec.domain.model.WorkflowDefinition
import com.sec.infrastructure.yaml.YamlWorkflowLoader
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.File
import kotlin.system.exitProcess

object WorkflowCli {
    private val conditionEvaluator = ConditionEvaluator()
    private val loader = YamlWorkflowLoader(
        graphValidator = GraphValidator(conditionEvaluator),
        envLookup = { System.getenv(it) ?: "http://placeholder.local" }
    )
    private val json = Json { ignoreUnknownKeys = true }

    fun validatePath(path: String): List<WorkflowDefinition> {
        val target = File(path)
        require(target.exists()) { "Path does not exist: $path" }

        val files = if (target.isDirectory) {
            target.listFiles { f -> f.isFile && (f.name.endsWith(".yml") || f.name.endsWith(".yaml")) }
                ?.sortedBy { it.name }
                ?: emptyList()
        } else {
            listOf(target)
        }
        require(files.isNotEmpty()) { "No YAML workflow files found at: $path" }

        return files.map { file ->
            loader.parseAndValidate(file.readText(Charsets.UTF_8))
        }
    }

    fun toMermaid(definition: WorkflowDefinition): String {
        val sb = StringBuilder()
        sb.appendLine("flowchart TD")
        sb.appendLine("    __start((Start)) --> ${definition.initialState}")

        for ((name, node) in definition.states) {
            val shape = when (node.type) {
                StateType.TASK -> "$name[\"$name (task)\"]"
                StateType.PARALLEL -> "$name{{\"$name (parallel)\"}}"
                StateType.ASYNC_WAIT -> "$name([\"$name (async_wait)\"])"
                StateType.END -> "$name(((\"$name (end)\")))"
            }
            sb.appendLine("    $shape")

            for (transition in node.transitions) {
                val label = transition.condition?.let { "|\"${it.replace("\"", "'")}\"|" } ?: ""
                sb.appendLine("    $name -->$label ${transition.target}")
            }
            if (node.onTimeout != null) {
                sb.appendLine("    $name -.->|\"timeout\"| ${node.onTimeout}")
            }
            if (node.compensation != null) {
                sb.appendLine("    $name -.->|\"compensate\"| ${name}_COMP[\"${node.compensation.method} ${node.compensation.url}\"]")
            }
        }
        return sb.toString().trimEnd()
    }

    fun evalCel(expression: String, jsonInput: String): Boolean {
        val file = File(jsonInput)
        val rawJson = if (file.exists() && file.isFile) file.readText(Charsets.UTF_8) else jsonInput
        val payload = json.decodeFromString(JsonObject.serializer(), rawJson)
        return conditionEvaluator.evaluate(expression, payload)
    }
}

fun main(args: Array<String>) {
    if (args.isEmpty()) {
        println(
            """
            ktor-sec CLI
            Usage:
              validate <file-or-dir>          Validate workflow YAML(s), graph invariants, and CEL syntax
              mermaid <file.yml>              Generate a Mermaid flowchart diagram from a workflow YAML
              eval-cel <expr> <json-or-file>  Evaluate a CEL expression against a JSON payload
            """.trimIndent()
        )
        exitProcess(1)
    }

    when (args[0]) {
        "validate" -> {
            val path = args.getOrNull(1) ?: error("Missing <file-or-dir>")
            val defs = WorkflowCli.validatePath(path)
            defs.forEach { println("VALID: ${it.name}@${it.version} (states=${it.states.size}, sha256=${it.checksumSha256.take(12)})") }
        }
        "mermaid" -> {
            val path = args.getOrNull(1) ?: error("Missing <file.yml>")
            val def = WorkflowCli.validatePath(path).first()
            println(WorkflowCli.toMermaid(def))
        }
        "eval-cel" -> {
            val expr = args.getOrNull(1) ?: error("Missing <expr>")
            val jsonArg = args.getOrNull(2) ?: error("Missing <json-or-file>")
            println(WorkflowCli.evalCel(expr, jsonArg))
        }
        else -> {
            System.err.println("Unknown command: ${args[0]}")
            exitProcess(1)
        }
    }
}
