// What the player chose for the passes of PostProcessPass.
module post_settings;

// PostProcessPass.writeSettings writes this, 32 bytes.
public struct PostSettings
{
    // The share of bloom in the picture.
    public float bloomStrength;
    public float saturation;
    // 0 for none.
    public float sharpening;
    public uint bloom;
    // Only set with bloom.
    public uint bloomFog;
    public uint vignette;
    // How much larger than the display the picture is, see FrameWarp.tracedPixels.
    public float2 overscan;
};

[[vk::binding(0, 1)]] public ConstantBuffer<PostSettings> post;
