// What the ReSTIR GI passes remember of a pixel: what one ray has found, standing in for all of them. From "ReSTIR GI:
// Path Resampling for Real-Time Path Tracing" by Ouyang et al., with the weights of "Generalized Resampled Importance
// Sampling" by Lin et al.
module gi_reservoir;
import common.color;
import common.frame;
import common.gbuffer_surface;
import lighting.indirect.gi_bounce;
import lighting.surface_lighting;

static const uint SKY_FLAG = 1u << 24;
static const uint AGE_SHIFT = 25;
// The most that fits.
static const uint MAX_STORED_AGE = 127;
// GiSample.ownTint where nothing is in the way.
static const uint WHITE_TINT = 0xFFFFFF;
// Other positions would see a point at such an angle, or from so close, that the slightest error in either would turn
// into a bright dot.
static const float MIN_SHIFT_COSINE = 1e-3;
static const float MIN_SHIFT_DISTANCE = 0.05;
static const float MAX_JACOBIAN = 10;

// What a ray for diffuse light has found: a point on a surface, or a part of the sky.
public struct GiSample
{
    // Relative to the camera. In the sky, the unit vector to there.
    public float3 point;
    // What comes from there. Glass and water still have to tint that of the sky.
    public float3 radiance;
    // 24 bits: packNormal24 of the triangle's own normal, on the side that the ray came from. In the sky, the packed
    // ownTint instead.
    public uint normalOrTint;
    public bool isSky;

    public static GiSample onSurface(float3 point, float3 radiance, float3 normal)
    {
        return { point, radiance, packNormal24(normal), false };
    }

    public static GiSample inSky(float3 direction, float3 radiance)
    {
        return { direction, radiance, WHITE_TINT, true };
    }

    property float3 normal
    {
        get { return unpackNormal24(normalOrTint); }
    }

    // What glass and water leave of the sky's light on its way to the surface whose ray has found it. Other light isn't
    // tinted.
    public property float3 ownTint
    {
        get
        {
            float3 root = unpackUnorm4x8ToFloat(normalOrTint).rgb;
            return isSky ? root * root : 1;
        }
        // Only in the sky.
        set { normalOrTint = packUnorm4x8(float4(sqrt(newValue), 0)); }
    }

    public float3 directionFrom(float3 position)
    {
        return isSky ? point : normalize(point - position);
    }

    // The solid angle by area around the point, as a surface at `position` sees it. 1 in the sky, which is equally far
    // away from everywhere.
    public float solidAngleFrom(float3 position)
    {
        if (isSky)
            return 1;

        float3 way = point - position;
        float distanceSquared = max(dot(way, way), 1e-10);
        return max(-dot(normal, way), 0) / (distanceSquared * sqrt(distanceSquared));
    }

    // How likely the diffuse ray of a surface is to meet this point, by area around it or by solid angle in the sky.
    // Also the share of its light that the surface gets. Nothing has checked whether it is hidden from there.
    public float densityOn(VisibleSurface surface)
    {
        if (isSky && !seesSky(surface.skyLight))
            return 0;

        return diffuseDensity(directionFrom(surface.position), surface.normal, surface.geometricNormal,
            surface.foliage) * solidAngleFrom(surface.position);
    }

    // Whether a surface at one position may use what the ray of one at another has found.
    public bool isShiftable(float3 from, float3 to)
    {
        if (isSky)
            return true;

        float3 way = point - to;
        float distance = length(way);
        return distance >= MIN_SHIFT_DISTANCE && -dot(normal, way) > MIN_SHIFT_COSINE * distance
            && -dot(normal, point - from) > MIN_SHIFT_COSINE * length(point - from)
            && isFairJacobian(solidAngleFrom(to) / solidAngleFrom(from));
    }
};

// `jacobian` is how much more of the one surface's view an area takes up than of the other's. As all weights here are
// by area, it is part of them already.
public bool isFairJacobian(float jacobian)
{
    return jacobian > 1 / MAX_JACOBIAN && jacobian < MAX_JACOBIAN;
}

// 36 bytes, FrameTargets.GI_RESERVOIR_BYTES. No vectors, which would be aligned to more than 4 of them.
public struct PackedGiReservoir
{
    float point[3];
    // GiSample.normalOrTint in 24 bits, then SKY_FLAG, then GiReservoir.age.
    uint normalOrTintFlags;
    // Four half floats: the radiance and the root of solidAngle.
    uint radiance[2];
    // GiReservoir.weight, for taking its sample out without unpacking the rest.
    public float weight;
    float viewZ;
    // Octahedral normal in 2x 12 bits, confidence in the upper 8.
    uint surfaceNormalConfidence;
};

public struct GiReservoir
{
    public GiSample sample;
    // Takes the place of one over the density of the sample. 0 if neither it nor any other had any light.
    public float weight;
    // How many frames' worth of rays went into it.
    public float confidence;
    // How many frames ago the sample's ray was traced.
    public uint age;

    // The surface it was made for.
    public float3 normal;
    public float viewZ;
    // GiSample.solidAngleFrom there.
    public float solidAngle;

    public PackedGiReservoir pack()
    {
        PackedGiReservoir packed;
        packed.point = { sample.point.x, sample.point.y, sample.point.z };
        packed.normalOrTintFlags = sample.normalOrTint | (sample.isSky ? SKY_FLAG : 0) | min(age, MAX_STORED_AGE) << AGE_SHIFT;
        packed.radiance = {
            packHalf2x16(sample.radiance.rg), packHalf2x16(float2(sample.radiance.b, sqrt(solidAngle)))
        };
        packed.weight = weight;
        packed.viewZ = viewZ;
        packed.surfaceNormalConfidence = packNormal24(normal) | uint(round(confidence)) << 24;
        return packed;
    }

    public static GiReservoir unpack(PackedGiReservoir packed)
    {
        float2 last = unpackHalf2x16ToFloat(packed.radiance[1]);
        GiReservoir reservoir;
        reservoir.sample.point = float3(packed.point[0], packed.point[1], packed.point[2]);
        reservoir.sample.normalOrTint = packed.normalOrTintFlags & (SKY_FLAG - 1);
        reservoir.sample.radiance = float3(unpackHalf2x16ToFloat(packed.radiance[0]), last.x);
        reservoir.sample.isSky = (packed.normalOrTintFlags & SKY_FLAG) != 0;
        reservoir.weight = packed.weight;
        reservoir.age = packed.normalOrTintFlags >> AGE_SHIFT;
        reservoir.confidence = packed.surfaceNormalConfidence >> 24;
        reservoir.normal = unpackNormal24(packed.surfaceNormalConfidence);
        reservoir.viewZ = packed.viewZ;
        reservoir.solidAngle = last.y * last.y;
        return reservoir;
    }

    // For a pixel without a surface that could be lit.
    public static GiReservoir none()
    {
        GiReservoir reservoir = {};
        reservoir.normal = float3(0, 1, 0);
        reservoir.viewZ = SKY_VIEW_Z;
        return reservoir;
    }
};
