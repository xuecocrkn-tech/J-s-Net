/*
 * SPDX-License-Identifier: LicenseRef-All-Rights-Reserved
 *
 * Copyright (C) 2026 jvpts11
 *
 * This file is part of J's Net.
 */
package dev.jstech.jnet;

import dev.jstech.computers.os.HostScope;
import dev.jstech.computers.program.cli.CliContext;
import dev.jstech.computers.program.cli.CommandGroup;
import dev.jstech.computers.program.cli.CommandScope;
import dev.jstech.computers.program.cli.ICliCommand;
import dev.jstech.computers.program.cli.ICliComputer;
import dev.jstech.core.text.Text;
import java.net.URI;
import java.util.List;
import java.util.Set;

/** Async terminal front-end: submit a request, then poll its machine-scoped id. */
public final class HttpCommand implements ICliCommand {

    private final String name;
    private final CommandScope scope;

    public HttpCommand(final String name) {
        this.name = name;
        this.scope = new CommandScope(CommandScope.EVERY_SYSTEM, 0, HostScope.ANY,
                this.name.equals("wget") ? Set.of(CommandScope.Need.NETWORK, CommandScope.Need.FILES)
                        : Set.of(CommandScope.Need.NETWORK), null, "");
    }

    @Override
    public String name() {
        return this.name;
    }

    @Override
    public Text summary() {
        return Text.literal(this.name.equals("wget") ? "Fetch a public web resource to a file asynchronously."
                : "Make a public HTTP(S) GET request asynchronously.");
    }

    @Override
    public Text usage() {
        return Text.literal(this.name.equals("wget") ? "<url> [file] | --status <id> [file]"
                : "<url> | --status <id> | --read <id>");
    }

    @Override
    public List<Text> description() {
        return List.of(Text.literal("Internet access requires this computer to be on its in-game data network and a reachable Mainframe. Requests run asynchronously; poll the returned id with --status. Only public HTTP(S) destinations on ports 80/443 are allowed, redirects are refused, and response bodies are limited to 1 MiB."));
    }

    @Override
    public CommandGroup group() {
        return CommandGroup.NETWORK;
    }

    @Override
    public CommandScope scope() {
        return this.scope;
    }

    @Override
    public void run(final CliContext context) {
        final ICliComputer computer = context.computer();
        if (!computer.onNetwork() || !computer.network().mainframePresent()) {
            context.out().error("Internet access requires an in-game network with a reachable Mainframe.");
            return;
        }
        final String machineKey = computer.networkId() + ":" + computer.nodeId();
        final String first = context.arg(0);
        if (first.equals("--status")) {
            this.status(context, machineKey, context.arg(1), context.arg(2));
            return;
        }
        if (first.equals("--read") && this.name.equals("curl")) {
            this.read(context, machineKey, context.arg(1));
            return;
        }
        if (!first.startsWith("http://") && !first.startsWith("https://")) {
            context.out().error("Usage: " + this.name + " " + this.usage().english());
            return;
        }
        final String path = this.name.equals("wget")
                ? (context.argCount() > 1 ? context.arg(1) : fileName(first)) : "";
        if (this.name.equals("wget") && path.isBlank()) {
            context.out().error("wget: provide a destination file");
            return;
        }
        final HttpService.StartResult result = HttpService.start(machineKey, first);
        if (!result.ok()) {
            context.out().error(this.name + ": " + result.error());
            return;
        }
        if (this.name.equals("wget")) {
            context.out().line("request queued as " + result.id() + "; run wget --status " + result.id()
                    + " " + path + " to check and save it");
        } else {
            context.out().line("request queued as " + result.id() + "; run curl --status " + result.id()
                    + " and curl --read " + result.id() + " when complete");
        }
    }

    private void status(final CliContext context, final String machineKey, final String id, final String path) {
        if (id.isBlank()) {
            context.out().error("" + this.name + ": missing request id");
            return;
        }
        final HttpService.Result result = HttpService.result(machineKey, id);
        if (result == null) {
            context.out().error(this.name + ": request not found on this computer (expired or unknown id)");
            return;
        }
        if (result.state().equals("PENDING")) {
            context.out().line(this.name + ": request is still running");
            return;
        }
        if (!result.state().equals("DONE")) {
            context.out().error(this.name + ": " + result.message());
            return;
        }
        if (this.name.equals("wget")) {
            final String destination = path.isBlank() ? fileName(result.url()) : path;
            final ICliComputer.FsResult saved = context.computer().writeFile(destination, result.body());
            if (!saved.ok()) {
                context.out().error("wget: " + saved.message().english());
                return;
            }
            context.out().ok("saved " + destination + " (HTTP " + result.statusCode() + ", "
                    + result.body().getBytes(java.nio.charset.StandardCharsets.UTF_8).length + " bytes)");
        } else {
            context.out().line("HTTP " + result.statusCode() + "; body ready (" + result.body().length()
                    + " characters). Use curl --read " + id + " to print it.");
        }
    }

    private void read(final CliContext context, final String machineKey, final String id) {
        final HttpService.Result result = HttpService.result(machineKey, id);
        if (result == null) {
            context.out().error("curl: request not found on this computer (expired or unknown id)");
        } else if (result.state().equals("PENDING")) {
            context.out().line("curl: request is still running");
        } else if (!result.state().equals("DONE")) {
            context.out().error("curl: " + result.message());
        } else {
            final String body = result.body();
            final int limit = Math.min(body.length(), 16_384);
            for (final String line : body.substring(0, limit).split("\\R", -1)) {
                context.out().line(line);
            }
            if (body.length() > limit) {
                context.out().warn("curl: terminal output truncated; response is capped at 1 MiB");
            }
        }
    }

    private static String fileName(final String rawUrl) {
        try {
            final String path = URI.create(rawUrl).getPath();
            if (path == null || path.isBlank() || path.endsWith("/")) {
                return "index.html";
            }
            final String leaf = path.substring(path.lastIndexOf('/') + 1);
            return leaf.isBlank() || leaf.equals(".") || leaf.equals("..") ? "download.bin" : leaf;
        } catch (final RuntimeException invalid) {
            return "download.bin";
        }
    }
}
