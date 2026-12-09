#version 150

uniform vec4 ColorModulator;

in vec3 vViewPos;
in vec3 vViewNormal;
flat in vec3 vViewAxis;
in vec4 vColor;
in vec2 vUV;
flat in ivec2 vMode;

out vec4 fragColor;

void main() {
    vec3 rgb;

    if (vMode.x == 0) {
        // Mode 0: Smooth hollow frustum shell with per-pixel Fresnel silhouette feathering (ZERO fog)
        float nLen = length(vViewNormal);
        float vLen = length(vViewPos);
        vec3 N = nLen > 1e-5 ? (vViewNormal / nLen) : vec3(0.0, 0.0, 1.0);
        vec3 V = vLen > 1e-5 ? (-vViewPos / vLen) : vec3(0.0, 0.0, 1.0);
        vec3 D = vViewAxis;
        float sinTheta = length(V - D * dot(V, D));
        float ndv = clamp(abs(dot(N, V)) / max(sinTheta, 0.28), 0.0, 1.0);
        float edge = ndv > 0.0 ? pow(ndv, 1.85) : 0.0;
        float camFade = smoothstep(0.20, 0.85, vLen);

        float t = clamp(vUV.y, 0.0, 1.0);
        // Unpack segment boundary modes from vMode.y bitmask:
        // startMode (bits 0..1): 0 = lens (soft nearFade + nearScatter), 1 = mirror, 2 = glass splice (seamless 1.0)
        // endMode   (bits 2..3): 0 = open air (cubic fade to 0 by 0.88), 1 = solid wall (smoothstep feather), 2 = glass splice
        int startMode = vMode.y & 3;
        int endMode = (vMode.y >> 2) & 3;

        float nearFade;
        float nearScatter;
        if (startMode == 0) {
            nearFade = smoothstep(0.0, 0.045, t);
            nearScatter = 1.0 + 0.35 * exp(-t * 6.5);
        } else if (startMode == 1) {
            nearFade = smoothstep(0.0, 0.025, t);
            nearScatter = 1.0;
        } else {
            // Glass continuation: zero dark seam and zero hotspot at the glass surface
            nearFade = 1.0;
            nearScatter = 1.0;
        }

        float axial;
        if (endMode == 0) {
            // Open-air beam: smooth zero-slope cubic ease-out reaching exact 0.0 by t = 0.88
            float u = clamp(t / 0.88, 0.0, 1.0);
            float inv = 1.0 - u;
            axial = nearFade * inv * inv * inv;
        } else if (endMode == 1) {
            // Obstacle-clipped beam: bright along shaft, then smoothstep end-feather to exact 0.0
            // across the final 16% so exposed clipped tips against dark sky never draw concentric arcs
            float endSoft = smoothstep(1.0, 0.84, t);
            axial = nearFade * (1.0 - 0.35 * t) * endSoft;
        } else {
            // Stained-glass splice: continuous luminous transmission right into the glass face
            axial = nearFade * (1.0 - 0.12 * t);
        }
        axial *= nearScatter;

        rgb = vColor.rgb * ColorModulator.rgb * (edge * axial * camFade * vColor.a * ColorModulator.a);
    } else {
        // Mode 1: Analytical radial Gaussian axial disc (softer profile for seamless disc overlap, ZERO fog)
        vec2 p = vUV * 2.0 - 1.0;
        float r2 = dot(p, p);
        if (r2 >= 1.0) {
            discard;
        }
        float radial = exp(-3.8 * r2) * smoothstep(1.0, 0.58, r2);
        rgb = vColor.rgb * ColorModulator.rgb * (radial * vColor.a * ColorModulator.a);
    }

    float lum = max(rgb.r, max(rgb.g, rgb.b));
    if (lum < 0.0005) {
        discard;
    }

    // Interleaved Gradient Noise (IGN) dithering eliminates 8-bit grey banding against black starry night sky
    float ign = fract(52.9829189 * fract(0.06711056 * gl_FragCoord.x + 0.00583715 * gl_FragCoord.y));
    float ditherMask = smoothstep(0.0005, 0.005, lum);
    vec3 finalRgb = max(vec3(0.0), rgb + ((ign - 0.5) / 255.0) * ditherMask);

    fragColor = vec4(finalRgb, 1.0);
}
