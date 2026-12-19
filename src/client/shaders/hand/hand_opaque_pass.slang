import hand.hand_shading;

[shader("compute")]
[numthreads(8, 8, 1)]
void main(uint2 thread : SV_DispatchThreadID)
{
    drawHands<false>(thread);
}
