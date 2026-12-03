#version 460
#extension GL_GOOGLE_include_directive : require
#extension GL_EXT_nonuniform_qualifier : require
#include "terrain_common.glsl"

layout(constant_id = 0) const float ALPHA_CUTOUT = 0.0;

layout(push_constant) uniform Push { Frame frame; uint atlas; uint rgss; vec4 fogColor; vec4 fogRange; vec2 texel; } pc;
layout(set = 0, binding = 0) uniform sampler2D textures[];

layout(location = 0) in float sphericalDistance;
layout(location = 1) in float cylindricalDistance;
layout(location = 2) in vec4 vertexColor;
layout(location = 3) in vec2 texCoord;
layout(location = 4) in flat float visibility;
layout(location = 0) out vec4 fragColor;

vec4 nearest(uint tex, vec2 uv, vec2 px, vec2 du, vec2 dv, vec2 screen) {
    vec2 t = uv / px;
    vec2 center = round(t) - 0.5;
    vec2 off = t - center;
    off = clamp((off - 0.5) * px / screen + 0.5, 0.0, 1.0);
    return textureGrad(textures[tex], (center + off) * px, du, dv);
}

vec4 rgss(uint tex, vec2 uv, vec2 px, vec2 du, vec2 dv, vec2 screen) {
    float minPx = min(px.x, px.y);
    float blend = smoothstep(minPx, minPx * 2.0, max(screen.x, screen.y));
    if (blend <= 0.0) return nearest(tex, uv, px, du, dv, screen);
    float a = length(du), b = length(dv);
    float derivative = sqrt(min(a, b) * max(a, b));
    float lod = max(0.0, log2(derivative / minPx));
    float lo = floor(lod), hi = lo + 1.0;
    const vec2 offsets[4] = vec2[](vec2(0.125, 0.375), vec2(-0.125, -0.375), vec2(0.375, -0.125), vec2(-0.375, 0.125));
    vec4 cl = vec4(0.0), ch = vec4(0.0);
    for (int i = 0; i < 4; ++i) {
        vec2 p = uv + offsets[i] * px;
        cl += textureLod(textures[tex], p, lo);
        ch += textureLod(textures[tex], p, hi);
    }
    vec4 super = mix(cl * 0.25, ch * 0.25, fract(lod));
    return blend >= 1.0 ? super : mix(nearest(tex, uv, px, du, dv, screen), super, blend);
}

float ramp(float d, float start, float end) {
    return d <= start ? 0.0 : d >= end ? 1.0 : (d - start) / (end - start);
}

void main() {
    vec2 px = pc.texel;
    vec2 du = dFdx(texCoord), dv = dFdy(texCoord);
    vec2 screen = sqrt(du * du + dv * dv);
    vec4 c = (pc.rgss == 1u ? rgss(pc.atlas, texCoord, px, du, dv, screen) : nearest(pc.atlas, texCoord, px, du, dv, screen)) * vertexColor;
    c = mix(pc.fogColor * vec4(1.0, 1.0, 1.0, c.a), c, visibility);
    if (ALPHA_CUTOUT > 0.0 && c.a < ALPHA_CUTOUT) discard;
    float amount = max(ramp(sphericalDistance, pc.fogRange.x, pc.fogRange.y), ramp(cylindricalDistance, pc.fogRange.z, pc.fogRange.w));
    fragColor = vec4(mix(c.rgb, pc.fogColor.rgb, amount * pc.fogColor.a), c.a);
}
