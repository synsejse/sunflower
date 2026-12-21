// Constants and curves that shaders use all over.
module math;

public static const float PI = 3.14159265;
public static const float TWO_PI = 2 * PI;

// A sample coincident with its receiver or two opposite directions have no direction of their own.
public float3 directionOrZero(float3 offset)
{
    static const float MIN_LENGTH_SQUARED = 1e-12;
    float squared = dot(offset, offset);
    return squared > MIN_LENGTH_SQUARED ? offset * rsqrt(squared) : 0;
}

public T pow2<T : IArithmetic>(T x)
{
    return x * x;
}

public T pow4<T : IArithmetic>(T x)
{
    return pow2(pow2(x));
}

public T pow8<T : IArithmetic>(T x)
{
    return pow2(pow4(x));
}

// Close to pow(x, 1.5) from 0 to 1.
public T fastPow1_5<T : IArithmetic>(T x)
{
    return x - x * pow2(T(1) - x);
}

// From 0 to 1, steep at first. Higher powers are steeper.
public float easeOut(float x, float power)
{
    return 1 - pow(saturate(1 - x), power);
}

// The same for what lies between 0 and 1 already.
public T easeOut2<T : IArithmetic>(T x)
{
    return x * (T(2) - x);
}

public float easeOut4(float x)
{
    return 1 - pow4(1 - x);
}

// smoothstep from 0 to 1 without its clamping.
public float smooth(float x)
{
    return x * x * (3 - 2 * x);
}
