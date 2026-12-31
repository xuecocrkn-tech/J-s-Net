/*
 * SPDX-License-Identifier: LicenseRef-All-Rights-Reserved
 *
 * Copyright (C) 2026 jvpts11
 *
 * This file is part of J's Net.
 */
package dev.jstech.jnet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

final class PastebinHttpMockServerTest {

    @Test
    void postsUtf8FormToMockServerAndReadsPasteUrl() throws Exception {
        final AtomicReference<String> method = new AtomicReference<>();
        final AtomicReference<String> contentType = new AtomicReference<>();
        final AtomicReference<String> body = new AtomicReference<>();
        final HttpServer server = server(exchange -> {
            method.set(exchange.getRequestMethod());
            contentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(exchange, 200, "https://pastebin.com/AbCd1234");
        });
        try {
            final HttpService.Response response = HttpService.requestForTest(endpoint(server, "/api/api_post.php"),
                    "POST", "api_option=paste&api_paste_code=hello+world".getBytes(StandardCharsets.UTF_8),
                    HttpService.MAX_BODY_BYTES);

            assertEquals("POST", method.get());
            assertTrue(contentType.get().startsWith("application/x-www-form-urlencoded"));
            assertEquals("api_option=paste&api_paste_code=hello+world", body.get());
            assertEquals(200, response.statusCode());
            assertEquals("https://pastebin.com/AbCd1234", response.body());
            assertEquals("AbCd1234", PastebinCommand.pasteCodeFromResponse(response.body()));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void postsAuthenticatedRawPasteRequestToApiEndpoint() throws Exception {
        final AtomicReference<String> path = new AtomicReference<>();
        final AtomicReference<String> body = new AtomicReference<>();
        final HttpServer server = server(exchange -> {
            path.set(exchange.getRequestURI().getPath());
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(exchange, 200, "Sigma# source");
        });
        try {
            final byte[] form = PastebinCommand.authenticatedRawForm("dev-key", "user-key", "AbCd1234")
                    .getBytes(StandardCharsets.UTF_8);
            final HttpService.Response response = HttpService.requestForTest(
                    endpoint(server, "/api/api_raw.php"), "POST", form, HttpService.MAX_BODY_BYTES);

            assertEquals("/api/api_raw.php", path.get());
            assertEquals("api_option=show_paste&api_dev_key=dev-key&api_user_key=user-key&api_paste_key=AbCd1234",
                    body.get());
            assertEquals(200, response.statusCode());
            assertEquals("Sigma# source", response.body());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void getsRawPasteAndPreservesNotFoundStatusFromMockServer() throws Exception {
        final AtomicReference<String> path = new AtomicReference<>();
        final HttpServer server = server(exchange -> {
            path.set(exchange.getRequestURI().getPath());
            if (path.get().endsWith("AbCd1234")) {
                respond(exchange, 200, "class Main { }");
            } else {
                respond(exchange, 404, "Not Found");
            }
        });
        try {
            final HttpService.Response found = HttpService.requestForTest(endpoint(server, "/raw/AbCd1234"),
                    "GET", new byte[0], HttpService.MAX_BODY_BYTES);
            assertEquals("/raw/AbCd1234", path.get());
            assertEquals(200, found.statusCode());
            assertEquals("class Main { }", found.body());

            final HttpService.Response missing = HttpService.requestForTest(endpoint(server, "/raw/Missing1"),
                    "GET", new byte[0], HttpService.MAX_BODY_BYTES);
            assertEquals(404, missing.statusCode());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejectsResponseLargerThanOperationLimit() throws Exception {
        final HttpServer server = server(exchange -> respond(exchange, 200, "0123456789"));
        try {
            assertThrows(IllegalArgumentException.class,
                    () -> HttpService.requestForTest(endpoint(server, "/too-large"), "GET", new byte[0], 5));
        } finally {
            server.stop(0);
        }
    }

    private static HttpServer server(final com.sun.net.httpserver.HttpHandler handler) throws Exception {
        final HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", handler);
        server.start();
        return server;
    }

    private static URI endpoint(final HttpServer server, final String path) {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + path);
    }

    private static void respond(final com.sun.net.httpserver.HttpExchange exchange, final int status,
                                final String content) throws java.io.IOException {
        final byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }
}
