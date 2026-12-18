// How much of what a pixel had picked last frame still counts.
module reservoir_history;
import common.frame;
import common.gbuffer_surface;

// How far something may have moved through the world, in blocks, while what it had found still counts.
static const float MOVING_REACH = 0.5;
// How many blocks a turn of the camera by one radian counts as: it turns what the player holds into other light.
static const float TURN_REACH = 1;
static const float MIN_MOVING_CONFIDENCE = 2;

// The share of what a pixel had found that still counts, from last frame's light_confidence_pass.slang: little where
// the light of emissive blocks has just changed. A pick that says "nothing here" would else hold a new lamp back for
// as long as it is remembered, and one of a lamp that is gone would dim the others.
public float lightConfidence(Texture2D<float> prevConfidence, uint2 prevPixel)
{
    if (!frame.has(Kept::LightConfidence))
        return 1;

    uint2 cells;
    prevConfidence.GetDimensions(cells.x, cells.y);
    return prevConfidence[min(prevPixel * cells / frame.size, cells - 1)];
}

// How many frames the past may count for on a surface, `limit` at most. The player's hands are in other light with
// every step and turn, so what they had found some frames ago is wrong for where they are now.
public float confidenceLimit(VisibleSurface surface, float limit)
{
    if (!surface.isHand)
        return limit;

    float turn = acos(saturate(dot(frame.cameraForward, frame.prevCameraForward)));
    float movement = length(frame.cameraDelta) + turn * TURN_REACH;
    return clamp(MOVING_REACH / max(movement, 1e-4), MIN_MOVING_CONFIDENCE, limit);
}
