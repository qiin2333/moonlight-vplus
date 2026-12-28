#pragma once
namespace vplus {
// One row per edge in bottom, top, left, right order. Work entirely in GPU memory.
constexpr auto collectLight = R"(#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
uniform samplerExternalOES video;
uniform mat4 transform;
uniform vec2 crop;
in vec2 uv;
out vec4 color;
void main(){
    int row=int(gl_FragCoord.y);
    vec3 total=vec3(0.);
    for(int i=0;i<6;i++){
        for(int j=0;j<4;j++){
            float u=uv.x+(float(i)-2.5)/72.;
            float v=.018+float(j)*.027;
            if(row==1 || row==3) v=1.-v;
            vec2 p=row<2 ? vec2(u,v) : vec2(v,u);
            p.x=crop.x+p.x*crop.y;
            vec2 pos=(transform*vec4(p,0.,1.)).xy;
            total+=texture(video,pos).rgb;
        }
    }
    color=vec4(total/24.,1.);
})";

constexpr auto spreadLight = R"(#version 300 es
precision highp float;
uniform sampler2D palette;
uniform vec2 border;
uniform float intensity;
in vec2 uv;
out vec4 color;
vec3 edge(float x,float row){
    vec2 p=vec2(x,row);
    vec2 stepX=vec2(.10,0.);
    return texture(palette,p).rgb*.5+
           (texture(palette,p-stepX).rgb+texture(palette,p+stepX).rgb)*.25;
}
void main(){
    vec2 p=(uv-border)/(1.-2.*border);
    vec2 delta=(abs(uv-.5)-(.5-border))/border;
    float distanceFromScreen=length(max(delta,vec2(0.)));
    float fade=1.-smoothstep(0.,1.,distanceFromScreen);
    vec3 horizontal=edge(p.x,p.y<.5?.125:.375);
    vec3 vertical=edge(p.y,p.x<.5?.625:.875);
    vec3 tint=mix(horizontal,vertical,smoothstep(-.45,.45,delta.x-delta.y));
    float light=fade*fade*intensity;
    // Premultiplied light. Black frames leave the static scene untouched.
    color=vec4(tint*tint*.48*light, max(tint.r,max(tint.g,tint.b))*.48*light);
})";
}
