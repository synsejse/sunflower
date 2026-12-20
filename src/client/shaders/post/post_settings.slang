// What the player chose for the passes of PostProcessPass.
module post_settings;

// PostProcessPass.writeSettings writes this, 48 bytes.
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
    // How far the exposure follows the brightness of the picture, 0 for not at all, 1 for all the way.
    public float eyeAdaptation;
    // Since the last frame that did so, negative if there is none.
    public float secondsPassed;
    // How much of its own hue a bright color keeps, see `graded`. 0 for what the tone curve makes of it.
    public float hueKeeping;
    // Peak divided by paper white. Zero for SDR.
    public float headroom;
};

[[vk::binding(0, 1)]] public ConstantBuffer<PostSettings> post;
