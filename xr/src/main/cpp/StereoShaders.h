#pragma once

namespace vplus {
constexpr auto fullscreen = R"(#version 300 es
out vec2 uv;
void main() {
    vec2 p = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
    gl_Position = vec4(p*2.0-1.0, 0., 1.);
    uv = p;
})";

// Row zero of glReadPixels must be the top row of the model input.
constexpr auto thumbnail = R"(#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
uniform samplerExternalOES video;
uniform mat4 transform;
in vec2 uv;
out vec4 color;
void main() {
    vec2 pos = (transform * vec4(uv.x,1.-uv.y,0.,1.)).xy;
    color = vec4(texture(video,pos).rgb,1.);
})";

// One packed draw. Inverse depth > 0.5 should shift right in the left eye.
// One refinement of the inverse warp reduces stretching at depth edges.
constexpr auto warp = R"(#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
uniform samplerExternalOES video;
uniform highp sampler2D distances;
uniform mat4 transform;
uniform float amount;
in vec2 uv;
out vec4 color;
vec3 source(vec2 p) {
    return texture(video,(transform * vec4(p,0.,1.)).xy).rgb;
}
void main() {
    vec2 p = vec2(fract(2.*uv.x),uv.y);
    float edge = smoothstep(0.,.045,min(p.x,1.-p.x));
    float shift = (uv.x < .5 ? -1. : 1.) * amount * edge;
    vec2 q = vec2(p.x,1.-p.y);
    float d = texture(distances,q).r;
    vec2 refine = texture(distances,q+vec2((d-.5)*shift,0.)).rg;
    float stable = 1.-smoothstep(.08,.45,abs(d-refine.r));
    float offset = (mix(d,refine.r,.6)-.5)*shift*stable;
    vec3 v = source(p+vec2(offset,0.));
    // Reject stale correspondence on cuts, HUD changes and fast pans.
    float error = abs(dot(v,vec3(.2126,.7152,.0722))-refine.g);
    if (error > .16) v = mix(v,source(p),smoothstep(.16,.35,error));
    vec3 linearRGB = mix(v/12.92,pow((v+.055)/1.055,vec3(2.4)),greaterThan(v,vec3(.04045)));
    color = vec4(linearRGB,1.);
})";
}
