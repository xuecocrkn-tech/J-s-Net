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
import java.util.List;
import org.jetbrains.annotations.Nullable;

/** Polls an off-thread HTTP transfer and performs all computer/filesystem actions during terminal ticks. */
final class PastebinTransferProcess implements ITtyProcess {

    enum Action { GET, PUT, RUN }

    private final Action action;
    private final HttpService.Transfer transfer;
    private final ICliComputer computer;
    private final String filename;
    private final boolean force;
    private final String code;
    private final List<String> arguments;
    private final boolean saveSource;
    private boolean over;

    PastebinTransferProcess(final Action action, final HttpService.Transfer transfer, final ICliComputer computer,
                            final String filename, final boolean force, final String code,
                            final List<String> arguments, final boolean saveSource) {
        this.action = action;
        this.transfer = transfer;
        this.computer = computer;
        this.filename = filename;
        this.force = force;
        this.code = code;
        this.arguments = List.copyOf(arguments);
        this.saveSource = saveSource;
    }

    @Override
    public void begin(final long now) {
        // HttpService owns the worker. This process only checks its result on terminal ticks.
    }

    @Override
    public void advance(final long now, @Nullable final ITtySink out) {
        if (this.over) {
            return;
        }
        final HttpService.Result result = HttpService.result(this.transfer);
        if (result == null) {
            this.say(out, "pastebin: request expired or is no longer available", CliStyle.ERROR);
            this.finish();
            return;
        }
        if (result.state().equals("PENDING")) {
            return;
        }
        if (!result.state().equals("DONE")) {
            this.reportFailure(result, out);
            this.finish();
            return;
        }

        switch (this.action) {
            case GET -> this.savePaste(result, out);
            case PUT -> this.reportUpload(result, out);
            case RUN -> this.startProgram(result, out);
        }
        this.finish();
    }

    private void savePaste(final HttpService.Result result, @Nullable final ITtySink out) {
        final String body = result.body();
        if (isApiError(body)) {
            this.say(out, "pastebin get: " + truncate(body.strip(), 180), CliStyle.ERROR);
            return;
        }
        final ICliComputer.FsResult existing = this.computer.readFile(this.filename);
        if (existing.ok() && !this.force) {
            this.say(out, "pastebin get: " + this.filename + " already exists; pass -f to overwrite it.", CliStyle.ERROR);
            return;
        }
        final ICliComputer.FsResult saved = this.computer.writeFile(this.filename, body);
        if (!saved.ok()) {
            this.say(out, "pastebin get: " + saved.message().english(), CliStyle.ERROR);
            return;
        }
        final int bytes = body.getBytes(StandardCharsets.UTF_8).length;
        this.say(out, "saved " + this.filename + " (" + bytes + " bytes)", CliStyle.OK);
    }

    private void reportUpload(final HttpService.Result result, @Nullable final ITtySink out) {
        final String response = result.body() == null ? "" : result.body().strip();
        if (response.startsWith("Bad API request,")) {
            this.say(out, "pastebin put: " + truncate(response, 180), CliStyle.ERROR);
            return;
        }
        final String pasteCode = PastebinCommand.pasteCodeFromResponse(response);
        if (pasteCode.isEmpty()) {
            this.say(out, "pastebin put: Pastebin returned an unexpected response.", CliStyle.ERROR);
            return;
        }
        this.say(out, "pastebin: uploaded " + pasteCode + " — https://pastebin.com/" + pasteCode, CliStyle.OK);
    }

    private void startProgram(final HttpService.Result result, @Nullable final ITtySink out) {
        final String source = result.body();
        if (isApiError(source)) {
            this.say(out, "pastebin run: " + truncate(source.strip(), 180), CliStyle.ERROR);
            return;
        }
        if (source == null || source.isBlank()) {
            this.say(out, "pastebin run: the paste is empty.", CliStyle.ERROR);
            return;
        }
        final boolean persist = this.saveSource;
        final String path = persist ? this.code + ".sgs" : this.scratchPath();
        if (path == null) {
            this.say(out, "pastebin run: could not allocate a temporary file name.", CliStyle.ERROR);
            return;
        }
        if (this.computer.readFile(path).ok()) {
            if (persist) {
                this.say(out, "pastebin run: " + path + " already exists; refusing to overwrite it.", CliStyle.ERROR);
                return;
            }
            this.say(out, "pastebin run: temporary file collision; try again.", CliStyle.ERROR);
            return;
        }

        final ICliComputer.FsResult written = this.computer.writeFile(path, source);
        if (!written.ok()) {
            this.say(out, "pastebin run: " + written.message().english(), CliStyle.ERROR);
            return;
        }

        ICliComputer.OpResult started;
        try {
            // API 23 exposes startSigma(path), so the unique scratch source is removed immediately after the
            // runtime has synchronously loaded/compiled it. It is not kept on disk unless --save was requested.
            started = this.computer.startSigma(path, 0, this.arguments);
        } catch (final RuntimeException failure) {
            started = ICliComputer.OpResult.fail("Sigma# runtime failed to start the downloaded program");
        } finally {
            if (!persist) {
                final ICliComputer.FsResult removed = this.computer.deleteFile(path);
                if (!removed.ok()) {
                    this.say(out, "pastebin run: could not remove scratch file " + path + "; delete it manually.",
                            CliStyle.WARN);
                }
            }
        }
        if (!started.ok()) {
            this.say(out, "pastebin run: " + started.message().english(), CliStyle.ERROR);
            return;
        }
        this.say(out, persist ? "pastebin run: started saved source " + path
                : "pastebin run: started; temporary source removed", CliStyle.OK);
    }

    private String scratchPath() {
        for (int attempt = 0; attempt < 16; attempt++) {
            final String path = "__pastebin_" + this.code + "_" + PastebinCommand.nextTempId() + ".sgs";
            if (!this.computer.readFile(path).ok()) {
                return path;
            }
        }
        return null;
    }

    private void reportFailure(final HttpService.Result result, @Nullable final ITtySink out) {
        final int status = result.statusCode();
        if (status == 404) {
            this.say(out, this.action == Action.RUN ? "pastebin run: paste not found (HTTP 404)."
                    : "pastebin get: paste not found (HTTP 404).", CliStyle.ERROR);
        } else if (status == 429) {
            this.say(out, "pastebin: rate limited by Pastebin (HTTP 429); wait and try again.", CliStyle.ERROR);
        } else if (result.state().equals("HTTP_ERROR")) {
            final String body = result.body() == null ? "" : result.body().strip();
            if (this.action == Action.PUT && body.startsWith("Bad API request,")) {
                this.say(out, "pastebin put: " + truncate(body, 180), CliStyle.ERROR);
            } else {
                this.say(out, "pastebin: HTTP " + status + (body.isEmpty() ? "" : " — " + truncate(body, 140)),
                        CliStyle.ERROR);
            }
        } else {
            this.say(out, "pastebin: " + (result.message().isBlank() ? "request failed" : result.message()),
                    CliStyle.ERROR);
        }
    }

    private static String truncate(final String text, final int maxLength) {
        final String oneLine = text.replace('\r', ' ').replace('\n', ' ').strip();
        return oneLine.length() <= maxLength ? oneLine : oneLine.substring(0, maxLength) + "…";
    }

    static boolean isApiError(final String body) {
        return body != null && body.stripLeading().startsWith("Bad API request,");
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
        // This process does not ask questions; ordinary input is ignored while the transfer is active.
    }

    @Override
    public void interrupt(final long now, @Nullable final ITtySink out) {
        this.say(out, "^C", CliStyle.PLAIN);
        HttpService.cancel(this.transfer);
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
}
