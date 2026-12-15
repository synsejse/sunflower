package com.synsenetwork.sunflower;

import net.minecraft.resources.Identifier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class Sunflower {
    public static final String MOD_ID = "sunflower";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private Sunflower() {
    }

    public static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath(MOD_ID, path);
    }
}
