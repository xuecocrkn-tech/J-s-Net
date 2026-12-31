/*
 * SPDX-License-Identifier: LicenseRef-All-Rights-Reserved
 *
 * Copyright (C) 2026 jvpts11
 *
 * This file is part of J's Net.
 */
package dev.jstech.jnet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

final class HttpServiceTest {

    @Test
    void parsesFixedLengthResponseAndNormalizesHeaderNames() throws Exception {
        final HttpService.Response response = parse("HTTP/1.1 200 OK\r\n"
                + "Content-Type: text/plain; charset=utf-8\r\n"
                + "Content-Length: 5\r\n"
                + "X-Test: yes\r\n\r\nhello");

        assertEquals(200, response.statusCode());
        assertEquals("hello", response.body());
        assertEquals("text/plain; charset=utf-8", response.contentType());
    }

    @Test
    void parsesInterimResponsesAndChunkedBodies() throws Exception {
        final HttpService.Response response = parse("HTTP/1.1 100 Continue\r\n\r\n"
                + "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n"
                + "4;ext=x\r\nWiki\r\n5\r\npedia\r\n0\r\nX-Trailer: accepted\r\n\r\n");

        assertEquals(200, response.statusCode());
        assertEquals("Wikipedia", response.body());
    }

    @Test
    void rejectsDeclaredBodyAboveLimitBeforeReadingIt() {
        final String response = "HTTP/1.1 200 OK\r\nContent-Length: "
                + (HttpService.MAX_BODY_BYTES + 1) + "\r\n\r\n";

        assertThrows(IllegalArgumentException.class, () -> parse(response));
    }

    @Test
    void rejectsTruncatedFixedLengthBody() {
        assertThrows(java.io.EOFException.class,
                () -> parse("HTTP/1.1 200 OK\r\nContent-Length: 4\r\n\r\nabc"));
    }

    @Test
    void rejectsCompressedResponsesRatherThanReturningCorruptText() {
        assertThrows(IllegalArgumentException.class,
                () -> parse("HTTP/1.1 200 OK\r\nContent-Encoding: gzip\r\nContent-Length: 0\r\n\r\n"));
    }

    @Test
    void rejectsLocalhostAndPrivateAddresses() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> HttpService.safeUri("http://localhost/"));
        assertFalse(HttpService.publicAddress(InetAddress.getByName("127.0.0.1")));
        assertFalse(HttpService.publicAddress(InetAddress.getByName("10.0.0.1")));
    }

    @Test
    void choosesHtmlExtensionOnlyForHtmlContent() {
        assertEquals("index.html", HttpCommand.fileName("https://example.com/", "text/html; charset=utf-8"));
        assertEquals("page.htm", HttpCommand.fileName("https://example.com/page.htm", "text/html"));
        assertEquals("archive", HttpCommand.fileName("https://example.com/archive", "application/octet-stream"));
    }

    @Test
    void emitsLongCurlOutputCompletelyInBoundedChunks() {
        final String body = "x".repeat(40_000);
        final HttpTransferProcess.CurlOutput output = new HttpTransferProcess.CurlOutput(body);
        final List<String> chunks = new ArrayList<>();
        String chunk;
        while ((chunk = output.nextChunk(16_384)) != null) {
            chunks.add(chunk);
            assertTrue(chunk.length() <= 16_384);
        }

        assertEquals(3, chunks.size());
        assertEquals(body, String.join("", chunks));
    }

    @Test
    void preservesEmptyAndTrailingCurlLines() {
        final HttpTransferProcess.CurlOutput output = new HttpTransferProcess.CurlOutput("first\n\nlast\n");
        final List<String> lines = new ArrayList<>();
        String line;
        while ((line = output.nextChunk(16_384)) != null) {
            lines.add(line);
        }

        assertEquals(List.of("first", "", "last", ""), lines);
    }

    private static HttpService.Response parse(final String raw) throws Exception {
        return HttpService.readResponse(new ByteArrayInputStream(raw.getBytes(StandardCharsets.ISO_8859_1)));
    }
}
