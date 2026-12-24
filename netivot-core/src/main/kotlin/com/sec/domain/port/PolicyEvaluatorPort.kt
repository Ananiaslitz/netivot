package com.sec.domain.port

data class PolicyInput(
    val actor: String,
    val tenantId: String,
    val action: String,
    val resource: String,
    val roles: Set<String> = emptySet(),
    val attributes: Map<String, String> = emptyMap()
)

data class PolicyDecision(
    val allowed: Boolean,
    val reason: String? = null
)

interface PolicyEvaluatorPort {
    suspend fun evaluate(input: PolicyInput): PolicyDecision
}

object AllowAllPolicyEvaluator : PolicyEvaluatorPort {
    override suspend fun evaluate(input: PolicyInput): PolicyDecision = PolicyDecision(allowed = true)
}
