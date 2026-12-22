// The way of a camera ray through water, glass and the like to the surface of the G-buffer.
module view_path;
import common.frame;
import common.gbuffer_surface;
import geometry.ray_traversal;
import geometry.terrain;
import geometry.texture_filter;
import translucency.translucent_rays;

// Below the ground there is no foam.
static const float NO_GROUND = -1e6;

// The way from the camera to the opaque surface, which waves may bend once.
public struct ViewPath
{
    public float3 direction;
    // From `turnDistance` on.
    public float3 bentDirection;
    // 0 for a straight path.
    public float turnDistance;
    // MAX_DISTANCE in the sky.
    public float distance;
    // Relative to the camera.
    public float groundHeight;

    public float3 directionAt(float position)
    {
        return turnDistance > 0 && position > turnDistance + TURN_BIAS * 0.5 ? bentDirection : direction;
    }
};

public ViewPath viewPathOf(uint2 pixel)
{
    bool sky = isSky(albedoImage[pixel].a);
    float4 refraction = refractionAt(pixel, sky);
    float3 position = loadVisibleSurface(pixel).position;

    ViewPath path;
    path.direction = cameraRay(pixel);
    path.turnDistance = refraction.a;
    path.groundHeight = sky ? NO_GROUND : position.y;
    float3 rest = position - (frame.eye + path.direction * refraction.a);
    path.bentDirection = normalize(sky ? path.direction + refraction.xyz : rest);
    path.distance = sky ? MAX_DISTANCE : refraction.a + length(rest);
    return path;
}

public LayerStack layersAlong(inout RayQuery<RAY_FLAG_NONE> query, ViewPath path, RayFootprint footprint,
                             float4 firstLayer)
{
    LayerStack layers;
    if (firstLayer.a < 0)
    {
        layers.hits[0] = waterHit(firstLayer, path.turnDistance);
        layers.count = 1;
        return layers;
    }
    layers.count = 0;
    if (path.turnDistance <= 0)
    {
        traceLayers(query, frame.eye, path.direction, footprint, 0, path.distance, 0, layers);
        return layers;
    }

    traceLayers(query, frame.eye, path.direction, footprint, 0, path.turnDistance + TURN_BIAS * 0.5, 0, layers);
    traceLayers(query, frame.eye + path.direction * path.turnDistance, path.bentDirection, footprint,
        TURN_BIAS, path.distance - path.turnDistance, path.turnDistance, layers);
    return layers;
}

// Where both translucency passes see a layer. A water hit from the camera pass gets its position back from its
// distance, so that the phase of the waves and the cache cell that translucent_light_pass.slang lights don't depend on
// the rounding of the cached weights, and translucency_pass.slang reads the cell that was lit.
public Surface layerSurface(SceneHit hit, float3 direction, float4 firstLayer)
{
    Surface surface = hit.surface(direction);
    if (firstLayer.a < 0)
        surface.position = frame.eye + direction * hit.distance;
    return surface;
}
