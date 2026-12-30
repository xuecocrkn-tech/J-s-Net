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
import java.util.ArrayList;
import java.util.List;
import org.jetbrains.annotations.Nullable;

/** Runs an already-queued HTTP request in front of the terminal while its worker remains off the server tick. */
final class HttpTransferProcess implements ITtyProcess {

    private static final int MAX_CURL_OUTPUT_CHARS = 16_384;
    private static final int MAX_LINES_PER_TICK = 64;

    private final String command;
    private final HttpService.Transfer transfer;
    private final String requestedDestination;
    private final ICliComputer computer;
    private List<String> pendingLines = List.of();
    private int nextLine;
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
        if (this.nextLine < this.pendingLines.size()) {
            this.flushLines(out);
            return;
        }
        if (!this.pendingLines.isEmpty()) {
            this.over = true;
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
            if (this.pendingLines.isEmpty()) {
                this.finish();
            } else {
                this.flushLines(out);
            }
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
        final String body = result.body();
        final int limit = Math.min(body.length(), MAX_CURL_OUTPUT_CHARS);
        final String visible = body.substring(0, limit);
        final List<String> lines = new ArrayList<>(List.of(visible.split("\\R", -1)));
        if (body.length() > limit) {
            lines.add("curl: response truncated at 16 KiB");
        }
        if (result.state().equals("HTTP_ERROR")) {
            lines.add("curl: HTTP " + result.statusCode());
        }
        this.pendingLines = List.copyOf(lines);
        this.nextLine = 0;
    }

    private void flushLines(@Nullable final ITtySink out) {
        final int end = Math.min(this.pendingLines.size(), this.nextLine + MAX_LINES_PER_TICK);
        if (out != null) {
            for (; this.nextLine < end; this.nextLine++) {
                final String line = this.pendingLines.get(this.nextLine);
                final CliStyle style = line.startsWith("curl: HTTP ") ? CliStyle.ERROR : CliStyle.PLAIN;
                out.line(new CliLine(line, style));
            }
        } else {
            this.nextLine = end;
        }
        if (this.nextLine >= this.pendingLines.size()) {
            this.pendingLines = List.of();
            this.nextLine = 0;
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
        this.finish();
        this.pendingLines = List.of();
    }

    private void finish() {
        HttpService.forget(this.transfer);
        this.over = true;
    }

    @Override
    public boolean over() {
        return this.over;
    }
}
