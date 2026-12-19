// The G-buffer of all other frames, see gbuffer.slang.
import common.frame;
import geometry.gbuffer;

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 pixel : SV_DispatchThreadID)
{
    if (any(pixel >= frame.size))
        return;

    writeGBuffer<false>(pixel);
}
