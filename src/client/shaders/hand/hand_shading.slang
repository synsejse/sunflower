// Draws the player's hands and what they hold as a layer of their own, which HandLayerPass lays over the finished
// picture. Nothing of the world is missing behind them that way, which every picture needs that is made from another
// one: a frame that is turned after it was traced, or one that is generated between two. Rays from the camera meet only
// the hands here, several for each pixel of the display, as nothing after this smooths their edges. Their light is that
// at the camera (see eye_light.slang), and they are exposed and graded like the picture. What bloom is to the picture,
// a glow of their own is to them: hand_glow_pass.slang spreads the light that goes out from here.
module hand_shading;
import air.fog;
import common.color;
import common.frame;
import common.visible_surface;
import geometry.ray_traversal;
import geometry.terrain;
import geometry.texture_filter;
import geometry.vertex_light_word;
import hand.eye_light;
import hand.hand_settings;
import lighting.emissive.light_grid;
import lighting.lit_surface;
import material.entity_effects;
import material.hit_material;
import material.ipbr.ipbr;
import material.material_response;
import post.grading;
import translucency.translucent_rays;
import translucency.water_glass;

// Its only element, from hand_light_pass.slang.
[[vk::binding(1, 1)]] StructuredBuffer<EyeLight> eyeLight;
// What eye_adaptation_pass.slang leaves, a power of 2. Not valid without HandSettings.eyeAdaptation.
[[vk::binding(2, 1)]] StructuredBuffer<float> adaptation;
// As large as the display. Colors are multiplied by their alpha, which is how much of the world a pixel hides.
[[vk::binding(3, 1)]] [[vk::image_format("rgba8")]] RWTexture2D<float4> handPicture;
// The same pixels before they are graded: linear, exposed and multiplied by their alpha. Only written with a glow.
[[vk::binding(4, 1)]] [[vk::image_format("rgba16f")]] RWTexture2D<float4> handLight;

static const uint SAMPLES = 4;
// Where in a pixel each ray goes, from its middle: no two in the same row or column.
static const float2 SAMPLE_OFFSETS[SAMPLES] = {
    float2(-0.125, -0.375), float2(0.375, -0.125), float2(-0.375, 0.125), float2(0.125, 0.375)
};
// Hands are drawn this close to the camera at most, in blocks. Rays that end there pass by the world.
static const float HAND_REACH = 1;
// Less of a layer isn't worth looking for more.
static const float MIN_ALPHA = 1e-3;

// Direction of the camera ray through a place on the display, in pixels. The traced picture may show more than the
// display around it, the same on all sides, see FrameWarp.tracedPixels.
float3 displayRay(float2 position)
{
    float2 margin = (float2(frame.pictureSize) - float2(hand.displaySize)) / 2;
    return rayThrough((position + margin) / frame.pictureSize);
}

// A surface of the hands with the light at the camera on it.
struct LitHand
{
    VisibleSurface surface;
    FoundLight light;

    __init(Surface hit, float3 normal, float roughness, float3 direction, EyeLight eye)
    {
        surface.position = hit.position;
        surface.normal = normal;
        surface.geometricNormal = hit.geometricNormal;
        surface.view = -direction;
        surface.roughness = roughness;
        surface.viewZ = viewDepth(hit.position);
        surface.skyLight = hit.skyLight;
        surface.blockLight = hit.blockLight;
        surface.foliage = Foliage::None;
        surface.isDynamic = true;

        light.sunVisibility = eye.sun.rgb;
        light.diffuse = heldLightOnHand(normal);
        if (frame.has(Feature::DiffuseGi | Feature::EmissiveLights))
            light.diffuse += eye.diffuseOn(normal);
        light.reflection = frame.has(Feature::SpecularReflections) ? eye.radianceFrom(reflect(direction, normal)) : 0;
    }
};

// What an opaque surface of the hands shows, linear.
float3 handColor(SceneHit hit, float3 direction, RayFootprint footprint, EyeLight eye)
{
    ShadedHit shaded = ShadedHit(hit, direction, footprint);
    IpbrMaterial material = shaded.material;
    if (hit.hasFlag(FLAG_UNLIT))
        return srgbToLinear(material.color);

    LitHand lit = LitHand(shaded.surface, shaded.surface.normal, roughnessOf(material.smoothness), direction, eye);
    MaterialResponse response = MaterialResponse(material.highlightSmoothness, material.smoothness, material.fresnel,
        material.highlightStrength);
    return litSurface(lit.surface, material.color, shaded.emission(), response, lit.light);
}

// A see-through part of what the hands hold: its color, gamma-encoded as translucency_pass.slang mixes such layers,
// and how much it hides of what is behind it.
float4 heldLayer(SceneHit hit, float3 direction, RayFootprint footprint, EyeLight eye)
{
    Surface surface = hit.surface(direction);
    float4 texel = sampleSurface(hit, surface, direction, footprint);
    texel.rgb = withEntityEffects(surface, texel.rgb);
    LayerMaterial material = layerMaterial(surface, texel, direction, hit.distance, 0, 0);

    float3 color = material.color;
    LitHand lit = LitHand(surface, material.normal, 1, direction, eye);
    if (!hit.hasFlag(FLAG_UNLIT))
        color *= linearToGamma(evenLightOn(lit.surface, lit.light, 1));
    return float4(lerp(color, linearToGamma(lit.light.reflection), material.reflectance), material.opacity);
}

// What one camera ray shows of the hands as the display shows it, multiplied by its alpha. `light` is the same before
// it is graded, with what the glow takes of it.
float4 shownAlong<let translucent : bool>(inout RayQuery<RAY_FLAG_NONE> query, float3 direction, EyeLight eye,
                                          float exposure, out float3 light)
{
    light = 0;
    RayFootprint footprint = RayFootprint.cone(direction, frame.pixelSpread);
    SceneHit hit = trace(query, frame.eye, direction, MASK_HAND, footprint, HAND_REACH);
    // Gamma-encoded and multiplied by alpha while the layers go on, from back to front.
    float4 shown = hit.exists() ? float4(linearToGamma(handColor(hit, direction, footprint, eye)), 1) : 0;
    if (translucent)
    {
        LayerStack layers;
        layers.count = 0;
        traceLayers(query, frame.eye, direction, footprint, 0, hit.exists() ? hit.distance : HAND_REACH, 0, layers,
            MASK_HAND_TRANSLUCENT);
        for (int i = int(layers.count) - 1; i >= 0; i--)
        {
            float4 layer = heldLayer(layers.hits[i], direction, footprint, eye);
            // What only adds light hides nothing.
            if (layers.hits[i].hasFlag(FLAG_ADDITIVE))
                shown.rgb += layer.rgb * layer.a;
            else
                shown = float4(layer.rgb, 1) * layer.a + shown * (1 - layer.a);
        }
    }
    if (shown.a < MIN_ALPHA)
        return 0;

    float3 color = shown.rgb / shown.a;
    if (frame.cameraMedium == Medium::Water)
        color = seenFromWater(color);
    float3 exposed = gammaToLinear(color) * exposure;
    light = exposed * shown.a;
    return float4(graded(exposed * (1 - glowShare()), hand.saturation, hand.hueKeeping), 1) * shown.a;
}

public void drawHands<let translucent : bool>(uint2 thread)
{
    if (any(thread >= hand.areaSize))
        return;

    uint2 pixel = hand.areaCorner + thread;
    if (pixel.x >= hand.gapStart && pixel.x < hand.gapEnd)
    {
        handPicture[pixel] = 0;
        if (glowShare() > 0)
            handLight[pixel] = 0;
        return;
    }

    EyeLight eye = eyeLight[0];
    float exposure = frame.exposure;
    if (hand.eyeAdaptation > 0)
        exposure *= exp2(adaptation[0]);

    RayQuery<RAY_FLAG_NONE> query;
    float4 shown = 0;
    float3 light = 0;
    for (uint i = 0; i < SAMPLES; i++)
    {
        float3 sampleLight;
        float3 direction = displayRay(pixel + 0.5 + SAMPLE_OFFSETS[i]);
        shown += shownAlong<translucent>(query, direction, eye, exposure, sampleLight);
        light += sampleLight;
    }
    shown /= SAMPLES;
    if (glowShare() > 0)
        handLight[pixel] = float4(storableLight(light / SAMPLES), 1);
    if (shown.a < MIN_ALPHA)
    {
        handPicture[pixel] = 0;
        return;
    }

    float3 color = shown.rgb / shown.a;
    if (hand.vignette != 0)
        color = vignetted(color, (pixel + 0.5) / hand.displaySize - 0.5);
    handPicture[pixel] = float4((color + dither(pixel, frame.frameIndex)) * shown.a, shown.a);
}
