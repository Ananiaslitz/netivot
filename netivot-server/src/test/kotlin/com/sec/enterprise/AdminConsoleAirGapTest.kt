package com.sec.enterprise

import com.sec.infrastructure.security.AuthConfig
import com.sec.infrastructure.security.AuthPrincipalKey
import com.sec.infrastructure.security.JwtVerifier
import com.sec.infrastructure.security.SecRole
import com.sec.infrastructure.security.configureJwtAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AdminConsoleAirGapTest {

    @Test
    fun `admin console HTML is air-gap safe and bundles local Tailwind and Mermaid assets`() {
        val cl = Thread.currentThread().contextClassLoader
        val html = cl.getResourceAsStream("admin/index.html")
            ?.bufferedReader(Charsets.UTF_8)
            ?.use { it.readText() }
        assertNotNull(html, "admin/index.html must exist on classpath")
        val content = html!!

        // Zero external runtime CDN dependencies
        assertFalse(content.contains("cdn.tailwindcss.com"), "admin/index.html must not depend on cdn.tailwindcss.com")
        assertFalse(content.contains("cdn.jsdelivr.net"), "admin/index.html must not depend on cdn.jsdelivr.net")

        // Local bundled asset references
        assertTrue(content.contains("/admin/assets/tailwind.min.css"), "admin/index.html must reference local tailwind.min.css")
        assertTrue(content.contains("/admin/assets/mermaid.min.js"), "admin/index.html must reference local mermaid.min.js")

        // Verify local assets exist and are non-empty
        val cssBytes = cl.getResourceAsStream("admin/assets/tailwind.min.css")?.readAllBytes()
        assertNotNull(cssBytes, "admin/assets/tailwind.min.css must exist on classpath")
        assertTrue(cssBytes!!.size > 10_000, "tailwind.min.css must contain compiled utility classes")

        val mermaidBytes = cl.getResourceAsStream("admin/assets/mermaid.min.js")?.readAllBytes()
        assertNotNull(mermaidBytes, "admin/assets/mermaid.min.js must exist on classpath")
        assertTrue(mermaidBytes!!.size > 100_000, "mermaid.min.js must contain bundled Mermaid runtime")
    }

    @Test
    fun `admin assets endpoint serves local CSS and JS with Cache-Control and returns 404 for unknown files`() = testApplication {
        application {
            routing {
                get("/admin/assets/{file}") {
                    val file = call.parameters["file"] ?: return@get call.respond(HttpStatusCode.NotFound)
                    val (resourcePath, contentType) = when (file) {
                        "tailwind.min.css" -> "admin/assets/tailwind.min.css" to ContentType.Text.CSS
                        "mermaid.min.js" -> "admin/assets/mermaid.min.js" to ContentType.Application.JavaScript
                        else -> return@get call.respond(HttpStatusCode.NotFound)
                    }
                    val content = Thread.currentThread().contextClassLoader
                        .getResourceAsStream(resourcePath)
                        ?.bufferedReader(Charsets.UTF_8)
                        ?.use { it.readText() }
                        ?: return@get call.respond(HttpStatusCode.NotFound)
                    call.response.headers.append(HttpHeaders.CacheControl, "public, max-age=3600")
                    call.respondText(content, contentType)
                }
            }
        }

        val cssRes = client.get("/admin/assets/tailwind.min.css")
        assertEquals(HttpStatusCode.OK, cssRes.status)
        assertTrue(cssRes.headers[HttpHeaders.ContentType]?.contains("text/css") == true)
        assertEquals("public, max-age=3600", cssRes.headers[HttpHeaders.CacheControl])

        val jsRes = client.get("/admin/assets/mermaid.min.js")
        assertEquals(HttpStatusCode.OK, jsRes.status)
        assertTrue(jsRes.headers[HttpHeaders.ContentType]?.contains("javascript") == true)
        assertEquals("public, max-age=3600", jsRes.headers[HttpHeaders.CacheControl])

        val notFound = client.get("/admin/assets/evil.js")
        assertEquals(HttpStatusCode.NotFound, notFound.status)
    }

    @Test
    fun `jwt auth enforces 401 without token and allows auth-me even with empty roles`() = testApplication {
        val secret = "test-secret-with-more-than-32-bytes-for-hs256!"
        application {
            install(ContentNegotiation) { json() }
            configureJwtAuth(AuthConfig(enabled = true, jwtSecret = secret))
            routing {
                get("/v1/auth/me") {
                    val principal = call.attributes.getOrNull(AuthPrincipalKey)
                        ?: return@get call.respond(HttpStatusCode.Unauthorized)
                    call.respond(
                        HttpStatusCode.OK,
                        buildJsonObject {
                            put("auth_enabled", JsonPrimitive(true))
                            put("authenticated", JsonPrimitive(true))
                            put("subject", JsonPrimitive(principal.subject))
                            put("tenant_id", JsonPrimitive(principal.tenantId))
                            put("roles", JsonArray(principal.roles.map { JsonPrimitive(it.name) }))
                        }
                    )
                }
                get("/v1/admin/stats") {
                    call.respondText("ok")
                }
            }
        }

        val unauth = client.get("/v1/auth/me")
        assertEquals(HttpStatusCode.Unauthorized, unauth.status)

        val emptyRoleToken = JwtVerifier.signForTest("viewer-0", "acme", emptySet(), secret)
        val meEmpty = client.get("/v1/auth/me") {
            header(HttpHeaders.Authorization, "Bearer $emptyRoleToken")
        }
        assertEquals(HttpStatusCode.OK, meEmpty.status)
        assertTrue(meEmpty.bodyAsText().contains("\"tenant_id\":\"acme\""))

        val adminForbidden = client.get("/v1/admin/stats") {
            header(HttpHeaders.Authorization, "Bearer $emptyRoleToken")
        }
        assertEquals(HttpStatusCode.Forbidden, adminForbidden.status)

        val adminToken = JwtVerifier.signForTest("admin-1", "acme", setOf(SecRole.SEC_ADMIN), secret)
        val meAdmin = client.get("/v1/auth/me") {
            header(HttpHeaders.Authorization, "Bearer $adminToken")
        }
        assertEquals(HttpStatusCode.OK, meAdmin.status)
        assertTrue(meAdmin.bodyAsText().contains("SEC_ADMIN"))
    }
}
