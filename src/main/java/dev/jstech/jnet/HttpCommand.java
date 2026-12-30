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
import java.util.Locale;
import java.util.Set;

/** Foreground terminal front-end for asynchronous HTTP GET requests. */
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
        return Text.literal(this.name.equals("wget") ? "Download a public web resource to a file."
                : "Print the response from a public HTTP(S) GET request.");
    }

    @Override
    public Text usage() {
        return Text.literal(this.name.equals("wget") ? "<url> [file]" : "<url>");
    }

    @Override
    public List<Text> description() {
        return List.of(Text.literal("Internet access requires this computer to be on its in-game data network and a reachable Mainframe. The command waits in the terminal while HTTP runs asynchronously, without blocking the server tick. wget saves HTML responses with an .html extension when it chooses the filename. Only public HTTP(S) destinations on ports 80/443 are allowed; redirects are refused and response bodies are limited to 1 MiB."));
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
        final int maxArgs = this.name.equals("wget") ? 2 : 1;
        if (context.argCount() < 1 || context.argCount() > maxArgs) {
            context.out().error("Usage: " + this.name + " " + this.usage().english());
            return;
        }
        final String url = context.arg(0);
        final String scheme = schemeOf(url);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            context.out().error("Usage: " + this.name + " " + this.usage().english());
            return;
        }
        final String destination = this.name.equals("wget") && context.argCount() > 1
                ? context.arg(1) : "";
        if (this.name.equals("wget") && context.argCount() > 1 && destination.isBlank()) {
            context.out().error("wget: destination file cannot be blank");
            return;
        }

        final String machineKey = computer.networkId() + ":" + computer.nodeId();
        final HttpService.StartResult started = HttpService.start(machineKey, url);
        if (!started.ok()) {
            context.out().error(this.name + ": " + started.error());
            return;
        }
        context.out().line(this.name + ": connecting to " + url);
        context.out().start(new HttpTransferProcess(this.name, started.transfer(), destination, computer));
    }

    /** Picks a safe leaf name, adding .html only when the server identifies the response as HTML. */
    static String fileName(final String rawUrl, final String contentType) {
        try {
            final String path = URI.create(rawUrl).getPath();
            String leaf;
            if (path == null || path.isBlank() || path.endsWith("/")) {
                leaf = "index";
            } else {
                leaf = path.substring(path.lastIndexOf('/') + 1);
                if (leaf.isBlank() || leaf.equals(".") || leaf.equals("..")) {
                    leaf = "download";
                }
            }
            if (isHtml(contentType) && !leaf.toLowerCase(Locale.ROOT).endsWith(".html")
                    && !leaf.toLowerCase(Locale.ROOT).endsWith(".htm")) {
                leaf += ".html";
            }
            return leaf;
        } catch (final RuntimeException invalid) {
            return isHtml(contentType) ? "index.html" : "download.bin";
        }
    }

    private static String schemeOf(final String rawUrl) {
        try {
            return URI.create(rawUrl).getScheme() == null ? ""
                    : URI.create(rawUrl).getScheme().toLowerCase(Locale.ROOT);
        } catch (final RuntimeException invalid) {
            return "";
        }
    }

    private static boolean isHtml(final String contentType) {
        if (contentType == null) {
            return false;
        }
        final String mediaType = contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        return mediaType.equals("text/html") || mediaType.equals("application/xhtml+xml");
    }
}
