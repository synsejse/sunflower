// What the passes for the player's hands get to know of the display and of how its picture is graded.
module hand_settings;
import post.bloom.bloom_fog;
import post.bloom.bloom_upsample;

// HandLayerPass.recordLight writes this, 64 bytes.
public struct HandSettings
{
    // The corner of the part of the display that the hands are in, in pixels, and its size.
    public uint2 areaCorner;
    public uint2 areaSize;
    public uint2 displaySize;
    // Since hand_light_pass.slang ran last, negative if it has nothing to go on from.
    public float secondsPassed;
    // These four are the picture's, see PostSettings.
    public float saturation;
    public float hueKeeping;
    public uint vignette;
    public float eyeAdaptation;
    // PostSettings.bloomStrength and bloomFog if the hands hold a light, which glows then. Both 0 otherwise.
    public float bloomStrength;
    public uint bloomFog;
    // Half-open interval of empty columns between the hands, from DynamicMesh.screenArea.
    public uint gapStart;
    public uint gapEnd;
};

[[vk::binding(0, 1)]] public ConstantBuffer<HandSettings> hand;

// How much of the hands' own light their glow takes the place of, as bloom does in the picture. 0 without a glow.
public float glowShare()
{
    if (hand.bloomStrength <= 0)
        return 0;

    float share = bloomShare(hand.bloomStrength);
    return hand.bloomFog != 0 ? share * bloomFogShare(0) : share;
}
