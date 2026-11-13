package com.sec.interfaces.rest

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get

fun Route.docsRoutes() {
    get("/openapi.yaml") {
        val spec = Thread.currentThread().contextClassLoader
            .getResourceAsStream("openapi/openapi.yaml")
            ?.bufferedReader(Charsets.UTF_8)
            ?.use { it.readText() }
            ?: return@get call.respondText("OpenAPI spec not found", status = HttpStatusCode.NotFound)

        call.respondText(spec, contentType = ContentType.parse("application/yaml"))
    }

    get("/docs") {
        val html = """
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <meta charset="UTF-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1.0" />
              <title>ktor-sec API Docs</title>
              <link rel="stylesheet" href="https://unpkg.com/swagger-ui-dist@5/swagger-ui.css" />
            </head>
            <body>
              <div id="swagger-ui"></div>
              <script src="https://unpkg.com/swagger-ui-dist@5/swagger-ui-bundle.js"></script>
              <script>
                window.onload = () => {
                  SwaggerUIBundle({ url: '/openapi.yaml', dom_id: '#swagger-ui' });
                };
              </script>
            </body>
            </html>
        """.trimIndent()
        call.respondText(html, contentType = ContentType.Text.Html)
    }
}
