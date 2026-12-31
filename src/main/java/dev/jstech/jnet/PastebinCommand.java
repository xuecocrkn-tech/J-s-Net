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
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pastebin terminal commands. Network work is queued off-thread and filesystem/runtime work returns to the terminal. */
public final class PastebinCommand implements ICliCommand {

    private static final Pattern CODE = Pattern.compile("^[A-Za-z0-9]{8}$");
    private static final Pattern FILE_NAME = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$");
    private static final Pattern PASTE_URL = Pattern.compile("^https://pastebin\\.com/([A-Za-z0-9]{8})/?$");
    private static final Set<String> PASTEBIN_HOST = Set.of("pastebin.com");
    private static final long RATE_LIMIT_NANOS = PastebinConfig.REQUEST_INTERVAL_SECONDS * 1_000_000_000L;
    private static final Map<String, Long> LAST_REQUEST = new ConcurrentHashMap<>();
    private static final AtomicLong TEMP_ID = new AtomicLong();

    private final CommandScope scope = new CommandScope(CommandScope.EVERY_SYSTEM, 0, HostScope.ANY,
            Set.of(CommandScope.Need.NETWORK, CommandScope.Need.FILES), null, "");

    @Override
    public String name() {
        return "pastebin";
    }

    @Override
    public Text summary() {
        return Text.literal("Download, upload, or run Sigma# code through Pastebin.");
    }

    @Override
    public Text usage() {
        return Text.literal("get <code> [filename] [-f] | put|push <filename> [--private|--public] [--name <title>] | run <code> [args...] [--save]");
    }

    @Override
    public List<Text> description() {
        return List.of(
                Text.literal("pastebin get downloads a raw paste to the computer's file system. Existing files are preserved unless -f is passed. Filenames must be safe single path components."),
                Text.literal("pastebin put (also spelled push) uploads a local text file using the Pastebin API. Configure pastebin.apiDevKey in serverconfig/jnet-server.toml before uploading; private pastes also require pastebin.apiUserKey. When both keys are configured, get/run use Pastebin's authenticated raw API and can retrieve pastes owned by that account."),
                Text.literal("pastebin run downloads Sigma# source and starts it through the computer's normal Sigma# runtime. Remote execution is disabled until pastebin.enableRemoteRun is enabled. The source is briefly placed in a uniquely named scratch file so the API-23 runtime can load it, then deleted immediately; --save keeps it as <code>.sgs. HTTP requests have bounded connect/read timeouts. The Sigma# program then follows the runtime's normal scheduling; this add-on does not impose a separate wall-clock limit on the running program."),
                Text.literal("Only HTTPS requests to the exact pastebin.com host are allowed. Requests use bounded response sizes and timeouts, reject redirects, and are rate-limited per in-game computer. Inspect remote code before running it; a warning is shown, but the command does not ask for interactive confirmation."),
                Text.literal("J's Computers API 23 has no public add-on Sigma# world-call extension point, so this release provides terminal commands only; Sigma# pastebin.get/push/run functions are not available.")
        );
    }

    @Override
    public List<Option> options() {
        return List.of(
                new Option("-f", Text.literal("overwrite an existing destination in pastebin get")),
                new Option("--private", Text.literal("create a private paste; requires a configured user key")),
                new Option("--public", Text.literal("create a public paste instead of the default unlisted paste")),
                new Option("--name <title>", Text.literal("set the Pastebin paste title")),
                new Option("--save", Text.literal("keep the downloaded Sigma# source as <code>.sgs when using run"))
        );
    }

    @Override
    public List<Example> examples() {
        return List.of(
                new Example("pastebin get AbCd1234 main.sgs"),
                new Example("pastebin get AbCd1234 main.sgs -f"),
                new Example("pastebin put main.sgs --name \"Example program\""),
                new Example("pastebin push main.sgs --private"),
                new Example("pastebin run AbCd1234 hello --save")
        );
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
            context.out().error("pastebin: internet access requires an in-game network with a reachable Mainframe.");
            return;
        }
        if (!PastebinConfig.allowsPastebin()) {
            context.out().error("pastebin: pastebin.com is missing from pastebin.allowedDomains in serverconfig/jnet-server.toml.");
            return;
        }
        if (context.argCount() < 1) {
            context.out().error("Usage: pastebin " + this.usage().english());
            return;
        }
        final String subcommand = context.arg(0).toLowerCase(Locale.ROOT);
        switch (subcommand) {
            case "get" -> this.get(context);
            case "put", "push" -> this.put(context);
            case "run" -> this.runRemote(context);
            default -> context.out().error("Usage: pastebin " + this.usage().english());
        }
    }

    private void get(final CliContext context) {
        final ParsedGet parsed = parseGet(context.args().subList(1, context.argCount()));
        if (!parsed.ok()) {
            context.out().error("pastebin get: " + parsed.error());
            return;
        }
        if (!validCode(parsed.code())) {
            context.out().error("pastebin get: code must be exactly 8 letters or digits.");
            return;
        }
        final String destination = parsed.filename().isEmpty() ? parsed.code() : parsed.filename();
        if (!safeFileName(destination)) {
            context.out().error("pastebin get: filename must be a safe file name (letters, digits, dot, underscore, or hyphen; no folders).");
            return;
        }
        final ICliComputer computer = context.computer();
        if (!parsed.force() && computer.readFile(destination).ok()) {
            context.out().error("pastebin get: " + destination + " already exists; pass -f to overwrite it.");
            return;
        }
        if (!this.takeRateLimit(computer)) {
            context.out().error("pastebin: rate limit reached; wait a few seconds before trying again.");
            return;
        }
        final HttpService.StartResult started = startDownload(computer, parsed.code());
        if (!started.ok()) {
            context.out().error("pastebin get: " + started.error());
            return;
        }
        context.out().line("pastebin: downloading " + parsed.code());
        context.out().start(new PastebinTransferProcess(PastebinTransferProcess.Action.GET, started.transfer(),
                computer, destination, parsed.force(), parsed.code(), List.of(), false));
    }

    private void put(final CliContext context) {
        final ParsedPut parsed = parsePut(context.args().subList(1, context.argCount()));
        if (!parsed.ok()) {
            context.out().error("pastebin put: " + parsed.error());
            return;
        }
        if (PastebinConfig.apiDevKey().isEmpty()) {
            context.out().error("pastebin put: configure pastebin.apiDevKey in serverconfig/jnet-server.toml first.");
            return;
        }
        if (parsed.visibility() == Visibility.PRIVATE && PastebinConfig.apiUserKey().isEmpty()) {
            context.out().error("pastebin put: private pastes require pastebin.apiUserKey in serverconfig/jnet-server.toml.");
            return;
        }
        final ICliComputer computer = context.computer();
        final ICliComputer.FsResult file = computer.readFile(parsed.filename());
        if (!file.ok()) {
            context.out().error("pastebin put: " + file.message().english());
            return;
        }
        final String code = file.message().english();
        final byte[] codeBytes = code.getBytes(StandardCharsets.UTF_8);
        if (codeBytes.length == 0) {
            context.out().error("pastebin put: empty files cannot be uploaded.");
            return;
        }
        if (codeBytes.length > PastebinConfig.MAX_PASTE_BYTES) {
            context.out().error("pastebin put: file exceeds the 512 KiB limit.");
            return;
        }
        if (!this.takeRateLimit(computer)) {
            context.out().error("pastebin: rate limit reached; wait a few seconds before trying again.");
            return;
        }
        final Map<String, String> fields = new LinkedHashMap<>();
        fields.put("api_option", "paste");
        fields.put("api_dev_key", PastebinConfig.apiDevKey());
        fields.put("api_paste_code", code);
        fields.put("api_paste_name", parsed.name().isEmpty() ? leafName(parsed.filename()) : parsed.name());
        fields.put("api_paste_format", "text");
        fields.put("api_paste_private", parsed.visibility().value);
        final String userKey = PastebinConfig.apiUserKey();
        if (!userKey.isEmpty()) {
            fields.put("api_user_key", userKey);
        }
        final byte[] form = formEncode(fields).getBytes(StandardCharsets.UTF_8);
        final HttpService.StartResult started = HttpService.startPost(machineKey(computer),
                "https://pastebin.com/api/api_post.php", form, PastebinConfig.allowedHosts(),
                PastebinConfig.MAX_PASTE_BYTES);
        if (!started.ok()) {
            context.out().error("pastebin put: " + started.error());
            return;
        }
        context.out().line("pastebin: uploading " + parsed.filename());
        context.out().start(new PastebinTransferProcess(PastebinTransferProcess.Action.PUT, started.transfer(),
                computer, parsed.filename(), false, "", List.of(), false));
    }

    private void runRemote(final CliContext context) {
        final ParsedRun parsed = parseRun(context.args().subList(1, context.argCount()));
        if (!parsed.ok()) {
            context.out().error("pastebin run: " + parsed.error());
            return;
        }
        if (!validCode(parsed.code())) {
            context.out().error("pastebin run: code must be exactly 8 letters or digits.");
            return;
        }
        if (!PastebinConfig.remoteRunEnabled()) {
            context.out().error("pastebin run: remote execution is disabled; set pastebin.enableRemoteRun=true in serverconfig/jnet-server.toml.");
            return;
        }
        if (!this.takeRateLimit(context.computer())) {
            context.out().error("pastebin: rate limit reached; wait a few seconds before trying again.");
            return;
        }
        final HttpService.StartResult started = startDownload(context.computer(), parsed.code());
        if (!started.ok()) {
            context.out().error("pastebin run: " + started.error());
            return;
        }
        context.out().warn("pastebin run: remote Sigma# code will execute with this computer's normal permissions; run only code you trust.");
        context.out().line("pastebin: downloading " + parsed.code());
        context.out().start(new PastebinTransferProcess(PastebinTransferProcess.Action.RUN, started.transfer(),
                context.computer(), "", false, parsed.code(), parsed.arguments(), parsed.save()));
    }

    private boolean takeRateLimit(final ICliComputer computer) {
        final String key = machineKey(computer);
        final long now = System.nanoTime();
        final Long previous = LAST_REQUEST.putIfAbsent(key, now);
        if (previous == null) {
            return true;
        }
        if (now - previous < RATE_LIMIT_NANOS) {
            return false;
        }
        return LAST_REQUEST.replace(key, previous, now);
    }

    private static HttpService.StartResult startDownload(final ICliComputer computer, final String code) {
        final String devKey = PastebinConfig.apiDevKey();
        final String userKey = PastebinConfig.apiUserKey();
        if (!devKey.isEmpty() && !userKey.isEmpty()) {
            final Map<String, String> fields = new LinkedHashMap<>();
            fields.put("api_option", "show_paste");
            fields.put("api_dev_key", devKey);
            fields.put("api_user_key", userKey);
            fields.put("api_paste_key", code);
            final byte[] body = formEncode(fields).getBytes(StandardCharsets.UTF_8);
            return HttpService.startPost(machineKey(computer), "https://pastebin.com/api/api_raw.php", body,
                    PastebinConfig.allowedHosts(), PastebinConfig.MAX_PASTE_BYTES);
        }
        return HttpService.startGet(machineKey(computer), "https://pastebin.com/raw/" + code,
                PastebinConfig.allowedHosts(), PastebinConfig.MAX_PASTE_BYTES);
    }

    static String authenticatedRawForm(final String devKey, final String userKey, final String code) {
        final Map<String, String> fields = new LinkedHashMap<>();
        fields.put("api_option", "show_paste");
        fields.put("api_dev_key", devKey);
        fields.put("api_user_key", userKey);
        fields.put("api_paste_key", code);
        return formEncode(fields);
    }

    static boolean validCode(final String code) {
        return code != null && CODE.matcher(code).matches();
    }

    static boolean safeFileName(final String name) {
        return name != null && FILE_NAME.matcher(name).matches() && !name.equals(".") && !name.equals("..")
                && !name.contains("..") && !name.toLowerCase(Locale.ROOT).endsWith(".dat");
    }

    static String formEncode(final Map<String, String> fields) {
        final List<String> parts = new ArrayList<>();
        fields.forEach((key, value) -> parts.add(URLEncoder.encode(key, StandardCharsets.UTF_8) + "="
                + URLEncoder.encode(value, StandardCharsets.UTF_8)));
        return String.join("&", parts);
    }

    static ParsedGet parseGet(final List<String> args) {
        String code = "";
        String filename = "";
        boolean force = false;
        for (final String arg : args) {
            if (arg.equals("-f")) {
                if (force) {
                    return ParsedGet.fail("duplicate -f flag");
                }
                force = true;
            } else if (arg.startsWith("-")) {
                return ParsedGet.fail("unknown option " + arg);
            } else if (code.isEmpty()) {
                code = arg;
            } else if (filename.isEmpty()) {
                filename = arg;
            } else {
                return ParsedGet.fail("too many arguments");
            }
        }
        return code.isEmpty() ? ParsedGet.fail("usage: pastebin get <code> [filename] [-f]")
                : new ParsedGet(true, "", code, filename, force);
    }

    static ParsedPut parsePut(final List<String> args) {
        String filename = "";
        String name = "";
        Visibility visibility = Visibility.UNLISTED;
        boolean visibilitySet = false;
        for (int i = 0; i < args.size(); i++) {
            final String arg = args.get(i);
            if (arg.equals("--private") || arg.equals("--public")) {
                if (visibilitySet) {
                    return ParsedPut.fail("choose only one of --private or --public");
                }
                visibility = arg.equals("--private") ? Visibility.PRIVATE : Visibility.PUBLIC;
                visibilitySet = true;
            } else if (arg.equals("--name")) {
                if (name.length() > 0 || i + 1 >= args.size()) {
                    return ParsedPut.fail("--name requires one title");
                }
                name = args.get(++i);
                if (name.isBlank() || name.length() > 120) {
                    return ParsedPut.fail("title must be between 1 and 120 characters");
                }
            } else if (arg.startsWith("-")) {
                return ParsedPut.fail("unknown option " + arg);
            } else if (filename.isEmpty()) {
                filename = arg;
            } else {
                return ParsedPut.fail("unexpected argument " + arg);
            }
        }
        return filename.isEmpty() ? ParsedPut.fail("usage: pastebin put <filename> [--private|--public] [--name <title>]")
                : new ParsedPut(true, "", filename, name, visibility);
    }

    static ParsedRun parseRun(final List<String> args) {
        String code = "";
        boolean save = false;
        final List<String> programArgs = new ArrayList<>();
        for (final String arg : args) {
            if (arg.equals("--save")) {
                if (save) {
                    return ParsedRun.fail("duplicate --save flag");
                }
                save = true;
            } else if (code.isEmpty()) {
                code = arg;
            } else {
                programArgs.add(arg);
            }
        }
        return code.isEmpty() ? ParsedRun.fail("usage: pastebin run <code> [args...] [--save]")
                : new ParsedRun(true, "", code, List.copyOf(programArgs), save);
    }

    private static String machineKey(final ICliComputer computer) {
        return computer.networkId() + ":" + computer.nodeId();
    }

    static long nextTempId() {
        return TEMP_ID.incrementAndGet();
    }

    static String leafName(final String path) {
        final int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        return slash < 0 ? path : path.substring(slash + 1);
    }

    static String pasteCodeFromResponse(final String response) {
        if (response == null) {
            return "";
        }
        final Matcher matcher = PASTE_URL.matcher(response.strip());
        return matcher.matches() ? matcher.group(1) : "";
    }

    enum Visibility {
        PUBLIC("0"), UNLISTED("1"), PRIVATE("2");

        private final String value;

        Visibility(final String value) {
            this.value = value;
        }
    }

    record ParsedGet(boolean ok, String error, String code, String filename, boolean force) {
        static ParsedGet fail(final String error) { return new ParsedGet(false, error, "", "", false); }
    }

    record ParsedPut(boolean ok, String error, String filename, String name, Visibility visibility) {
        static ParsedPut fail(final String error) {
            return new ParsedPut(false, error, "", "", Visibility.UNLISTED);
        }
    }

    record ParsedRun(boolean ok, String error, String code, List<String> arguments, boolean save) {
        static ParsedRun fail(final String error) { return new ParsedRun(false, error, "", List.of(), false); }
    }
}
