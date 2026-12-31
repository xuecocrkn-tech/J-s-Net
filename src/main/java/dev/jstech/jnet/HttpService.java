/*
 * SPDX-License-Identifier: LicenseRef-All-Rights-Reserved
 *
 * Copyright (C) 2026 jvpts11
 *
 * This file is part of J's Net.
 */
package dev.jstech.jnet;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/** Asynchronous, server-side, public-only HTTP(S) service with DNS-pinned connections. */
public final class HttpService {

    public static final int MAX_BODY_BYTES = 1_048_576;
    private static final int MAX_REQUEST_BODY_BYTES = 2_097_152;
    private static final int MAX_JOBS_PER_MACHINE = 4;
    private static final int MAX_JOBS = 128;
    private static final int MAX_HEADER_BYTES = 16_384;
    private static final long JOB_TTL_MILLIS = Duration.ofMinutes(5).toMillis();
    private static final ExecutorService EXECUTOR = Executors.newFixedThreadPool(4, runnable -> {
        final Thread thread = new Thread(runnable, "jnet-http");
        thread.setDaemon(true);
        return thread;
    });
    private static final Set<Job> JOBS = ConcurrentHashMap.newKeySet();

    private HttpService() {
    }

    /** Queues a GET and gives its foreground process a private, in-memory handle. */
    static StartResult start(final String machineKey, final String rawUrl) {
        return start(machineKey, "GET", rawUrl, new byte[0], Set.of(), MAX_BODY_BYTES);
    }

    /** Queues a bounded GET for an explicitly allow-listed host. */
    static StartResult startGet(final String machineKey, final String rawUrl, final Set<String> allowedHosts,
                                final int maxResponseBytes) {
        return start(machineKey, "GET", rawUrl, new byte[0], allowedHosts, maxResponseBytes);
    }

    /** Queues a bounded form POST for an explicitly allow-listed host. */
    static StartResult startPost(final String machineKey, final String rawUrl, final byte[] body,
                                 final Set<String> allowedHosts, final int maxResponseBytes) {
        return start(machineKey, "POST", rawUrl, body, allowedHosts, maxResponseBytes);
    }

    private static synchronized StartResult start(final String machineKey, final String method, final String rawUrl,
                                                   final byte[] body, final Set<String> allowedHosts,
                                                   final int maxResponseBytes) {
        cleanup();
        if (machineKey == null || machineKey.isBlank()) {
            return StartResult.fail("no machine identity");
        }
        if ((!method.equals("GET") && !method.equals("POST")) || maxResponseBytes < 1
                || maxResponseBytes > MAX_BODY_BYTES) {
            return StartResult.fail("invalid HTTP request options");
        }
        if (body == null || body.length > MAX_REQUEST_BODY_BYTES) {
            return StartResult.fail("request body exceeds 2 MiB limit");
        }
        final long active = JOBS.stream().filter(job -> job.machineKey.equals(machineKey)
                && !job.done()).count();
        if (active >= MAX_JOBS_PER_MACHINE || JOBS.size() >= MAX_JOBS) {
            return StartResult.fail("HTTP request limit reached");
        }
        final Job job = new Job(machineKey, rawUrl == null ? "" : rawUrl.strip(), method, body,
                allowedHosts == null ? Set.of() : Set.copyOf(allowedHosts), maxResponseBytes);
        JOBS.add(job);
        CompletableFuture.runAsync(() -> execute(job), EXECUTOR);
        return StartResult.ok(new Transfer(job));
    }

    /** Reads the result held by that foreground process's private transfer handle. */
    static Result result(final Transfer transfer) {
        cleanup();
        if (transfer == null) {
            return null;
        }
        final Job job = transfer.job;
        return job == null ? null : new Result(job.state.get().name(), job.statusCode, job.message, job.body,
                job.url, job.contentType);
    }

    /** Cancels a request when its foreground terminal process is interrupted. */
    static void cancel(final Transfer transfer) {
        if (transfer == null) {
            return;
        }
        final Job job = transfer.job;
        if (job == null) {
            return;
        }
        final Socket socket;
        synchronized (job) {
            if (job.done()) {
                JOBS.remove(job);
                return;
            }
            job.cancelled = true;
            socket = job.activeSocket;
        }
        if (socket != null) {
            try {
                socket.close();
            } catch (final Exception ignored) {
                // Closing is best-effort; the worker also checks its cancellation flag.
            }
        }
    }

    /** Drops a finished result after its foreground command has consumed it. */
    static void forget(final Transfer transfer) {
        if (transfer == null) {
            return;
        }
        final Job job = transfer.job;
        if (job != null && job.done()) {
            JOBS.remove(job);
        }
    }

    private static void execute(final Job job) {
        try {
            if (job.cancelled) {
                return;
            }
            final URI uri = safeUri(job.url, job.allowedHosts);
            if (job.cancelled) {
                return;
            }
            final Response response = request(uri, job);
            synchronized (job) {
                if (job.cancelled) {
                    return;
                }
                job.statusCode = response.statusCode;
                job.body = response.body;
                job.contentType = response.contentType;
                if (response.statusCode >= 300 && response.statusCode < 400) {
                    job.message = "redirect refused (HTTP " + response.statusCode + ")";
                    job.state.set(State.ERROR);
                } else if (response.statusCode >= 200 && response.statusCode < 300) {
                    job.state.set(State.DONE);
                } else {
                    job.message = "HTTP " + response.statusCode;
                    job.state.set(State.HTTP_ERROR);
                }
            }
        } catch (final Exception error) {
            synchronized (job) {
                if (!job.cancelled) {
                    job.message = safeMessage(error);
                    job.state.set(State.ERROR);
                }
            }
        } finally {
            job.activeSocket = null;
            if (job.cancelled) {
                synchronized (job) {
                    job.state.set(State.CANCELLED);
                }
                JOBS.remove(job);
            }
        }
    }

    /** Resolves once, rejects every non-public answer, then connects to those numeric addresses directly. */
    static URI safeUri(final String raw) throws Exception {
        return safeUri(raw, Set.of());
    }

    /** Resolves once, applies the optional exact-host allow-list, then rejects every non-public answer. */
    static URI safeUri(final String raw, final Set<String> allowedHosts) throws Exception {
        if (raw == null || raw.isBlank() || raw.length() > 2_048) {
            throw new IllegalArgumentException("URL is missing or too long");
        }
        final URI uri;
        try {
            uri = URI.create(raw);
        } catch (final IllegalArgumentException invalid) {
            throw new IllegalArgumentException("invalid URL");
        }
        final String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("https") && !scheme.equals("http")) {
            throw new IllegalArgumentException("only HTTP and HTTPS URLs are allowed");
        }
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("URL must have a public host and no credentials or fragment");
        }
        final int port = uri.getPort();
        if (port != -1 && !((scheme.equals("http") && port == 80)
                || (scheme.equals("https") && port == 443))) {
            throw new IllegalArgumentException("only standard HTTP/HTTPS ports 80 and 443 are allowed");
        }
        final String host = hostName(uri);
        if (allowedHosts != null && !allowedHosts.isEmpty()
                && allowedHosts.stream().map(value -> value.toLowerCase(Locale.ROOT)).noneMatch(host::equals)) {
            throw new IllegalArgumentException("host is not in the configured allow-list");
        }
        if (host.equals("localhost") || host.endsWith(".localhost") || host.endsWith(".local")
                || host.equals("metadata.google.internal") || host.equals("metadata")) {
            throw new IllegalArgumentException("local and metadata hosts are blocked");
        }
        final InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(host);
        } catch (final Exception unresolved) {
            throw new IllegalArgumentException("host could not be resolved");
        }
        if (addresses.length == 0) {
            throw new IllegalArgumentException("host has no addresses");
        }
        for (final InetAddress address : addresses) {
            if (!publicAddress(address)) {
                throw new IllegalArgumentException("host resolves to a local, private, reserved or metadata address");
            }
        }
        return uri;
    }

    private static Response request(final URI uri, final Job job) throws Exception {
        final String host = hostName(uri);
        final int port = uri.getPort() == -1 ? (uri.getScheme().equalsIgnoreCase("https") ? 443 : 80) : uri.getPort();
        final InetAddress[] addresses = InetAddress.getAllByName(host);
        // The second resolution is validated too; the exact selected address is then pinned for the socket connect.
        for (final InetAddress address : addresses) {
            if (!publicAddress(address)) {
                throw new IllegalArgumentException("host resolves to a local, private, reserved or metadata address");
            }
        }
        Exception lastFailure = null;
        for (final InetAddress address : addresses) {
            if (job.cancelled) {
                throw new InterruptedException("HTTP request cancelled");
            }
            try {
                return requestAt(uri, host, port, address, job);
            } catch (final Exception failure) {
                if (job.cancelled) {
                    throw failure;
                }
                lastFailure = failure;
            }
        }
        throw lastFailure == null ? new IllegalArgumentException("host has no usable address") : lastFailure;
    }

    private static Response requestAt(final URI uri, final String host, final int port, final InetAddress address,
                                      final Job job)
            throws Exception {
        try (Socket plain = new Socket()) {
            job.activeSocket = plain;
            if (job.cancelled) {
                throw new InterruptedException("HTTP request cancelled");
            }
            plain.connect(new InetSocketAddress(address, port), 5_000);
            plain.setSoTimeout(15_000);
            Socket transport = plain;
            if (uri.getScheme().equalsIgnoreCase("https")) {
                final SSLSocket tls = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
                        .createSocket(plain, host, port, true);
                job.activeSocket = tls;
                final SSLParameters parameters = tls.getSSLParameters();
                parameters.setEndpointIdentificationAlgorithm("HTTPS");
                if (!(address instanceof Inet6Address) && !isIpv4Literal(host)) {
                    parameters.setServerNames(java.util.List.of(new SNIHostName(host)));
                }
                tls.setSSLParameters(parameters);
                tls.setSoTimeout(15_000);
                tls.startHandshake();
                transport = tls;
            }
            try {
                final BufferedOutputStream output = new BufferedOutputStream(transport.getOutputStream());
                final String authority = uri.getRawAuthority();
                final String path = (uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath())
                        + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
                final String request = job.method + " " + path + " HTTP/1.1\r\nHost: " + authority
                        + "\r\nUser-Agent: JNet/0.1.3 (Minecraft add-on)\r\nAccept: text/*, application/json, "
                        + "application/xml;q=0.9, */*;q=0.1\r\nAccept-Encoding: identity\r\n"
                        + (job.method.equals("POST") ? "Content-Type: application/x-www-form-urlencoded; charset=UTF-8\r\n"
                                + "Content-Length: " + job.requestBody.length + "\r\n" : "")
                        + "Connection: close\r\n\r\n";
                output.write(request.getBytes(StandardCharsets.US_ASCII));
                if (job.method.equals("POST")) {
                    output.write(job.requestBody);
                }
                output.flush();
                final long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
                final BufferedInputStream input = new BufferedInputStream(
                        new DeadlineInputStream(transport, transport.getInputStream(), deadline));
                return readResponse(input, job.maxResponseBytes);
            } finally {
                job.activeSocket = null;
                if (transport != plain) {
                    transport.close();
                }
            }
        } finally {
            job.activeSocket = null;
        }
    }

    /** Local loopback seam used only by unit tests to exercise real HTTP request/response exchange with a mock server. */
    static Response requestForTest(final URI uri, final String method, final byte[] body,
                                   final int maxResponseBytes) throws Exception {
        if (!uri.getScheme().equalsIgnoreCase("http") || uri.getHost() == null || uri.getPort() < 1
                || (!method.equals("GET") && !method.equals("POST"))
                || maxResponseBytes < 1 || maxResponseBytes > MAX_BODY_BYTES) {
            throw new IllegalArgumentException("invalid mock-server request");
        }
        final String host = hostName(uri);
        final InetAddress address = InetAddress.getByName(host);
        final Job job = new Job("test", uri.toString(), method, body == null ? new byte[0] : body, Set.of(),
                maxResponseBytes);
        return requestAt(uri, host, uri.getPort(), address, job);
    }

    static Response readResponse(final InputStream input) throws Exception {
        return readResponse(input, MAX_BODY_BYTES);
    }

    static Response readResponse(final InputStream input, final int maxBodyBytes) throws Exception {
        int headerBytes = 0;
        String statusLine = readLine(input);
        if (statusLine == null || !statusLine.startsWith("HTTP/1.")) {
            throw new IllegalArgumentException("invalid HTTP response");
        }
        headerBytes += statusLine.length() + 2;
        int statusCode = parseStatus(statusLine);
        Map<String, String> headers = readHeaders(input);
        headerBytes += headerSize(headers);
        while (statusCode >= 100 && statusCode < 200 && statusCode != 101) {
            statusLine = readLine(input);
            if (statusLine == null) {
                throw new EOFException("incomplete interim HTTP response");
            }
            headerBytes += statusLine.length() + 2;
            statusCode = parseStatus(statusLine);
            headers = readHeaders(input);
            headerBytes += headerSize(headers);
            if (headerBytes > MAX_HEADER_BYTES) {
                throw new IllegalArgumentException("HTTP headers exceed 16 KiB limit");
            }
        }
        if (statusCode == 101) {
            throw new IllegalArgumentException("protocol upgrades are not supported");
        }
        final String encoding = headers.getOrDefault("content-encoding", "identity");
        if (!encoding.equalsIgnoreCase("identity")) {
            throw new IllegalArgumentException("compressed response encodings are not supported");
        }
        final ByteArrayOutputStream body = new ByteArrayOutputStream();
        final String transfer = headers.getOrDefault("transfer-encoding", "").toLowerCase(Locale.ROOT);
        if (transfer.contains("chunked")) {
            readChunked(input, body, maxBodyBytes);
        } else {
            final String lengthHeader = headers.get("content-length");
            if (lengthHeader != null) {
                final long length;
                try {
                    length = Long.parseLong(lengthHeader);
                } catch (final NumberFormatException invalid) {
                    throw new IllegalArgumentException("invalid Content-Length");
                }
                if (length < 0 || length > maxBodyBytes) {
                    throw new IllegalArgumentException("response exceeds " + maxBodyBytes + " byte limit");
                }
                readExactly(input, body, (int) length);
            } else {
                readToEnd(input, body, maxBodyBytes);
            }
        }
        return new Response(statusCode, body.toString(StandardCharsets.UTF_8),
                headers.getOrDefault("content-type", ""));
    }

    private static Map<String, String> readHeaders(final InputStream input) throws Exception {
        final Map<String, String> headers = new HashMap<>();
        int total = 0;
        String line;
        while (true) {
            line = readLine(input);
            if (line == null) {
                throw new EOFException("incomplete HTTP headers");
            }
            if (line.isEmpty()) {
                break;
            }
            total += line.length() + 2;
            if (total > MAX_HEADER_BYTES) {
                throw new IllegalArgumentException("HTTP headers exceed 16 KiB limit");
            }
            final int colon = line.indexOf(':');
            if (colon <= 0) {
                throw new IllegalArgumentException("invalid HTTP header");
            }
            final String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            final String value = line.substring(colon + 1).trim();
            headers.merge(name, value, (first, next) -> first + "," + next);
        }
        return headers;
    }

    private static int headerSize(final Map<String, String> headers) {
        return headers.entrySet().stream().mapToInt(entry -> entry.getKey().length() + entry.getValue().length() + 4).sum();
    }

    private static String readLine(final InputStream input) throws Exception {
        final ByteArrayOutputStream line = new ByteArrayOutputStream();
        int previous = -1;
        while (line.size() <= MAX_HEADER_BYTES) {
            final int value = input.read();
            if (value < 0) {
                return line.size() == 0 ? null : throwEofLine();
            }
            if (previous == '\r' && value == '\n') {
                final byte[] bytes = line.toByteArray();
                return new String(bytes, 0, Math.max(0, bytes.length - 1), StandardCharsets.ISO_8859_1);
            }
            line.write(value);
            previous = value;
        }
        throw new IllegalArgumentException("HTTP line exceeds 16 KiB limit");
    }

    private static String throwEofLine() throws EOFException {
        throw new EOFException("incomplete HTTP line");
    }

    private static int parseStatus(final String line) {
        final String[] parts = line.split(" ", 3);
        if (parts.length < 2) {
            throw new IllegalArgumentException("invalid HTTP status line");
        }
        try {
            return Integer.parseInt(parts[1]);
        } catch (final NumberFormatException invalid) {
            throw new IllegalArgumentException("invalid HTTP status code");
        }
    }

    private static void readChunked(final InputStream input, final ByteArrayOutputStream body,
                                   final int maxBodyBytes) throws Exception {
        while (true) {
            final String line = readLine(input);
            if (line == null) {
                throw new EOFException("incomplete chunked response");
            }
            final String sizeText = line.split(";", 2)[0].trim();
            final int size;
            try {
                size = Integer.parseInt(sizeText, 16);
            } catch (final NumberFormatException invalid) {
                throw new IllegalArgumentException("invalid chunk size");
            }
            if (size < 0 || (long) body.size() + size > maxBodyBytes) {
                throw new IllegalArgumentException("response exceeds " + maxBodyBytes + " byte limit");
            }
            if (size == 0) {
                int trailerBytes = 0;
                while (true) {
                    final String trailer = readLine(input);
                    if (trailer == null) {
                        throw new EOFException("incomplete chunk trailers");
                    }
                    trailerBytes += trailer.length() + 2;
                    if (trailerBytes > MAX_HEADER_BYTES) {
                        throw new IllegalArgumentException("HTTP trailers exceed 16 KiB limit");
                    }
                    if (trailer.isEmpty()) {
                        return;
                    }
                }
            }
            readExactly(input, body, size);
            if (input.read() != '\r' || input.read() != '\n') {
                throw new IllegalArgumentException("invalid chunk terminator");
            }
        }
    }

    private static void readExactly(final InputStream input, final ByteArrayOutputStream out, final int length)
            throws Exception {
        final byte[] buffer = new byte[8192];
        int remaining = length;
        while (remaining > 0) {
            final int count = input.read(buffer, 0, Math.min(buffer.length, remaining));
            if (count < 0) {
                throw new EOFException("response ended before Content-Length");
            }
            out.write(buffer, 0, count);
            remaining -= count;
        }
    }

    private static void readToEnd(final InputStream input, final ByteArrayOutputStream out,
                                  final int maxBodyBytes) throws Exception {
        final byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) >= 0) {
            if ((long) out.size() + count > maxBodyBytes) {
                throw new IllegalArgumentException("response exceeds " + maxBodyBytes + " byte limit");
            }
            out.write(buffer, 0, count);
        }
    }

    private static String hostName(final URI uri) {
        String host = uri.getHost();
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        return host.toLowerCase(Locale.ROOT);
    }

    private static boolean isIpv4Literal(final String host) {
        return host.matches("[0-9.]+") && host.indexOf('.') >= 0;
    }

    static boolean publicAddress(final InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) {
            return false;
        }
        final byte[] bytes = address.getAddress();
        if (address instanceof Inet4Address) {
            final int a = bytes[0] & 0xff;
            final int b = bytes[1] & 0xff;
            final int c = bytes[2] & 0xff;
            if (a == 0 || a == 10 || a == 127 || a >= 224 || (a == 100 && b >= 64 && b <= 127)
                    || (a == 169 && b == 254) || (a == 172 && b >= 16 && b <= 31)
                    || (a == 192 && (b == 0 || b == 168 || (b == 88 && c == 99)))
                    || (a == 198 && (b == 18 || b == 19 || b == 51)) || (a == 203 && b == 0)) {
                return false;
            }
            // Azure's platform virtual IP is globally routed but provides host-local services.
            return !(a == 168 && b == 63 && c == 129 && (bytes[3] & 0xff) == 16);
        }
        if (address instanceof Inet6Address) {
            boolean mappedIpv4 = true;
            for (int i = 0; i < 10; i++) {
                mappedIpv4 &= bytes[i] == 0;
            }
            mappedIpv4 &= (bytes[10] & 0xff) == 0xff && (bytes[11] & 0xff) == 0xff;
            if (mappedIpv4) {
                try {
                    return publicAddress(InetAddress.getByAddress(java.util.Arrays.copyOfRange(bytes, 12, 16)));
                } catch (final java.net.UnknownHostException impossible) {
                    return false;
                }
            }
            final int first = bytes[0] & 0xff;
            final int second = bytes[1] & 0xff;
            final boolean globalUnicast = first >= 0x20 && first <= 0x3f; // 2000::/3 only
            final boolean special2001 = first == 0x20 && second == 0x01
                    && ((bytes[2] & 0xff) <= 0x01 || (bytes[2] & 0xff) == 0x0d
                    && (bytes[3] & 0xff) == 0xb8); // protocol assignments and documentation
            final boolean sixToFour = first == 0x20 && second == 0x02;
            return globalUnicast && !special2001 && !sixToFour;
        }
        return false;
    }

    private static String safeMessage(final Throwable error) {
        Throwable cause = error;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        final String message = cause.getMessage();
        return message == null || message.isBlank() ? cause.getClass().getSimpleName()
                : message.substring(0, Math.min(message.length(), 180));
    }

    private static void cleanup() {
        final long cutoff = System.currentTimeMillis() - JOB_TTL_MILLIS;
        JOBS.removeIf(job -> job.created < cutoff && job.done());
    }

    private enum State { PENDING, DONE, HTTP_ERROR, ERROR, CANCELLED }

    private static final class Job {
        private final String machineKey;
        private final String url;
        private final String method;
        private final byte[] requestBody;
        private final Set<String> allowedHosts;
        private final int maxResponseBytes;
        private final long created = System.currentTimeMillis();
        private final AtomicReference<State> state = new AtomicReference<>(State.PENDING);
        private volatile int statusCode;
        private volatile String message = "";
        private volatile String body = "";
        private volatile String contentType = "";
        private volatile Socket activeSocket;
        private volatile boolean cancelled;

        private Job(final String machineKey, final String url, final String method, final byte[] requestBody,
                    final Set<String> allowedHosts, final int maxResponseBytes) {
            this.machineKey = machineKey;
            this.url = url;
            this.method = method;
            this.requestBody = requestBody.clone();
            this.allowedHosts = allowedHosts;
            this.maxResponseBytes = maxResponseBytes;
        }

        private boolean done() {
            return this.state.get() != State.PENDING;
        }
    }

    record Response(int statusCode, String body, String contentType) { }

    /** Applies one absolute response deadline, rather than allowing an endless slow-drip response. */
    private static final class DeadlineInputStream extends InputStream {

        private final Socket socket;
        private final InputStream input;
        private final long deadline;

        private DeadlineInputStream(final Socket socket, final InputStream input, final long deadline) {
            this.socket = socket;
            this.input = input;
            this.deadline = deadline;
        }

        private void armTimeout() throws java.io.IOException {
            final long remaining = this.deadline - System.nanoTime();
            if (remaining <= 0) {
                throw new java.net.SocketTimeoutException("HTTP response exceeded 20 second limit");
            }
            final long millis = Math.max(1L, (remaining + 999_999L) / 1_000_000L);
            this.socket.setSoTimeout((int) Math.min(Integer.MAX_VALUE, millis));
        }

        @Override
        public int read() throws java.io.IOException {
            this.armTimeout();
            return this.input.read();
        }

        @Override
        public int read(final byte[] bytes, final int offset, final int length) throws java.io.IOException {
            this.armTimeout();
            return this.input.read(bytes, offset, length);
        }
    }

    record StartResult(boolean ok, Transfer transfer, String error) {
        static StartResult ok(final Transfer transfer) { return new StartResult(true, transfer, ""); }
        static StartResult fail(final String error) { return new StartResult(false, null, error); }
    }

    static final class Transfer {
        private final Job job;

        private Transfer(final Job job) {
            this.job = job;
        }
    }

    record Result(String state, int statusCode, String message, String body, String url, String contentType) { }
}
