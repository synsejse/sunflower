// Follows the light at the camera from frame to frame, once all the rays in hand_light_pass.slang have returned.
import hand.eye_light;
import hand.hand_settings;

[[vk::binding(1, 1)]] RWStructuredBuffer<EyeLight> eyeLight;

// Walking into a shadow takes about this long.
static const float FOLLOW_SECONDS = 0.15;

[shader("compute")]
[numthreads(1, 1, 1)]
void main()
{
    EyeLight sum = eyeLight[1];
    for (uint i = 2; i <= LIGHT_GROUPS; i++)
        sum.add(eyeLight[i]);

    if (hand.secondsPassed < 0)
        eyeLight[0] = sum;
    else
        eyeLight[0] = eyeLight[0].towards(sum, 1 - exp(-hand.secondsPassed / FOLLOW_SECONDS));
}
