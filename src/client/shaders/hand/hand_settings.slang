// What the passes for the player's hands get to know of the display and of how its picture is graded.
module hand_settings;
import post.bloom.bloom_fog;

// HandLayerPass.recordLight writes this, 48 bytes.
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
    public uint vignette;
    public float eyeAdaptation;
    // PostSettings.bloomStrength if the hands hold a light, which glows then, and 0 otherwise.
    public float bloomStrength;
};

[[vk::binding(0, 1)]] public ConstantBuffer<HandSettings> hand;

// How much of the hands' own light their glow takes the place of, as bloom does in the picture. 0 without a glow.
public float glowShare()
{
    return hand.bloomStrength > 0 ? bloomShare(hand.bloomStrength) * bloomFogShare(0) : 0;
}
