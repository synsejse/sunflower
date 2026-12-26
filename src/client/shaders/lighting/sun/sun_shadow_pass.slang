// The sunlight on all surfaces but those that sun_shadow_in_water_pass.slang takes care of, see sun_shadow.slang.
import common.frame;
import lighting.sun.sun_shadow;

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (all(pixel < frame.size) && !mayBeInWater(pixel))
        writeSunShadow<Medium::Air>(pixel);
}
