/*
 * SPDX-License-Identifier: LicenseRef-All-Rights-Reserved
 *
 * Copyright (C) 2026 jvpts11
 *
 * This file is part of J's Net.
 */
package dev.jstech.jnet;

import dev.jstech.computers.program.cli.CliLine;
import dev.jstech.computers.program.cli.CliStyle;
import dev.jstech.computers.program.cli.ICliComputer;
import dev.jstech.computers.program.tty.ITtyProcess;
import dev.jstech.computers.program.tty.ITtySink;
import dev.jstech.computers.program.tty.TtyQuestion;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jetbrains.annotations.Nullable;

/** Runs an already-queued HTTP request in front of the terminal while its worker remains off the server tick. */
final class HttpTransferProcess implements ITtyProcess {

    private static final int MAX_CURL_OUTPUT_CHARS_PER_TICK = 16_384;
    private static final int MAX_LINES_PER_TICK = 64;

    private final String command;
    private final HttpService.Transfer transfer;
    private final String requestedDestination;
    private final ICliComputer computer;
    private CurlOutput curlOutput;
    private boolean curlHttpError;
    private int curlStatusCode;
    private boolean over;

    HttpTransferProcess(final String command, final HttpService.Transfer transfer,
                        final String requestedDestination, final ICliComputer computer) {
        this.command = command;
        this.transfer = transfer;
        this.requestedDestination = requestedDestination;
        this.computer = computer;
    }

    @Override
    public void begin(final long now) {
        // HttpService owns the worker; this process only watches its result on terminal ticks.
    }

    @Override
    public void advance(final long now, @Nullable final ITtySink out) {
        if (this.over) {
            return;
        }
        if (this.curlOutput != null) {
            this.flushCurlOutput(out);
            return;
        }

        final HttpService.Result result = HttpService.result(this.transfer);
        if (result == null) {
            this.say(out, this.command + ": request expired or is no longer available", CliStyle.ERROR);
            this.finish();
            return;
        }
        if (result.state().equals("PENDING")) {
            return;
        }
        if (!result.state().equals("DONE") && !result.state().equals("HTTP_ERROR")) {
            this.say(out, this.command + ": " + result.message(), CliStyle.ERROR);
            this.finish();
            return;
        }

        if (this.command.equals("wget")) {
            this.save(result, out);
            this.finish();
        } else {
            this.prepareCurlOutput(result);
            this.flushCurlOutput(out);
        }
    }

    private void save(final HttpService.Result result, @Nullable final ITtySink out) {
        final String destination = this.requestedDestination.isBlank()
                ? HttpCommand.fileName(result.url(), result.contentType()) : this.requestedDestination;
        final ICliComputer.FsResult saved = this.computer.writeFile(destination, result.body());
        if (!saved.ok()) {
            this.say(out, "wget: " + saved.message().english(), CliStyle.ERROR);
            return;
        }
        final int bytes = result.body().getBytes(StandardCharsets.UTF_8).length;
        if (result.state().equals("HTTP_ERROR")) {
            this.say(out, "wget: HTTP " + result.statusCode() + "; saved " + destination + " (" + bytes + " bytes)",
                    CliStyle.PLAIN);
        } else {
            this.say(out, "saved " + destination + " (HTTP " + result.statusCode() + ", " + bytes + " bytes)",
                    CliStyle.PLAIN);
        }
    }

    private void prepareCurlOutput(final HttpService.Result result) {
        this.curlOutput = new CurlOutput(result.body());
        this.curlHttpError = result.state().equals("HTTP_ERROR");
        this.curlStatusCode = result.statusCode();
    }

    private void flushCurlOutput(@Nullable final ITtySink out) {
        int emittedLines = 0;
        int emittedChars = 0;
        while (emittedLines < MAX_LINES_PER_TICK && emittedChars < MAX_CURL_OUTPUT_CHARS_PER_TICK) {
            final String line = this.curlOutput.nextChunk(MAX_CURL_OUTPUT_CHARS_PER_TICK - emittedChars);
            if (line == null) {
                break;
            }
            if (out != null) {
                final CliStyle style = line.startsWith("curl: HTTP ") ? CliStyle.ERROR : CliStyle.PLAIN;
                out.line(new CliLine(line, style));
            }
            emittedLines++;
            emittedChars += line.length();
        }

        if (this.curlOutput.isFinished()) {
            this.curlOutput = null;
            if (this.curlHttpError) {
                this.say(out, "curl: HTTP " + this.curlStatusCode, CliStyle.ERROR);
                this.curlHttpError = false;
            }
            this.finish();
        }
    }

    private void say(@Nullable final ITtySink out, final String message, final CliStyle style) {
        if (out != null) {
            out.line(new CliLine(message, style));
        }
    }

    @Nullable
    @Override
    public TtyQuestion asking() {
        return null;
    }

    @Override
    public void answer(final String line, final long now, @Nullable final ITtySink out) {
        // This transfer does not ask questions; the terminal ignores ordinary input while it is running.
    }

    @Override
    public void interrupt(final long now, @Nullable final ITtySink out) {
        this.say(out, "^C", CliStyle.PLAIN);
        HttpService.cancel(this.transfer);
        this.curlOutput = null;
        this.finish();
    }

    private void finish() {
        HttpService.forget(this.transfer);
        this.over = true;
    }

    @Override
    public boolean over() {
        return this.over;
    }

    /** Lazily splits a response into terminal lines without allocating a list proportional to line count. */
    static final class CurlOutput {

        private static final Pattern LINE_BREAK = Pattern.compile("\\R");

        private final String body;
        private final Matcher lineBreaks;
        private int lineStart;
        private int lineEnd = -1;
        private int breakEnd = -1;
        private boolean finished;

        CurlOutput(final String body) {
            this.body = body;
            this.lineBreaks = LINE_BREAK.matcher(body);
        }

        /** Returns the next bounded text fragment, an empty string for an empty line, or null when complete. */
        @Nullable
        String nextChunk(final int maxChars) {
            if (this.finished) {
                return null;
            }
            if (maxChars < 1) {
                throw new IllegalArgumentException("maxChars must be positive");
            }
            if (this.lineEnd < 0) {
                if (this.lineBreaks.find()) {
                    this.lineEnd = this.lineBreaks.start();
                    this.breakEnd = this.lineBreaks.end();
                } else {
                    this.lineEnd = this.body.length();
                    this.breakEnd = -1;
                }
            }

            final int remaining = this.lineEnd - this.lineStart;
            final int length = Math.min(remaining, maxChars);
            final String chunk = this.body.substring(this.lineStart, this.lineStart + length);
            if (length == remaining) {
                if (this.breakEnd >= 0) {
                    this.lineStart = this.breakEnd;
                    this.lineEnd = -1;
                    this.breakEnd = -1;
                } else {
                    this.finished = true;
                }
            } else {
                this.lineStart += length;
            }
            return chunk;
        }

        boolean isFinished() {
            return this.finished;
        }
    }
}
