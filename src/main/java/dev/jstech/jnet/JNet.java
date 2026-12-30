/*
 * SPDX-License-Identifier: LicenseRef-All-Rights-Reserved
 *
 * Copyright (C) 2026 jvpts11
 *
 * This file is part of J's Net.
 */
package dev.jstech.jnet;

import com.mojang.logging.LogUtils;
import dev.jstech.computers.program.cli.CliCommands;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import org.slf4j.Logger;

@Mod(JNet.MODID)
public final class JNet {

    public static final String MODID = "jnet";
    public static final Logger LOGGER = LogUtils.getLogger();

    public JNet(final net.neoforged.bus.api.IEventBus modEventBus) {
        modEventBus.addListener(FMLCommonSetupEvent.class, JNet::commonSetup);
    }

    private static void commonSetup(final FMLCommonSetupEvent event) {
        // The released J's Computers API 23 exposes the terminal command registry, but not add-on Sigma calls.
        CliCommands.register(new HttpCommand("wget"));
        CliCommands.register(new HttpCommand("curl"));
        LOGGER.info("J's Net loaded");
    }
}
