// The light on what the camera sees, as the denoisers have smoothed it and composite_pass.slang shows it.
module shown_light;
import common.frame;
import common.visible_surface;
import foliage.foliage;
import lighting.indirect.light_path;
import lighting.sun.sun_visibility;

// Diffuse light as the denoiser returns it, or as the rays have found it if a debug view shows that. RELAX returns
// light with a direction as brightness and two color differences.
public float3 shownDiffuseLight(float3 light)
{
    // DebugView.showsNoisyLight
    bool isNoisy = frame.debugView == DebugView::NoisySunShadow || frame.debugView == DebugView::NoisyDiffuse
        || frame.debugView == DebugView::NoisySpecular;
    return frame.has(Feature::SmoothRelief) && !isNoisy ? fromYCoCg(light) : light;
}

float3 fromYCoCg(float3 light)
{
    float even = light.x - light.z;
    return max(float3(even + light.y, light.x + light.z, even - light.y), 0);
}

// All light over pi that a surface can reflect evenly. `diffuse` and `sunShadow` are its texels of Target.DIFFUSE and
// Target.SUN_SHADOW, from the denoisers if there are any.
public float3 shownLight(VisibleSurface surface, float4 diffuse, float4 sunShadow)
{
    float3 light = unsampledLight(surface.position, surface.normal, surface.skyLight, surface.blockLight);
    light += sunlightOn(surface.foliage, surface.normal, surface.geometricNormal)
        * surface.shareFrom(frame.lightDirection) * shownSunVisibility(sunShadow);
    if (frame.has(Feature::DiffuseGi | Feature::EmissiveLights))
        light += shownDiffuseLight(diffuse.rgb);
    return light;
}
