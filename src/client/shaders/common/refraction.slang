// Target.REFRACTION. The distance decides which side of the water a hit is on, so it stays at full precision.
module refraction;
import common.frame;

// Reflect the view normal onto the Z axis. The reflection is its own inverse. Adding the Z axis with the
// same sign as the normal keeps the denominator away from zero even when looking straight along Z.
float3 reflectViewPlane(float3 offset)
{
    float3 axis = frame.cameraForward;
    axis.z += axis.z >= 0 ? 1 : -1;
    return offset - axis * (2 * dot(axis, offset) / dot(axis, axis));
}

// The offset from the straight ray has zero view depth. The sky has no depth, so keep its direction instead.
public uint2 packRefraction(float3 offset, float distance, bool sky)
{
    if (distance == 0)
        return 0;
    float2 plane = sky ? toOctahedral(offset) : reflectViewPlane(offset).xy;
    return uint2(f32tof16(plane.x) | (f32tof16(plane.y) << 16), asuint(distance));
}

public float4 unpackRefraction(uint2 packed, uint2 pixel, bool sky)
{
    if (packed.y == 0)
        return 0;
    float2 plane = float2(f16tof32(packed.x), f16tof32(packed.x >> 16));
    float3 offset = sky ? fromOctahedral(plane) - cameraRay(pixel) : reflectViewPlane(float3(plane, 0));
    return float4(offset, asfloat(packed.y));
}
