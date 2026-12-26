package com.sec.enterprise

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
}
