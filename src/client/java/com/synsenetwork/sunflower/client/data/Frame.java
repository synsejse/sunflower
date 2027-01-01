package com.synsenetwork.sunflower.client.data;

import com.synsenetwork.sunflower.client.gpu.memory.ShaderStruct;
import com.synsenetwork.sunflower.client.gpu.memory.Std140Writer;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4fc;
import org.joml.Vector3fc;

/**
 * {@code Frame} in {@code frame.slang}, where each member is explained: what all passes of a frame share.
 * {@code FrameUniforms} fills it in anew for each one.
 */
public final class Frame implements ShaderStruct {
    public static final int SIZE_BYTES = 704;

    /** What is either on or off, in the order of {@code Feature} in {@code frame.slang}. */
    public enum Feature {
        HISTORY, SUN_SHADOWS, DIFFUSE_GI, SPECULAR_REFLECTIONS, EMISSIVE_LIGHTS, ENTITY_LIGHTS, FOG,
        VOLUMETRIC_LIGHT, COLORED_LIGHT_FOG, CLOUDS, CLOUD_SHADOWS, NIGHT_NEBULAE, AURORA, WATER_WAVES,
        WATER_CAUSTICS, WATER_FOAM, FANCY_GLASS, TRANSLUCENT_LIGHT, FOLIAGE_SUBSURFACE, INTEGRATED_PBR,
        GLOWING_ORES, RAIN_PUDDLES, SPECIAL_PORTALS, RESTIR_PT, RAW_LIGHT, LONG_EXPOSURE;

        public int bitIf(boolean isOn) {
            return isOn ? 1 << this.ordinal() : 0;
        }
    }

    /** What still holds of the last frame, in the order of {@code Kept} in {@code frame.slang}. */
    public enum Kept {
        VOLUMETRICS, PICTURE, CLOUDS, LIGHT_CONFIDENCE, DI_RESERVOIRS, PT_RESERVOIRS, LIGHT_GRID, HELD_LIGHT, MOD_SKY;

        public int bitIf(boolean isKept) {
            return isKept ? 1 << this.ordinal() : 0;
        }
    }

    /** In the order of {@code Dimension} in {@code frame.slang}. */
    public enum Dimension {
        OVERWORLD, NETHER, END
    }

    /** What the camera is in, in the order of {@code Medium} in {@code frame.slang}. */
    public enum Medium {
        AIR, WATER, LAVA, POWDER_SNOW, OTHER_FLUID
    }

    public Matrix4fc worldToClip;
    public Matrix4fc clipToWorld;
    public Matrix4fc prevWorldToClip;
    public Vec3 cameraDelta;
    public float pixelSpread;
    public Vector3fc eye;
    public int frameIndex;
    public Vector3fc cameraForward;
    /** Of {@link Feature}. */
    public int features;
    public Vector3fc prevEye;
    public DebugView debugView;
    public Vector3fc prevCameraForward;
    public int width;
    public int height;
    public float exposure;
    public float sunIntensity;
    public float ambientIntensity;
    public float blockLightIntensity;
    public float nightBrightness;

    public Vec3 lightGridOrigin;
    public int lightGridKey;
    public Vec3 heldLightPosition;
    public float heldLightRange;
    public Vector3fc heldLightRadiance;
    public float cloudAltitude;

    public Vector3fc sunDirection;
    public Dimension dimension;
    public Vector3fc lightDirection;
    public float lightStrength;
    public Vector3fc biomeColor;
    public float rainFactor;
    public Vec3 cameraWorldPosition;
    public float renderDistanceBlocks;
    public Vector3fc vanillaSkyColor;
    public Medium cameraMedium;
    public Vector3fc vanillaFogColor;
    public float cameraSkyLight;
    public Vec3 endFlashDirection;
    public float endFlashIntensity;
    public Vector3fc lightningOffset;
    public float lightningFlash;
    public Vector3fc moonCoverDirection;
    public float lightshaftSense;
    public float rainStrength;
    public float thunderFactor;
    public float lightningLight;
    public int moonPhase;
    public float seconds;
    public float driftSeconds;
    public float noonFactor;
    public float nightFactor;
    public float sunFactor;
    public float sunVisibility;
    public float inDry;
    public float inSnowy;
    public float inPaleGarden;
    public float inSulfurCaves;
    public float biomeFogDensity;
    public float wetness;
    public Vector3fc nightVision;
    public boolean bossFog;
    public float screenBrightness;
    public float blindness;
    public float darkness;
    public float environmentalFogStart;
    public float environmentalFogScale;
    public float nightSkySeconds;
    public float rainbow;
    public float cloudSeconds;
    public float cloudOriginX;
    public float cloudOriginZ;
    public float cloudSecondsPassed;
    public float cloudLightChange;

    public float jitterU;
    public float jitterV;
    public float sunRadius;
    /** Of {@link Kept}. */
    public int kept;
    public int pictureWidth;
    public int pictureHeight;
    public int lightBounces;
    public float smoothedFps;
    public int unusedMarginX;
    public int unusedMarginY;
    public int lightPaths;
    public float textureSpread;
    public Vec3 wakeCenter;
    public boolean lavaCrust;
    public Vector3fc waterColor;
    public float endLightGrey;

    @Override
    public void write(Std140Writer out) {
        out.put(this.worldToClip).put(this.clipToWorld).put(this.prevWorldToClip);
        out.put(this.cameraDelta).put(this.pixelSpread);
        out.put(this.eye).put(this.frameIndex);
        out.put(this.cameraForward).put(this.features);
        out.put(this.prevEye).put(this.debugView.ordinal());
        out.put(this.prevCameraForward);
        out.put(this.width, this.height);
        out.put(this.exposure).put(this.sunIntensity).put(this.ambientIntensity).put(this.blockLightIntensity);
        out.put(this.nightBrightness);

        out.put(this.lightGridOrigin).put(this.lightGridKey);
        out.put(this.heldLightPosition).put(this.heldLightRange);
        out.put(this.heldLightRadiance).put(this.cloudAltitude);

        out.put(this.sunDirection).put(this.dimension.ordinal());
        out.put(this.lightDirection).put(this.lightStrength);
        out.put(this.biomeColor).put(this.rainFactor);
        out.put(this.cameraWorldPosition).put(this.renderDistanceBlocks);
        out.put(this.vanillaSkyColor).put(this.cameraMedium.ordinal());
        out.put(this.vanillaFogColor).put(this.cameraSkyLight);
        out.put(this.endFlashDirection).put(this.endFlashIntensity);
        out.put(this.lightningOffset).put(this.lightningFlash);
        out.put(this.moonCoverDirection).put(this.lightshaftSense);
        out.put(this.rainStrength).put(this.thunderFactor).put(this.lightningLight).put(this.moonPhase);
        out.put(this.seconds).put(this.driftSeconds);
        out.put(this.noonFactor).put(this.nightFactor).put(this.sunFactor).put(this.sunVisibility);
        out.put(this.inDry).put(this.inSnowy).put(this.inPaleGarden).put(this.inSulfurCaves);
        out.put(this.biomeFogDensity).put(this.wetness);
        out.put(this.nightVision).put(this.bossFog ? 1 : 0);
        out.put(this.screenBrightness).put(this.blindness).put(this.darkness);
        out.put(this.environmentalFogStart).put(this.environmentalFogScale);
        out.put(this.nightSkySeconds).put(this.rainbow);
        out.put(this.cloudSeconds).put(this.cloudOriginX, this.cloudOriginZ);
        out.put(this.cloudSecondsPassed).put(this.cloudLightChange);

        out.put(this.jitterU, this.jitterV).put(this.sunRadius).put(this.kept);
        out.put(this.pictureWidth, this.pictureHeight).put(this.lightBounces).put(this.smoothedFps);
        out.put(this.unusedMarginX, this.unusedMarginY).put(this.lightPaths).put(this.textureSpread);
        out.put(this.wakeCenter).put(this.lavaCrust ? 1 : 0);
        out.put(this.waterColor).put(this.endLightGrey);
    }
}
