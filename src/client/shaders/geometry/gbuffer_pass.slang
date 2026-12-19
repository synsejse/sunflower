// The G-buffer while rain may leave puddles, see gbuffer.slang. SunflowerRenderer picks it or gbuffer_dry_pass.slang.
import common.frame;
import geometry.gbuffer;

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.size))
        return;

    writeGBuffer<true>(pixel);
}
