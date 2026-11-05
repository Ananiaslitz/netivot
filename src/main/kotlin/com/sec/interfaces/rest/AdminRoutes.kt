package com.sec.interfaces.rest

import com.sec.application.usecase.AdminOperationsUseCase
import com.sec.cli.WorkflowCli
import com.sec.domain.model.ExecutionStatus
import com.sec.domain.model.WorkflowNotFoundException
import com.sec.domain.port.DefinitionRepository
import com.sec.infrastructure.security.AuthPrincipalKey
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.UUID

@Serializable
data class ForceCompensateRequest(
    val reason: String = "Manual admin compensation"
)

fun Route.adminRoutes(
    adminOperationsUseCase: AdminOperationsUseCase,
    definitionRepository: DefinitionRepository,
    json: Json = Json { ignoreUnknownKeys = true }
) {
    route("/v1/admin") {
        get("/executions") {
            val statusParam = call.request.queryParameters["status"]?.takeIf { it.isNotBlank() }
            val status = statusParam?.let {
                runCatching { ExecutionStatus.valueOf(it.uppercase()) }.getOrElse {
                    throw IllegalArgumentException("Invalid status filter: '$statusParam'")
                }
            }
            val workflowName = call.request.queryParameters["workflow"]
            val principalTenant = call.attributes.getOrNull(AuthPrincipalKey)?.tenantId
            val tenantId = principalTenant ?: call.request.queryParameters["tenant"]
            val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: 50

            val list = adminOperationsUseCase.listExecutions(status, workflowName, tenantId, limit)
                .map { it.toSnapshotResponse() }
            call.respond(HttpStatusCode.OK, list)
        }

        post("/executions/{executionId}/compensate") {
            val executionId = parseUuid(call.parameters["executionId"])
            val tenantId = call.attributes.getOrNull(AuthPrincipalKey)?.tenantId
            val raw = call.receiveText()
            val req = if (raw.isBlank()) ForceCompensateRequest() else json.decodeFromString(ForceCompensateRequest.serializer(), raw)
            val updated = adminOperationsUseCase.forceCompensate(executionId, req.reason, tenantId)
            call.respond(HttpStatusCode.OK, updated.toSnapshotResponse())
        }

        post("/executions/{executionId}/retry") {
            val executionId = parseUuid(call.parameters["executionId"])
            val tenantId = call.attributes.getOrNull(AuthPrincipalKey)?.tenantId
            val updated = adminOperationsUseCase.retryExecution(executionId, tenantId)
            call.respond(HttpStatusCode.OK, updated.toSnapshotResponse())
        }

        get("/workflows/{workflowName}/mermaid") {
            val name = call.parameters["workflowName"]
                ?: throw IllegalArgumentException("Missing workflowName")
            val def = definitionRepository.findLatest(name)
                ?: throw WorkflowNotFoundException("Workflow '$name' not found")
            call.respondText(WorkflowCli.toMermaid(def), ContentType.Text.Plain)
        }
    }

    get("/admin") {
        call.respondText(ADMIN_CONSOLE_HTML, ContentType.Text.Html)
    }
}

private fun parseUuid(raw: String?): UUID {
    if (raw.isNullOrBlank()) throw IllegalArgumentException("Missing executionId path parameter")
    return runCatching { UUID.fromString(raw) }.getOrElse {
        throw IllegalArgumentException("Invalid UUID format: '$raw'")
    }
}

private val ADMIN_CONSOLE_HTML = """
<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="UTF-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1.0" />
  <title>ktor-sec Admin Console</title>
  <script src="https://cdn.tailwindcss.com"></script>
  <script src="https://cdn.jsdelivr.net/npm/mermaid@11/dist/mermaid.min.js"></script>
</head>
<body class="bg-slate-950 text-slate-100 min-h-screen p-6">
  <div class="max-w-7xl mx-auto space-y-6">
    <header class="flex items-center justify-between border-b border-slate-800 pb-4">
      <div>
        <h1 class="text-2xl font-bold text-emerald-400">ktor-sec Admin Console</h1>
        <p class="text-sm text-slate-400">Saga Execution Coordinator — Operations, DAG & Event Audit</p>
      </div>
      <div class="flex gap-3">
        <a href="/docs" class="px-3 py-1.5 rounded bg-slate-800 hover:bg-slate-700 text-sm">API Docs</a>
        <a href="/metrics" class="px-3 py-1.5 rounded bg-slate-800 hover:bg-slate-700 text-sm">Prometheus</a>
      </div>
    </header>

    <section class="grid grid-cols-1 lg:grid-cols-3 gap-6">
      <div class="lg:col-span-2 bg-slate-900 border border-slate-800 rounded-lg p-4">
        <div class="flex items-center justify-between mb-3">
          <h2 class="font-semibold text-lg">Recent Executions</h2>
          <button onclick="loadExecutions()" class="px-3 py-1 rounded bg-emerald-600 hover:bg-emerald-500 text-sm font-medium">Refresh</button>
        </div>
        <div class="overflow-x-auto">
          <table class="w-full text-left text-sm">
            <thead class="text-slate-400 border-b border-slate-800">
              <tr>
                <th class="py-2">Execution ID</th>
                <th>Workflow</th>
                <th>Tenant</th>
                <th>State</th>
                <th>Status</th>
                <th>Actions</th>
              </tr>
            </thead>
            <tbody id="exec-tbody" class="divide-y divide-slate-800"></tbody>
          </table>
        </div>
      </div>

      <div class="bg-slate-900 border border-slate-800 rounded-lg p-4">
        <h2 class="font-semibold text-lg mb-3">Workflow DAG</h2>
        <select id="wf-select" onchange="loadMermaid()" class="w-full bg-slate-800 border border-slate-700 rounded p-2 text-sm mb-3"></select>
        <div id="mermaid-box" class="bg-white rounded p-3 overflow-auto text-slate-900"></div>
      </div>
    </section>

    <section id="details-panel" class="hidden bg-slate-900 border border-slate-800 rounded-lg p-4">
      <h2 class="font-semibold text-lg mb-2">Execution Event Trail: <span id="detail-id" class="text-emerald-400 font-mono text-sm"></span></h2>
      <pre id="detail-json" class="bg-slate-950 p-3 rounded text-xs overflow-auto max-h-96 text-slate-300"></pre>
    </section>
  </div>

  <script>
    mermaid.initialize({ startOnLoad: false, theme: 'default' });
    async function loadWorkflows() {
      const res = await fetch('/v1/workflows');
      const wfs = await res.json();
      const sel = document.getElementById('wf-select');
      sel.innerHTML = wfs.map(w => `<option value="${'$'}{w.name}">${'$'}{w.name} (${'$'}{w.version})</option>`).join('');
      if (wfs.length) loadMermaid();
    }
    async function loadMermaid() {
      const name = document.getElementById('wf-select').value;
      const res = await fetch('/v1/admin/workflows/' + name + '/mermaid');
      const text = await res.text();
      const { svg } = await mermaid.render('graph-' + Date.now(), text);
      document.getElementById('mermaid-box').innerHTML = svg;
    }
    async function loadExecutions() {
      const res = await fetch('/v1/admin/executions?limit=25');
      const list = await res.json();
      document.getElementById('exec-tbody').innerHTML = list.map(e => `
        <tr>
          <td class="py-2 font-mono text-xs"><button onclick="inspectExec('${'$'}{e.execution_id}')" class="text-sky-400 hover:underline">${'$'}{e.execution_id.slice(0, 13)}...</button></td>
          <td>${'$'}{e.workflow_name}</td>
          <td>${'$'}{e.tenant_id}</td>
          <td class="font-mono text-xs">${'$'}{e.current_state}</td>
          <td><span class="px-2 py-0.5 rounded text-xs bg-slate-800">${'$'}{e.status}</span></td>
          <td class="space-x-1">
            <button onclick="forceCompensate('${'$'}{e.execution_id}')" class="px-2 py-0.5 bg-amber-700 hover:bg-amber-600 rounded text-xs">Compensate</button>
            <button onclick="retryExec('${'$'}{e.execution_id}')" class="px-2 py-0.5 bg-sky-700 hover:bg-sky-600 rounded text-xs">Retry</button>
          </td>
        </tr>`).join('');
    }
    async function inspectExec(id) {
      const res = await fetch('/v1/executions/' + id);
      const data = await res.json();
      document.getElementById('details-panel').classList.remove('hidden');
      document.getElementById('detail-id').textContent = id;
      document.getElementById('detail-json').textContent = JSON.stringify(data, null, 2);
    }
    async function forceCompensate(id) {
      await fetch('/v1/admin/executions/' + id + '/compensate', { method: 'POST', headers: {'Content-Type':'application/json'}, body: JSON.stringify({reason:'Admin Console'}) });
      loadExecutions();
    }
    async function retryExec(id) {
      await fetch('/v1/admin/executions/' + id + '/retry', { method: 'POST' });
      loadExecutions();
    }
    loadWorkflows();
    loadExecutions();
  </script>
</body>
</html>
""".trimIndent()
