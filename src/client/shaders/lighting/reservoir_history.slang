// How much of what a pixel had picked last frame still counts.
module reservoir_history;
import common.frame;
import common.gbuffer_surface;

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
