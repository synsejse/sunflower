// What the player chose for the passes of PostProcessPass.
module post_settings;

// PostProcessPass.writeSettings writes this, 32 bytes.
public struct PostSettings
{
    // The share of bloom in the picture.
    public float bloomStrength;
    public uint bloom;
    // Only set with bloom.
    public uint bloomFog;
    // How far the exposure follows the brightness of the picture, 0 for not at all, 1 for all the way.
    public float eyeAdaptation;
    // How much larger than the display the picture is, see FrameWarp.tracedPixels.
    public float2 overscan;
    // Since the last frame that did so, negative if there is none.
    public float secondsPassed;
};

[[vk::binding(0, 1)]] public ConstantBuffer<PostSettings> post;
