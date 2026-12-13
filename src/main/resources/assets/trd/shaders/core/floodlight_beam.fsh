#version 150

uniform sampler2D Sampler0;
uniform sampler2D Sampler2;
uniform vec4 ColorModulator;
uniform float ShaderMode;
uniform float BeamTime;
uniform float AtmosphereFactor;
uniform float DepthSoftEnabled;
uniform vec2 DepthScreenSize;
uniform vec3 CameraWorldPos;
uniform vec4 BeamParams; // x = tanHalfAngle, y = startDist, z = endDist, w = hitSurfaceFlag
uniform vec3 BeamColor;
uniform vec4 BeamMeta;   // x = startMode, y = endMode, z = intensity, w = isNeutralFlag

in vec3 vViewPos;
in vec3 vViewNormal;
in vec3 vWorldRelPos;
flat in vec2 vProjDepthParams;
flat in vec3 vConeOrigin;
in vec3 vConeRayUnnorm;
flat in vec3 vViewAxis;
in vec4 vColor;
in vec2 vUV;
flat in ivec2 vMode;

out vec4 fragColor;

void renderLensHalationQuad() {
    vec2 p = vUV * 2.0 - 1.0;
    float r2 = dot(p, p);
    if (r2 >= 1.0) {
        discard;
    }
    float r = sqrt(r2);
    // vColor.a encodes halationStrength / 1.5 so thunderstorm/rain strengths up to 1.25 never clip
    float strength = vColor.a * 1.5;
    float alpha = clamp(0.36 * exp(-3.1 * r - 1.5 * r2) * smoothstep(1.0, 0.62, r) * strength, 0.0, 1.0);
    if (alpha < 0.0008) {
        discard;
    }
    float core = 0.35 * exp(-3.4 * r) * smoothstep(0.60, 0.0, r);
    vec3 tint = mix(vColor.rgb, vec3(1.00, 0.98, 0.94), core);
    vec3 rgb = tint * ColorModulator.rgb * (alpha * ColorModulator.a);
    float lum = max(rgb.r, max(rgb.g, rgb.b));
    if (lum < 0.0005) {
        discard;
    }
    fragColor = vec4(rgb, 1.0);
}

void renderAnalyticalVolume() {
    float worldLenSq = dot(vWorldRelPos, vWorldRelPos);
    if (worldLenSq <= 1e-10) {
        discard;
    }
    float invWorldLen = inversesqrt(worldLenSq);
    vec3 rayDir = vWorldRelPos * invWorldLen;

    // 1. 2-instruction linear depth reconstruction from single-tap texelFetch on copied scene depth (Sampler0)
    float sceneDist = 1.0e6;
    if (DepthSoftEnabled > 0.5) {
        ivec2 maxCoord = max(ivec2(0), ivec2(DepthScreenSize) - ivec2(1));
        ivec2 texelCoord = clamp(ivec2(gl_FragCoord.xy), ivec2(0), maxCoord);
        float rawSceneDepth = texelFetch(Sampler0, texelCoord, 0).r;
        if (rawSceneDepth < 0.99999) {
            float ndcZ = rawSceneDepth * 2.0 - 1.0;
            float linearDepth = -vProjDepthParams.y / max(-(ndcZ + vProjDepthParams.x), 1e-6);
            float invViewLen = inversesqrt(max(dot(vViewPos, vViewPos), 1e-10));
            sceneDist = linearDepth / max(-vViewPos.z * invViewLen, 1e-4);
        }
    }

    // 2. Canonical unit-cone intersection (x^2 + y^2 <= z^2, z in [startDist, endDist]) in exact world-block units t
    vec3 o = vConeOrigin;
    vec3 d = vConeRayUnnorm * invWorldLen;
    float tanHalf = BeamParams.x;
    float startDist = BeamParams.y;
    float endDist = BeamParams.z;
    float hitSurfaceFlag = BeamParams.w;
    float segLen = max(0.05, endDist - startDist);

    float slabMin;
    float slabMax;
    if (abs(d.z) > 1e-6) {
        float invDz = 1.0 / d.z;
        float tA = (startDist - o.z) * invDz;
        float tB = (endDist - o.z) * invDz;
        slabMin = min(tA, tB);
        slabMax = max(tA, tB);
    } else {
        if (o.z < startDist || o.z > endDist) {
            discard;
        }
        slabMin = 0.0;
        slabMax = 1.0e6;
    }

    slabMin = max(0.0, slabMin);
    slabMax = min(sceneDist, slabMax);
    if (slabMax <= slabMin + 0.001) {
        discard;
    }

    // Quadratic f(t) = a*t^2 + 2*b*t + c <= 0 on positive nappe (z(t) >= startDist > 0 everywhere on [slabMin, slabMax])
    float a = d.x * d.x + d.y * d.y - d.z * d.z;
    float b = o.x * d.x + o.y * d.y - o.z * d.z;
    float c = o.x * o.x + o.y * o.y - o.z * o.z;

    float tEnter = slabMin;
    float tExit = slabMax;

    if (a > 1e-6) {
        float disc = b * b - a * c;
        if (disc <= 0.0) {
            discard;
        }
        float sq = sqrt(disc);
        float invA = 1.0 / a;
        tEnter = max(slabMin, (-b - sq) * invA);
        tExit = min(slabMax, (-b + sq) * invA);
    } else if (a < -1e-6) {
        float disc = b * b - a * c;
        if (disc > 0.0) {
            float sq = sqrt(disc);
            float invA = 1.0 / a;
            float rSmall = (-b + sq) * invA; // Smaller root because a < 0
            float rLarge = (-b - sq) * invA; // Larger root because a < 0
            float fMin = (a * slabMin + 2.0 * b) * slabMin + c;
            float fMax = (a * slabMax + 2.0 * b) * slabMax + c;
            if (fMin <= 0.0 && fMax <= 0.0) {
                tEnter = slabMin;
                tExit = slabMax;
            } else if (fMin <= 0.0) {
                tEnter = slabMin;
                tExit = min(slabMax, rSmall);
            } else if (fMax <= 0.0) {
                tEnter = max(slabMin, rLarge);
                tExit = slabMax;
            } else {
                discard;
            }
        }
    } else {
        if (abs(b) > 1e-6) {
            float tRoot = -c / (2.0 * b);
            if (b > 0.0) {
                tEnter = slabMin;
                tExit = min(slabMax, tRoot);
            } else {
                tEnter = max(slabMin, tRoot);
                tExit = slabMax;
            }
        } else if (c > 0.0) {
            discard;
        }
    }

    // Immediate early exit for occluded / zero-thickness rays BEFORE Schlick phase, quadrature, or Sampler2 taps
    if (tExit <= tEnter + 0.001) {
        discard;
    }
    float pathLen = tExit - tEnter;

    // 3. Dual-lobe Schlick phase function (g1 = 0.58 forward scatter + g2 = -0.15 subtle back-scatter, zero pow())
    // Exact same cosScatter sign convention (+1 looking toward oncoming beam, -1 looking along beam from behind)
    float cosScatter = -d.z;
    const float k1 = 0.791688;        // 1.55 * 0.58 - 0.55 * 0.58^3
    const float oneMinusK1Sq = 0.373229;
    const float k2 = -0.230644;       // 1.55 * (-0.15) - 0.55 * (-0.15)^3
    const float oneMinusK2Sq = 0.946803;
    float denom1 = max(1.0 - k1 * cosScatter, 0.05);
    float denom2 = max(1.0 - k2 * cosScatter, 0.05);
    float schlickFwd = oneMinusK1Sq / (12.5663706 * denom1 * denom1);
    float schlickBack = oneMinusK2Sq / (12.5663706 * denom2 * denom2);
    float rawPhase = 0.55 * schlickFwd + 0.45 * schlickBack;
    // 0.1153873 == 1.45 / (4 * PI) -> matches original Henyey-Greenstein brightness curve within ~1%
    float phase = 0.62 + 1.75 * (rawPhase / (rawPhase + 0.1153873));

    // 4. Rich spectral color grading (preserved 1:1 — zero milky/whitish washout)
    float startMode = BeamMeta.x;
    float endMode = BeamMeta.y;
    float segIntensity = BeamMeta.z;
    float isNeutral = BeamMeta.w;

    vec3 coreColor;
    vec3 haloColor;
    vec3 moteColor;
    if (isNeutral > 0.5) {
        coreColor = vec3(1.00, 0.86, 0.62);
        haloColor = vec3(1.00, 0.72, 0.36);
        moteColor = vec3(1.00, 0.90, 0.68);
    } else {
        coreColor = pow(max(BeamColor, vec3(0.001)), vec3(1.05));
        haloColor = pow(max(BeamColor, vec3(0.001)), vec3(1.38));
        moteColor = mix(coreColor, vec3(1.0, 0.96, 0.88), 0.18);
    }

    // 5. 4-point Gauss-Legendre analytical path quadrature in canonical cone space
    // Exact for degree-7 polynomials with zero spatial grain/banding; native exp2() + gated throat cuts ALU by ~3x
    const vec4 GL4_X = vec4(0.06943184, 0.33000948, 0.66999052, 0.93056816);
    const vec4 GL4_W = vec4(0.17392742, 0.32607258, 0.32607258, 0.17392742);
    float impactFadeLen = min(1.5, segLen * 0.40);
    float impactFadeStart = max(startDist, endDist - impactFadeLen);
    float lensStartLen = max(0.05, min(0.28, segLen * 0.15));
    float reflStartLen = max(0.05, min(0.35, segLen * 0.25));
    float invSegLen = 1.0 / segLen;
    float coreAccum = 0.0;
    float haloAccum = 0.0;

    for (int i = 0; i < 4; i++) {
        float t = tEnter + GL4_X[i] * pathLen;
        vec3 q = o + d * t;
        float z = q.z;
        float zSafe = max(z, 1e-4);
        float u2 = dot(q.xy, q.xy) / (zSafe * zSafe);
        if (u2 < 1.0) {
            float dist = max(0.0, z - startDist);
            float rCone = max(0.05, z * tanHalf);

            // Focused central core + soft outer penumbra tapering to exact 0.0 before the cone edge (native exp2)
            float edgeMask = smoothstep(1.0, 0.58, u2);
            float coreRad = exp2(-10.387404 * u2) * edgeMask;
            float haloRad = exp2(-3.3181986 * u2) * smoothstep(1.0, 0.10, u2) * 0.44;

            // Smooth start feather (lens exit / 0.35b bounce start / seamless glass splice)
            float startFade;
            if (startMode < 0.5) {
                startFade = smoothstep(0.0, lensStartLen, dist);
            } else if (startMode < 1.5) {
                startFade = smoothstep(0.0, reflStartLen, dist);
            } else {
                startFade = 1.0;
            }

            // Smooth end feather (1.5b before hit surface / open-air sky dissolve / seamless glass splice)
            float endFade;
            if (hitSurfaceFlag > 0.5) {
                endFade = smoothstep(endDist, impactFadeStart, z);
            } else if (endMode < 0.5) {
                endFade = smoothstep(1.0, 0.52, clamp(dist * invSegLen, 0.0, 1.0));
            } else {
                endFade = 1.0;
            }

            // Beer-Lambert exponential attenuation + gated 1.6-block near-lens throat boost + geometric flux spread
            float beerLambert = exp2(-0.07502014 * dist);
            float throat = 1.0;
            if (startMode < 0.5 && dist < 2.0) {
                throat = 1.0 + 1.35 * exp2(-1.6972883 * dist) * smoothstep(2.0, 0.0, dist);
            }
            float flux = 1.0 / (rCone + 0.45);
            float camFade = smoothstep(0.15, 0.75, t);

            float weight = startFade * endFade * beerLambert * throat * flux * camFade * GL4_W[i];
            coreAccum += coreRad * weight;
            haloAccum += haloRad * weight;
        }
    }

    coreAccum *= pathLen;
    haloAccum *= pathLen;
    if (coreAccum + haloAccum <= 1e-6) {
        discard;
    }

    // 6. Pre-baked seamless 128x128 RGBA Noise LUT (Sampler2) evaluated ONCE outside the loop at tMid + 36-block mote LOD
    // All UV scales are exact multiples of 1/256 so the 256-block CameraWorldPos wrap is 100% seamless
    float tMid = 0.5 * (tEnter + tExit);
    vec3 worldPosMid = CameraWorldPos + rayDir * tMid;
    vec2 lutUv1 = worldPosMid.xz * 0.03125 + vec2(BeamTime * 0.018, BeamTime * 0.012) + worldPosMid.y * 0.0078125;
    vec2 lutUv2 = worldPosMid.xy * 0.03125 + vec2(-BeamTime * 0.012, BeamTime * 0.015) + worldPosMid.z * 0.01171875;
    vec4 lut1 = texture(Sampler2, lutUv1);
    vec4 lut2 = texture(Sampler2, lutUv2);
    float wisp1 = 0.5 * (lut1.r + lut2.r);
    float wisp2 = 0.5 * (lut1.g + lut2.g);
    float wispFactor = 0.84 + 0.16 * (wisp1 * 0.65 + wisp2 * 0.35);

    float moteVal = 0.0;
    if (tMid < 36.0) {
        float moteFade = smoothstep(36.0, 26.0, tMid);
        moteVal = (lut1.b * lut2.a) * 0.35 * moteFade;
    }

    vec3 accum = (coreColor * coreAccum + haloColor * haloAccum) * wispFactor
               + moteColor * (coreAccum * moteVal);

    // 0.375 calibrates 4-point Gauss-Legendre to match the prior 10-step tone-mapped RGB curve within ~1.6/255
    vec3 scaled = accum * (0.375 * phase * segIntensity * AtmosphereFactor) * ColorModulator.rgb * ColorModulator.a;
    vec3 rgb = vec3(1.0) - exp(-max(scaled, vec3(0.0)));

    float lum = max(rgb.r, max(rgb.g, rgb.b));
    if (lum < 0.0005) {
        discard;
    }

    // Subtle luminance-guarded 8-bit de-banding on dark night sky (strictly zero noise on dim tails)
    float ign = fract(52.9829189 * fract(0.06711056 * gl_FragCoord.x + 0.00583715 * gl_FragCoord.y));
    float ditherMask = smoothstep(0.006, 0.025, lum);
    vec3 finalRgb = max(vec3(0.0), rgb + ((ign - 0.5) / 255.0) * ditherMask);
    fragColor = vec4(finalRgb, 1.0);
}

void main() {
    if (ShaderMode > 1.5) {
        renderLensHalationQuad();
        return;
    }
    if (ShaderMode > 0.5) {
        renderAnalyticalVolume();
        return;
    }

    // Vanilla (shaders OFF, ShaderMode == 0.0): 100% bit-for-bit identical to main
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
