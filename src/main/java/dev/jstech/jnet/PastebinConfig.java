/*
 * SPDX-License-Identifier: LicenseRef-All-Rights-Reserved
 *
 * Copyright (C) 2026 jvpts11
 *
 * This file is part of J's Net.
 */
package dev.jstech.jnet;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import net.neoforged.neoforge.common.ModConfigSpec;

/** Server settings for the Pastebin terminal command. Credentials are never logged or bundled. */
public final class PastebinConfig {

    public static final int MAX_PASTE_BYTES = 512 * 1024;
    public static final int REQUEST_INTERVAL_SECONDS = 5;

    private static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();

    public static final ModConfigSpec.ConfigValue<String> API_DEV_KEY = BUILDER
            .comment("Pastebin Developer API key. Required for pastebin put/push and authenticated private-paste reads.")
            .define("pastebin.apiDevKey", "");
    public static final ModConfigSpec.ConfigValue<String> API_USER_KEY = BUILDER
            .comment("Optional Pastebin user key. Required to create or read private pastes; keep this secret.")
            .define("pastebin.apiUserKey", "");
    public static final ModConfigSpec.ConfigValue<Boolean> ENABLE_REMOTE_RUN = BUILDER
            .comment("Allow pastebin run to download and execute remote Sigma# source. Disabled by default.")
            .define("pastebin.enableRemoteRun", false);
    public static final ModConfigSpec.ConfigValue<String> ALLOWED_DOMAINS = BUILDER
            .comment("Comma-separated exact host allow-list. Pastebin commands require pastebin.com to be present.")
            .define("pastebin.allowedDomains", "pastebin.com");
    public static final ModConfigSpec SPEC = BUILDER.build();

    private PastebinConfig() {
    }

    static String apiDevKey() {
        return API_DEV_KEY.get().strip();
    }

    static String apiUserKey() {
        return API_USER_KEY.get().strip();
    }

    static boolean remoteRunEnabled() {
        return ENABLE_REMOTE_RUN.get();
    }

    /** Returns normalized exact hosts from the configured comma-separated allow-list. */
    static Set<String> allowedHosts() {
        final String raw = ALLOWED_DOMAINS.get();
        if (raw == null || raw.isBlank()) {
            return Set.of();
        }
        return Arrays.stream(raw.split(","))
                .map(String::strip)
                .filter(host -> host.matches("(?i)[a-z0-9.-]+"))
                .map(host -> host.toLowerCase(Locale.ROOT))
                .collect(Collectors.toUnmodifiableSet());
    }

    static boolean allowsPastebin() {
        return allowedHosts().contains("pastebin.com");
    }
}
