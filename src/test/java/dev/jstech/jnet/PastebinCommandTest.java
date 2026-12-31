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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class PastebinCommandTest {

    @Test
    void acceptsOnlyEightCharacterPasteCodes() {
        assertTrue(PastebinCommand.validCode("AbCd1234"));
        assertFalse(PastebinCommand.validCode("abc123"));
        assertFalse(PastebinCommand.validCode("AbCd1234/extra"));
        assertFalse(PastebinCommand.validCode("AbCd123!"));
    }

    @Test
    void acceptsSafeLeafNamesAndRejectsTraversalOrSpecialFiles() {
        assertTrue(PastebinCommand.safeFileName("main.sgs"));
        assertTrue(PastebinCommand.safeFileName("script_1.sig"));
        assertFalse(PastebinCommand.safeFileName("../main.sgs"));
        assertFalse(PastebinCommand.safeFileName("folder/main.sgs"));
        assertFalse(PastebinCommand.safeFileName(".."));
        assertFalse(PastebinCommand.safeFileName("main..sgs"));
        assertFalse(PastebinCommand.safeFileName("AUTOEXEC.DAT"));
        assertFalse(PastebinCommand.safeFileName("bad:name.sgs"));
    }

    @Test
    void parsesGetCodeFilenameAndForceInAnyOrder() {
        final PastebinCommand.ParsedGet parsed = PastebinCommand.parseGet(List.of("-f", "AbCd1234", "main.sgs"));

        assertTrue(parsed.ok());
        assertEquals("AbCd1234", parsed.code());
        assertEquals("main.sgs", parsed.filename());
        assertTrue(parsed.force());
        assertFalse(PastebinCommand.parseGet(List.of("AbCd1234", "a", "b")).ok());
        assertFalse(PastebinCommand.parseGet(List.of("AbCd1234", "--force")).ok());
    }

    @Test
    void parsesUploadVisibilityTitleAndPushEquivalentArguments() {
        final PastebinCommand.ParsedPut parsed = PastebinCommand.parsePut(
                List.of("main.sgs", "--private", "--name", "My Sigma program"));

        assertTrue(parsed.ok());
        assertEquals("main.sgs", parsed.filename());
        assertEquals("My Sigma program", parsed.name());
        assertEquals(PastebinCommand.Visibility.PRIVATE, parsed.visibility());
        assertEquals(PastebinCommand.Visibility.UNLISTED,
                PastebinCommand.parsePut(List.of("main.sgs")).visibility());
        assertFalse(PastebinCommand.parsePut(List.of("main.sgs", "--private", "--public")).ok());
    }

    @Test
    void stripsSaveFlagButPassesProgramArgumentsThrough() {
        final PastebinCommand.ParsedRun parsed = PastebinCommand.parseRun(
                List.of("AbCd1234", "hello", "--save", "world"));

        assertTrue(parsed.ok());
        assertEquals("AbCd1234", parsed.code());
        assertEquals(List.of("hello", "world"), parsed.arguments());
        assertTrue(parsed.save());
        assertFalse(PastebinCommand.parseRun(List.of("AbCd1234", "--save", "--save")).ok());
    }

    @Test
    void urlEncodesPasteFieldsAndExtractsOnlyValidPastebinUrls() {
        final Map<String, String> fields = new LinkedHashMap<>();
        fields.put("api_option", "paste");
        fields.put("api_paste_code", "print(\"hello world\")\n");

        assertEquals("api_option=paste&api_paste_code=print%28%22hello+world%22%29%0A",
                PastebinCommand.formEncode(fields));
        assertEquals("AbCd1234", PastebinCommand.pasteCodeFromResponse("https://pastebin.com/AbCd1234\n"));
        assertEquals("", PastebinCommand.pasteCodeFromResponse("https://evil.example/AbCd1234"));
        assertEquals("", PastebinCommand.pasteCodeFromResponse("Bad API request, invalid api_dev_key"));
    }

    @Test
    void buildsAuthenticatedRawPasteRequestAndRecognizesApiErrors() {
        assertEquals("api_option=show_paste&api_dev_key=dev+key&api_user_key=user%26key&api_paste_key=AbCd1234",
                PastebinCommand.authenticatedRawForm("dev key", "user&key", "AbCd1234"));
        assertTrue(PastebinTransferProcess.isApiError("Bad API request, invalid api_user_key"));
        assertFalse(PastebinTransferProcess.isApiError("class Main { }"));
    }
}
