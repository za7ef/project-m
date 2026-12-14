// Copyright © 2026 za7ef
// 2.10.6: animated chat background ("aurora" curtains), used through SwiftUI's ShaderLibrary (colorEffect).
#include <metal_stdlib>
#include <SwiftUI/SwiftUI_Metal.h>
using namespace metal;

static float hash21(float2 p) { p = fract(p * float2(123.34, 456.21)); p += dot(p, p + 45.32); return fract(p.x * p.y); }
static float noise(float2 p) {
    float2 i = floor(p), f = fract(p); float2 u = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash21(i), hash21(i + float2(1, 0)), u.x), mix(hash21(i + float2(0, 1)), hash21(i + float2(1, 1)), u.x), u.y);
}

// t = flow phase, lift = vertical push (keyboard), base/c1/c2 = palette
[[ stitchable ]] half4 pmAurora(float2 pos, half4 color, float2 size, float t, float lift, half4 base, half4 c1, half4 c2) {
    float2 uv = pos / size;
    float y = uv.y + lift;
    float3 col = float3(base.rgb);
    for (int i = 0; i < 3; i++) {
        float fi = float(i);
        // swaying curtain: x bent by slow noise along y and time
        float x = uv.x + 0.18 * (noise(float2(y * 2.2 + fi * 3.1, t * 0.35 + fi)) - 0.5) + 0.06 * sin(t * 0.4 + fi * 2.0);
        float center = 0.25 + 0.27 * fi + 0.08 * sin(t * 0.21 + fi * 1.7);
        float band = exp(-pow((x - center) * (5.5 + fi), 2.0));
        // vertical rays inside the band
        float rays = 0.55 + 0.45 * noise(float2(x * 38.0 + fi * 11.0, t * 0.6));
        // brightest in the upper middle, fading at the top and bottom
        float v = smoothstep(-0.05, 0.35, y) * (1.0 - smoothstep(0.55, 1.05, y));
        float3 tint = mix(float3(c1.rgb), float3(c2.rgb), 0.5 + 0.5 * sin(fi * 2.3 + y * 2.0 + t * 0.15));
        col += tint * band * rays * v * (0.75 - 0.15 * fi);
    }
    col += float3(c1.rgb) * 0.08 * (1.0 - uv.y);   // faint glow from above
    return half4(half3(min(col, 1.0)), 1.0);
}
