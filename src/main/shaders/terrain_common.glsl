#extension GL_EXT_buffer_reference : require
#extension GL_EXT_scalar_block_layout : require

struct Section {
    ivec3 origin;
    uint flags;
    vec3 boundsMin;
    uint fadeStart;
    vec3 boundsMax;
    float fadeDuration;
    uint firstVertex;
    uint quads[14];
    uint translucentQuads;
    uint translucentFirstIndex;
    uint tripwireQuads;
    uint pad0;
    uint pad1;
};

layout(buffer_reference, scalar, buffer_reference_align = 16) readonly buffer Sections { Section s[]; };
layout(buffer_reference, scalar, buffer_reference_align = 4) readonly buffer Words { uint w[]; };

layout(buffer_reference, std140, buffer_reference_align = 16) readonly buffer Projection { mat4 ProjMat; };
layout(buffer_reference, std140, buffer_reference_align = 16) readonly buffer Globals {
    ivec3 CameraBlockPos;
    vec3 CameraOffset;
    vec2 ScreenSize;
    float GlintAlpha;
    float GameTime;
    int MenuBlurRadius;
    int UseRgss;
};
layout(buffer_reference, std140, buffer_reference_align = 16) readonly buffer Fog {
    vec4 FogColor;
    float FogEnvironmentalStart;
    float FogEnvironmentalEnd;
    float FogRenderDistanceStart;
    float FogRenderDistanceEnd;
    float FogSkyEnd;
    float FogCloudsEnd;
};

layout(buffer_reference, scalar, buffer_reference_align = 16) readonly buffer Frame {
    mat4 modelView;
    Sections sections;
    Words vertices;
    Projection projection;
    Globals globals;
    Fog fog;
    uint atlas;
    uint lightmap;
    ivec2 atlasSize;
    uint nowMs;
    uint sectionCount;
    uint cutFaces;
    uint occlusion;
    vec2 depthSize;
    uint pyramidLevels;
    uint translucentCount;
};
