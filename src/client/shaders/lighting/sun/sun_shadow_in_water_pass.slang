// The sunlight on surfaces that may be in water, see sun_shadow.slang. As a part of sun_shadow_pass.slang, it would
// take registers that are held for every pixel: 120 instead of 96, which leaves room for 12 instead of 16 waves at a
// time.
import common.frame;
import lighting.sun.sun_shadow;

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (all(pixel < frame.size) && mayBeInWater(pixel))
        writeSunShadow<Medium::Water>(pixel);
}
