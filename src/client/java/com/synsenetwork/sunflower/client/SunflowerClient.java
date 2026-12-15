package com.synsenetwork.sunflower.client;

import com.synsenetwork.sunflower.client.render.SunflowerRenderer;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;

public class SunflowerClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        ClientLifecycleEvents.CLIENT_STARTED.register(client -> SunflowerRenderer.start());
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> SunflowerRenderer.stop());
    }
}
