#extension GL_GOOGLE_include_directive : require

// Single-pass edge-directed spatial upscaler inspired by Qualcomm Snapdragon GSR v1
// (UseGreenAsLuma mode, FP32/mediump for Vulkan 1.1 compatibility, no alpha-luma dependency).

layout(local_size_x = 8, local_size_y = 8, local_size_z = 1) in;

layout(set = 0, binding = 0) uniform sampler2D uSrc;
layout(set = 0, binding = 1, SGSR_OUTPUT_FORMAT) uniform writeonly image2D uDst;

layout(push_constant) uniform SgsrConstants {
    vec4 ViewportInfo;  // xy = 1.0 / srcSize, zw = srcSize
    uvec2 DstSize;      // dstWidth, dstHeight
    float EdgeThreshold;
    float EdgeSharpness;
} pc;

float fastLanczos2(float x) {
    float wa = x - 4.0;
    float wb = x * wa - wa;
    wa *= wa;
    return wb * wa;
}

vec2 edgeDirection(vec4 left, vec4 right) {
    float rxLz = right.x - left.z;
    float rwLy = right.w - left.y;
    vec2 dir = vec2(rxLz + rwLy, rwLy - rxLz);
    return dir * inversesqrt(dot(dir, dir) + 3.075740e-05);
}

vec2 weightY(float dx, float dy, float c, vec3 data) {
    float stdDev = data.x;
    vec2 dir = data.yz;
    float edgeDis = (dx * dir.y) + (dy * dir.x);
    float x = (dx * dx + dy * dy) + (edgeDis * edgeDis) * (clamp(c * c * stdDev, 0.0, 1.0) * 0.7 - 1.0);
    float w = fastLanczos2(x);
    return vec2(w, w * c);
}

vec3 finishSgsrColor(vec3 c) {
#if SGSR_CLAMP_OUTPUT
    return clamp(c, vec3(0.0), vec3(1.0));
#else
    return max(c, vec3(0.0));
#endif
}

void main() {
    uvec2 pos = gl_GlobalInvocationID.xy;
    if (pos.x >= pc.DstSize.x || pos.y >= pc.DstSize.y) {
        return;
    }

    vec2 uv = (vec2(pos) + 0.5) / vec2(pc.DstSize);
    vec3 color = texture(uSrc, uv).rgb;

    vec2 imgCoord = uv * pc.ViewportInfo.zw + vec2(-0.5, 0.5);
    vec2 imgCoordPixel = floor(imgCoord);
    vec2 coord = imgCoordPixel * pc.ViewportInfo.xy;
    vec2 pl = imgCoord - imgCoordPixel;

    // Gather Green channel as luma (safe for RGBA8 with alpha=1.0 and RGB10A2 with 2-bit alpha).
    vec4 left = textureGather(uSrc, coord, 1);

    float edgeVote = abs(left.z - left.y) + abs(color.g - left.y) + abs(color.g - left.z);
    if (edgeVote > pc.EdgeThreshold) {
        coord.x += pc.ViewportInfo.x;
        vec4 right = textureGather(uSrc, coord + vec2(pc.ViewportInfo.x, 0.0), 1);
        vec4 upDown;
        upDown.xy = textureGather(uSrc, coord + vec2(0.0, -pc.ViewportInfo.y), 1).wz;
        upDown.zw = textureGather(uSrc, coord + vec2(0.0, pc.ViewportInfo.y), 1).yx;

        float mean = (left.y + left.z + right.x + right.w) * 0.25;
        left -= vec4(mean);
        right -= vec4(mean);
        upDown -= vec4(mean);

        float sum = (((((abs(left.x) + abs(left.y)) + abs(left.z)) + abs(left.w)) +
                      (((abs(right.x) + abs(right.y)) + abs(right.z)) + abs(right.w))) +
                     (((abs(upDown.x) + abs(upDown.y)) + abs(upDown.z)) + abs(upDown.w)));
        float sumMean = 1.014185e+01 / max(sum, 1.0e-5);
        float stdDev = sumMean * sumMean;
        vec3 data = vec3(stdDev, edgeDirection(left, right));

        vec2 aWY = weightY(pl.x, pl.y + 1.0, upDown.x, data);
        aWY += weightY(pl.x - 1.0, pl.y + 1.0, upDown.y, data);
        aWY += weightY(pl.x - 1.0, pl.y - 2.0, upDown.z, data);
        aWY += weightY(pl.x, pl.y - 2.0, upDown.w, data);
        aWY += weightY(pl.x + 1.0, pl.y - 1.0, left.x, data);
        aWY += weightY(pl.x, pl.y - 1.0, left.y, data);
        aWY += weightY(pl.x, pl.y, left.z, data);
        aWY += weightY(pl.x + 1.0, pl.y, left.w, data);
        aWY += weightY(pl.x - 1.0, pl.y - 1.0, right.x, data);
        aWY += weightY(pl.x - 2.0, pl.y - 1.0, right.y, data);
        aWY += weightY(pl.x - 2.0, pl.y, right.z, data);
        aWY += weightY(pl.x - 1.0, pl.y, right.w, data);

        float colorLuma = color.g - mean;
        float finalY = (abs(aWY.x) > 1.0e-5) ? (aWY.y / aWY.x) : colorLuma;
        float maxY = max(max(left.y, left.z), max(right.x, right.w));
        float minY = min(min(left.y, left.z), min(right.x, right.w));
        float deltaY = clamp(pc.EdgeSharpness * finalY, minY, maxY) - colorLuma;
        deltaY = clamp(deltaY, -23.0 / 255.0, 23.0 / 255.0);

        // Apply luma delta uniformly to RGB while clamping to valid range.
        color += vec3(deltaY);
    }

    imageStore(uDst, ivec2(pos), vec4(finishSgsrColor(color), 1.0));
}
