// What water, glass and other translucent blocks look like and how they tint light: the materials of Complementary
// Unbound. Colors are gamma-encoded, as its formulas mix them. Traces nothing, see translucent_rays.slang and
// translucency.slang for that.
module water_glass;
import atmosphere;
import color;
import frame;
import noise_texture;
import terrain;

// SceneBindings binds it: the slopes of waves in red and green and their height in alpha. It repeats after 1.
[[vk::binding(6, 0)]] Sampler2D<float4> waveImage;

// Surface.material, mirrored in TranslucentMaterials. Entities, particles and all other blocks have none.
public static const uint MATERIAL_NONE = 0;
public static const uint MATERIAL_WATER = 1;
// A water surface seen from within the water.
public static const uint MATERIAL_WATER_INSIDE = 2;
public static const uint MATERIAL_GLASS = 3;
public static const uint MATERIAL_STAINED_GLASS = 4;
public static const uint MATERIAL_TINTED_GLASS = 5;
public static const uint MATERIAL_ICE = 6;
public static const uint MATERIAL_SLIME = 7;
public static const uint MATERIAL_HONEY = 8;

// Width of the frame around a block of glass.
static const float GLASS_FRAME = 1.0 / 16;
static const float GLASS_OPACITY = 0.25;

static const float WAVE_TEXELS = 256;
// Waves narrower than this many texels per pixel would flicker, as nothing smooths them out over time yet.
static const float WAVE_FADE_TEXELS = 8;
// Blocks after which all patterns on water repeat, so that positions can start over without a seam.
static const float WAVE_PERIOD = 1000;
static const float WAVE_SCALE = 0.032;
static const float WATER_SPEED = 1.1;
static const float WATER_IOR = 1.333;
// How far waves may turn a ray, at most. Close to total reflection there would be no limit.
static const float MAX_REFRACTION = 0.1;
// Water swallows what is behind it as exp(-WATER_DENSITY * distance).
static const float WATER_DENSITY = 0.075;
// Beyond this, more water makes no difference to the light of the sky, but exp would overflow.
static const float MAX_WATER_DEPTH = 64;

public bool isWater(uint material)
{
    return material == MATERIAL_WATER || material == MATERIAL_WATER_INSIDE;
}

bool isGlass(uint material)
{
    return material >= MATERIAL_GLASS && material <= MATERIAL_TINTED_GLASS;
}

// Whether the block this far away in the plane of the face is the same glass, see TranslucentMaterials.connections.
bool isConnected(uint connections, int column, int row)
{
    uint index = uint((row + 1) * 3 + column + 1);
    return (connections >> (index > 4 ? index - 1 : index) & 1) != 0;
}

// Where to sample a surface's texture. Where the frame of a glass block meets the same glass, that is the middle of the
// texture instead, so that blocks next to each other look like one pane.
public float2 connectedUv(Surface surface)
{
    if (surface.connections == 0 || frame.fancyGlass == 0)
        return surface.uv;

    float3 facing = abs(surface.geometricNormal);
    uint axis = facing.y >= facing.x && facing.y >= facing.z ? 1 : facing.x >= facing.z ? 0 : 2;
    float3 inBlock = surface.sectionPosition - floor(surface.sectionPosition - surface.geometricNormal * 0.01);
    float2 position = float2(inBlock[(axis + 1) % 3], inBlock[(axis + 2) % 3]);
    int2 edge = select(position > 1 - GLASS_FRAME, int2(1), select(position < GLASS_FRAME, int2(-1), int2(0)));
    if (all(edge == 0))
        return surface.uv;

    // The index of (0, 0) is another block's, but then there is no edge to connect.
    bool columnConnected = edge.x == 0 || isConnected(surface.connections, edge.x, 0);
    bool rowConnected = edge.y == 0 || isConnected(surface.connections, 0, edge.y);
    bool cornerConnected = any(edge == 0) || isConnected(surface.connections, edge.x, edge.y);
    return columnConnected && rowConnected && cornerConnected ? surface.spriteMiddle : surface.uv;
}

// Whether the camera sees anything of a translucent surface whose texture has this alpha there.
public bool isLayerVisible(Surface surface, float alpha, float minAlpha)
{
    if (surface.isCovered && frame.fancyGlass != 0)
        return false;
    return alpha >= minAlpha || isWater(surface.material)
        || surface.material == MATERIAL_GLASS && frame.fancyGlass != 0;
}

// ---- Waves ----

// In the plane of the surface, the same for the sides of waterfalls.
float2 wavePosition(float3 position)
{
    float3 camera = frame.cameraWorldPosition;
    return WAVE_SCALE * (fmod(camera.xz, WAVE_PERIOD) + position.xz + (camera.y + position.y) * 2);
}

float2 waveWind()
{
    return float2(0, -frame.seconds * WATER_SPEED * 0.018);
}

// `footprint` is the width of a pixel in the same units as `position`.
float2 waveSlope(float2 position, float footprint)
{
    float2 slope = waveImage.SampleLevel(position, 0).rg - 0.5;
    return slope / (1 + squared(footprint * WAVE_TEXELS / WAVE_FADE_TEXELS));
}

// Two tangents and the normal, as rows.
float3x3 waterBasis(float3 normal)
{
    if (abs(normal.y) > 0.5)
    {
        float3 tangent = normalize(float3(normal.y, -normal.x, 0));
        return float3x3(tangent, cross(tangent, normal), normal);
    }
    float3 tangent = normalize(cross(float3(0, 1, 0), normal));
    return float3x3(tangent, cross(tangent, normal), normal);
}

struct Waves
{
    float3 normal;
    // Bends more, for the glitter of the sun.
    float3 highlightNormal;
};

// The width of a pixel on a surface that far away. Grazing views stretch it, but only in one direction.
float footprintOn(Surface surface, float3 direction, float distance)
{
    return distance * frame.pixelSpread / sqrt(max(abs(dot(surface.geometricNormal, direction)), 0.05));
}

Waves wavesOn(Surface surface, float3 direction, float distance)
{
    float3 flat = surface.geometricNormal;
    if (frame.waterWaves == 0)
        return { flat, flat };

    float fresnel = saturate(1 + dot(flat, direction));
    float3x3 basis = waterBasis(flat);
    float2 position = wavePosition(surface.position) * 2.5;
    float2 wind = waveWind() * 2.5;
    float footprint = footprintOn(surface, direction, distance) * WAVE_SCALE * 2.5;

    // Moves the waves to where the ray would meet their height.
    float3 view = mul(basis, direction);
    float2 parallax = -0.01 * view.xy / min(view.z, -0.05);
    for (int i = 0; i < 4; i++)
    {
        position += parallax * waveImage.SampleLevel(position - wind, 0).a;
        position += parallax * waveImage.SampleLevel(position * 0.25 - 0.5 * wind, 0).a;
    }

    float2 medium = waveSlope(position + wind, footprint);
    float2 small = waveSlope(position * 4 - 2 * wind, footprint * 4);
    float2 big = waveSlope(position * 0.25 - 0.5 * wind, footprint * 0.25)
        + waveSlope(position * 0.05 - 0.05 * wind, footprint * 0.05);
    float2 slope = (medium * 1.70 + small * 0.75 + big * 2.00) * 6 * (1 - 0.7 * fresnel);
    slope *= 0.03 * min(surface.skyLight * 1.07, 1) + 0.01;

    float3 normal = mul(float3(slope, sqrt(saturate(1 - dot(slope, slope)))), basis);
    // Waves that face away from the viewer would reflect what is below them.
    float reflectedUp = max(dot(flat, reflect(direction, normal)), 0);
    normal = normalize(lerp(normal, flat, pow(saturate(1 - reflectedUp), 8) * 0.5));
    float3 highlightNormal = normalize(mul(float3(medium + 0.5 * small, 1), basis));
    return { normal, highlightNormal };
}

// Where a ray goes on behind a water surface. Only the waves turn it, by as much as Snell's law says: what still water
// does to it would move blocks away from where the crosshair finds them.
public float3 refractedDirection(Surface surface, float3 direction, float distance)
{
    float3 flat = surface.geometricNormal;
    float ratio = surface.material == MATERIAL_WATER_INSIDE ? WATER_IOR : 1 / WATER_IOR;
    float3 expected = refract(direction, flat, ratio);
    float3 bent = refract(direction, wavesOn(surface, direction, distance).normal, ratio);
    if (all(expected == 0) || all(bent == 0))
        return direction;

    float3 turn = bent - expected;
    turn *= min(1, MAX_REFRACTION / max(length(turn), 1e-6));
    float3 turned = normalize(direction + turn);
    return dot(turned, flat) < 0 ? turned : direction;
}

// ---- Materials ----

// One translucent surface as the camera sees it, before any light falls on it.
public struct LayerMaterial
{
    public float3 color;
    public float opacity;
    // What it leaves of the light in the air behind it.
    public float3 airTint;
    public float3 normal;
    public float smoothness;
    // How bright the sun's highlight is.
    public float highlight;
    // How much of the color a reflection replaces.
    public float reflectance;
    // Looks the same from all directions.
    public bool isEvenlyLit;
};

// The share of what is behind water that this much of it hides.
public float waterOpacity(float depth)
{
    return 0.98 * (0.25 + 0.75 * (1 - exp(-WATER_DENSITY * max(depth, 0))));
}

// Foam where the ground is less than a bit below the surface. `groundHeight` is relative to the camera.
float foamOn(Surface surface, float groundHeight)
{
    if (frame.waterFoam == 0 || surface.geometricNormal.y <= 0.99)
        return 0;

    float noise = sampleNoise(wavePosition(surface.position) * 4 + waveWind() * 0.5).g;
    float threshold = max(squared(noise) * 1.6, 1e-4);
    float foam = squared(saturate((threshold + groundHeight - surface.position.y) / threshold));
    foam *= frame.dimension == DIM_END ? 0.6 : 0.4 + 0.25 * surface.skyLight;
    // Only on the surface of full blocks of water, not on what flows away.
    return foam * saturate((frac(frame.cameraWorldPosition.y + surface.position.y) - 0.7) * 10);
}

// `depth` is how much water there is behind the surface along the ray.
LayerMaterial waterMaterial(Surface surface, float alpha, float3 direction, float distance, float depth,
                            float groundHeight)
{
    float3 flat = surface.geometricNormal;
    float fresnel = saturate(1 + dot(flat, direction));
    float fresnel4 = squared(squared(fresnel));
    float skyLight = min(surface.skyLight * 1.07, 1);
    Waves waves = wavesOn(surface, direction, distance);

    float3 tint = saturate(surface.tint.rgb);
    float3 base = tint;
    base.g = max(base.g, 0.39);
    LayerMaterial material;
    material.color = 0.375 * base * (2 - base) * float3(1, 0.85, 0.8);
    material.airTint = normalize(1 - squared(squared(1 - tint)) + 1e-4) * float3(1, 0.88, 1);
    material.normal = waves.normal;
    material.smoothness = 1;
    material.isEvenlyLit = frame.cameraMedium == MEDIUM_WATER;

    float upwards = 0.5 + 0.5 * max(flat.y, 0);
    if (material.isEvenlyLit)
    {
        material.opacity = max(alpha, 0.1);
        material.reflectance = upwards / material.opacity;
        material.airTint *= 1 - 0.9 * max(0.5 * sqrt(fresnel4), fresnel4);
    }
    else
    {
        float noise = sampleNoise((wavePosition(surface.position) + waveWind()) * 0.25).g;
        material.color = pow(material.color, 1 + (noise - 0.5) * 0.25);
        material.opacity = waterOpacity(depth);
        // Clearer water in caves, and more color under the open sky.
        float fog = 1 - exp(-WATER_DENSITY * max(depth, 0));
        material.color *= 2.5 - easeOut(fog, 4) - 0.5 * skyLight;

        float foam = foamOn(surface, groundHeight);
        material.color = lerp(material.color, float3(0.9, 0.95, 1.05), foam);
        material.opacity = lerp(material.opacity, 1, foam);
        material.reflectance = (fresnel * fresnel * fresnel * 0.85 + 0.15) * (1 - foam) * upwards;
    }
    material.reflectance = saturate(material.reflectance);
    material.opacity = lerp(material.opacity, 1, fresnel4);

    float texels = footprintOn(surface, direction, distance) * 16;
    float glitter = max(dot(waves.highlightNormal, frame.lightDirection), 0)
        / max(dot(flat, frame.lightDirection), 0.17);
    float blur = min(sqrt(log2(max(texels, 1))) * 0.45, 1);
    material.highlight = 0.24 * lerp(squared(squared(glitter * 1.1)), 1, blur);
    return material;
}

// Glass reflects more the further away it is, and nothing right in front of the camera, where it is also clearer.
void adjustToDistance(inout LayerMaterial material, inout float fresnel, inout float strength, float distance)
{
    float far = smoothstep(0, 192, distance);
    material.opacity = lerp(material.opacity, 1, far * 0.75);
    fresnel = lerp(fresnel, 1, far * 0.25);
    strength = lerp(strength, strength / max(material.opacity, 1e-3), far);
    strength *= smoothstep(0.3, 1.8, distance);
    material.opacity = lerp(squared(material.opacity), material.opacity, 0.5 + 0.5 * smoothstep(0.5, 4, distance));
}

// What a translucent surface is made of. `texel` is its texture times its tint; `depth` and `groundHeight` as for
// waterMaterial.
public LayerMaterial layerMaterial(Surface surface, float4 texel, float3 direction, float distance, float depth,
                                   float groundHeight)
{
    if (isWater(surface.material))
        return waterMaterial(surface, texel.a, direction, distance, depth, groundHeight);

    LayerMaterial material;
    material.color = texel.rgb;
    material.opacity = texel.a;
    material.normal = surface.normal;
    material.smoothness = 0;
    material.highlight = 1;
    material.isEvenlyLit = false;

    float fresnel = saturate(1 + dot(surface.geometricNormal, direction));
    fresnel *= fresnel * fresnel;
    float strength = 0;
    bool hasAirTint = false;
    switch (surface.material)
    {
    case MATERIAL_GLASS:
        if (texel.a > 0.001)
        {
            material.smoothness = 1;
            material.highlight = 3.5;
            strength = 0.5;
            material.airTint = 0;
            hasAirTint = true;
            break;
        }
        material.smoothness = 0.5;
        material.highlight = 2.5;
        strength = 1;
        material.color = float3(0.75, 0.8, 0.85);
        material.opacity = GLASS_OPACITY;
        adjustToDistance(material, fresnel, strength, distance);
        // In the dark, Complementary Shaders leaves out some of its pixels. This is what they add up to.
        material.opacity *= saturate(squared(frame.cameraSkyLight) * 1.1 - 0.05);
        break;
    case MATERIAL_TINTED_GLASS:
    case MATERIAL_STAINED_GLASS:
        if (surface.material == MATERIAL_TINTED_GLASS)
            material.opacity = pow(max(material.opacity, 1e-3), 1 - fresnel);
        else
            material.highlight = 1.5;
        material.smoothness = surface.material == MATERIAL_TINTED_GLASS ? 0 : 0.5;
        strength = 1;
        adjustToDistance(material, fresnel, strength, distance);
        break;
    case MATERIAL_ICE:
        material.smoothness = texel.g * texel.g * texel.g;
        material.highlight = squared(min(squared(texel.g) * 1.5, 1)) * 3.5;
        strength = 0.7;
        break;
    case MATERIAL_SLIME:
    case MATERIAL_HONEY:
        material.smoothness = (surface.material == MATERIAL_SLIME ? texel.g : texel.r) * 0.7;
        material.highlight = 2.5;
        strength = surface.material == MATERIAL_SLIME ? 0.7 : 1;
        material.airTint = squared(texel.rgb) * 0.2;
        hasAirTint = true;
        break;
    default:
        break;
    }

    if (!hasAirTint)
    {
        float clearness = 1 - squared(squared(material.opacity));
        material.airTint = lerp(0.666, material.color * clearness, material.opacity);
    }
    material.reflectance = saturate((fresnel * 0.85 + 0.15) * strength);
    return material;
}

// ---- Highlights ----

// The squared cosine between the normal and the halfway vector to the nearest point of a round light. From "The
// Rendering of Horizon Zero Dawn".
float areaCosHalfSquared(float tanRadius, float cosLight, float cosView, float viewLight)
{
    float cosRadius = 1 / sqrt(1 + tanRadius * tanRadius);
    float reflectedLight = 2 * cosLight * cosView - viewLight;
    if (reflectedLight >= cosRadius)
        return 1;

    float scale = cosRadius * tanRadius / sqrt(max(1 - reflectedLight * reflectedLight, 1e-7));
    float normalT = scale * (cosView - reflectedLight * cosLight);
    float viewT = scale * (2 * cosView * cosView - 1 - reflectedLight * viewLight);
    float triple = sqrt(saturate(1 - cosLight * cosLight - cosView * cosView - viewLight * viewLight
        + 2 * cosLight * cosView * viewLight));

    float normalB = scale * triple;
    float viewB = scale * (2 * triple * cosView);
    float normalSum = cosLight * cosRadius + cosView + normalT;
    float viewSum = viewLight * cosRadius + 1 + viewT;
    float p = normalB * viewSum;
    float q = normalSum * viewSum;
    float s = viewB * normalSum;
    float numerator = q * (-0.5 * p + 0.25 * viewB * normalSum);
    float denominator = p * p + s * (s - 2 * p) + normalSum * ((cosLight * cosRadius + cosView) * viewSum * viewSum
        + q * (-0.5 * (viewSum + viewLight * cosRadius) - 0.5));
    float twice = 2 * numerator / max(denominator * denominator + numerator * numerator, 1e-12);
    float sine = twice * denominator;
    float cosine = 1 - twice * numerator;
    normalT = cosine * normalT + sine * normalB;
    viewT = cosine * viewT + sine * viewB;

    float cosHalf = cosView + cosLight * cosRadius + normalT;
    return saturate(cosHalf * cosHalf / max(2 * (viewLight * cosRadius + viewT) + 2, 1e-6));
}

// The sun's or the moon's highlight on a layer, before its color.
public float layerHighlight(LayerMaterial material, float3 geometricNormal, float3 direction)
{
    float3 light = frame.lightDirection;
    float cosLight = max(dot(material.normal, light), 0);
    float3 halfway = normalize(light - direction + 1e-6);
    float cosHalfLight = saturate(dot(halfway, light));
    float smoothness = easeOut(material.smoothness * 0.9 + 0.1, 2);
    float roughness = squared(squared(1.35 - smoothness));

    float cosHalfSquared = areaCosHalfSquared(0.01, cosLight, dot(material.normal, -direction), dot(-direction, light));
    float denominator = cosHalfSquared * roughness - cosHalfSquared + 1;
    float distribution = roughness / (3.14159265 * denominator * denominator);
    float fresnel = exp2((-5.55473 * cosHalfLight - 6.98316) * cosHalfLight) * 0.95 + 0.05;
    float visible = easeOut(cosLight * max(dot(geometricNormal, light), 0), 8);
    float specular = max(visible * distribution * fresnel / max(squared(cosHalfLight), 1e-4), 0);
    return specular / (0.125 * specular + 1) * material.highlight;
}

// ---- Light that shines through ----

float3 tintedBy(float3 color, float alpha)
{
    float3 tint = lerp(1, color, pow(alpha, (1 - alpha) * 0.5) * 1.05);
    return max(tint, 0) * (1 - pow(alpha, 64));
}

// Light that waves bundle on the ground, in the color of the water.
float3 caustics(Surface surface)
{
    float pattern = 0;
    if (frame.waterCaustics != 0)
    {
        static const float OFFSET = 0.001;
        static const float CONTRAST = 14;
        float2 position = fmod(frame.cameraWorldPosition.xz, WAVE_PERIOD) + surface.position.xz;
        float2 wind = float2(0, frame.seconds * WATER_SPEED * 0.035);
        float2 first = position * 0.08 + wind;
        float2 second = position * 0.06 - wind;
        float2 difference = waveImage.SampleLevel(first + float2(OFFSET, 0), 0).rg
            - waveImage.SampleLevel(first - float2(OFFSET, 0), 0).rg
            + waveImage.SampleLevel(second + float2(0, OFFSET), 0).rg
            - waveImage.SampleLevel(second - float2(0, OFFSET), 0).rg;
        pattern = (difference.x + difference.y) * CONTRAST;
    }
    float brightness = saturate(pattern * 0.8 + 0.35) * 0.65 + 0.35;
    return pow(brightness * surface.tint.rgb * float3(0.6, 0.8, 1.1), 0.75) * 0.5;
}

// What is left of the light of sun and moon behind a translucent block, gamma-encoded. Where `skyLight` on the
// surface that it falls on is high, it can be more than without: waves bundle it.
public float3 sunTintOf(Surface surface, float4 texel, float skyLight)
{
    float3 tint;
    switch (surface.material)
    {
    case MATERIAL_WATER:
        // Counts where the light leaves the water on the way back to the sun.
        return 1;
    case MATERIAL_WATER_INSIDE:
        tint = caustics(surface);
        break;
    case MATERIAL_GLASS:
        if (texel.a > 0.5)
            return 0;
        tint = 0.1 * (1 - GLASS_OPACITY);
        break;
    case MATERIAL_ICE:
        tint = tintedBy(squared(squared(texel.rgb)), texel.a) * 0.14;
        break;
    default:
        tint = tintedBy(texel.rgb, texel.a) * 0.1;
        break;
    }

    float gain = 2.5 + 5.5 * (skyLight - skyLight * squared(1 - skyLight)) + 2 * squared(skyLight);
    float power = lerp(frame.cameraMedium == MEDIUM_WATER ? 1.5 : 2, 0.5, squared(squared(skyLight)));
    return pow(tint * gain, power);
}

// The same for light of emissive blocks, linear. Vanilla's passes through clear glass and water too, but not through
// tinted glass.
public float3 emitterTintOf(Surface surface, float4 texel)
{
    switch (surface.material)
    {
    case MATERIAL_TINTED_GLASS:
        return 0;
    case MATERIAL_STAINED_GLASS:
    case MATERIAL_ICE:
    case MATERIAL_SLIME:
    case MATERIAL_HONEY:
        return gammaToLinear(tintedBy(texel.rgb, texel.a));
    default:
        return 1;
    }
}

// The same for light of the sky, linear. A ray enters the water at one surface and leaves it at another, whose
// distances make up the way through the water in whatever order they come.
public float3 skyTintOf(Surface surface, float4 texel, float distance)
{
    if (!isWater(surface.material))
        return emitterTintOf(surface, texel);

    float3 density = WATER_DENSITY * (3 - 2 * surface.tint.rgb);
    distance = min(distance, MAX_WATER_DEPTH);
    return exp(density * (surface.material == MATERIAL_WATER ? distance : -distance));
}
