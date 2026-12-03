#version 460
#extension GL_GOOGLE_include_directive : require
#extension GL_EXT_nonuniform_qualifier : require
#include "terrain_common.glsl"

layout(push_constant) uniform Push { Frame frame; uint atlas; uint rgss; vec4 fogColor; vec4 fogRange; vec2 texel; } pc;
layout(set = 0, binding = 0) uniform sampler2D textures[];

layout(location = 0) out float sphericalDistance;
layout(location = 1) out float cylindricalDistance;
layout(location = 2) out vec4 vertexColor;
layout(location = 3) out vec2 texCoord;
layout(location = 4) out flat float visibility;

void main() {
    Frame f = pc.frame;
    uint at = uint(gl_VertexIndex) * 5u;
    uint w0 = f.vertices.w[at], w1 = f.vertices.w[at + 1u], w2 = f.vertices.w[at + 2u], w3 = f.vertices.w[at + 3u], w4 = f.vertices.w[at + 4u];
    Section s = f.sections.s[gl_InstanceIndex];

    vec3 local = vec3(w0 & 0xFFFFu, w0 >> 16, w1 & 0xFFFFu) / 2048.0 - 8.0;
    vec3 pos = local + vec3(s.origin - f.globals.CameraBlockPos) + f.globals.CameraOffset;
    gl_Position = f.projection.ProjMat * f.modelView * vec4(pos, 1.0);
    gl_Position.z = (gl_Position.z + gl_Position.w) * 0.5;

    sphericalDistance = length(pos);
    cylindricalDistance = max(length(pos.xz), abs(pos.y));
    vec2 light = vec2(w4 & 0xFFu, (w4 >> 8) & 0xFFu);
    vec2 lightUv = clamp(light / 256.0 + 0.5 / 16.0, vec2(0.5 / 16.0), vec2(15.5 / 16.0));
    vertexColor = unpackUnorm4x8(w3) * textureLod(textures[f.lightmap], lightUv, 0.0);
    texCoord = vec2(w2 & 0xFFFFu, w2 >> 16) / 65536.0;
    visibility = s.fadeDuration <= 0.0 ? 1.0 : clamp(float(f.nowMs - s.fadeStart) / s.fadeDuration, 0.0, 1.0);
}
