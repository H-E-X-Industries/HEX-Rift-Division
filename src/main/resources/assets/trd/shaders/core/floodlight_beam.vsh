#version 150

in vec3 Position;
in vec4 Color;
in vec2 UV0;
in ivec2 UV1;
in ivec2 UV2;
in vec3 Normal;

uniform mat4 ModelViewMat;
uniform mat4 ProjMat;
uniform float ShaderMode;
uniform vec3 BeamApex;
uniform vec3 BeamAxis;
uniform vec3 BeamBasisR;
uniform vec3 BeamBasisU;
uniform vec4 BeamParams;
uniform vec4 MeshBounds; // x = z0FromApex, y = z1FromApex, z = r0, w = r1

out vec3 vViewPos;
out vec3 vViewNormal;
out vec3 vWorldRelPos;
flat out vec2 vProjDepthParams;
flat out vec3 vConeOrigin;
out vec3 vConeRayUnnorm;
flat out vec3 vViewAxis;
out vec4 vColor;
out vec2 vUV;
flat out ivec2 vMode;

void main() {
    // Expand static GPU unit frustum (cos, sin, s in [0,1]) directly into camera-relative world space for analytical volumes
    vec3 worldPos = Position;
    if (ShaderMode > 0.5 && ShaderMode < 1.5) {
        float meshZ = mix(MeshBounds.x, MeshBounds.y, Position.z);
        float meshR = mix(MeshBounds.z, MeshBounds.w, Position.z);
        float scaledR = meshR * BeamParams.x;
        worldPos = BeamApex
                 + BeamAxis * meshZ
                 + BeamBasisR * (Position.x * scaledR)
                 + BeamBasisU * (Position.y * scaledR);
    }

    vec4 viewPos = ModelViewMat * vec4(worldPos, 1.0);
    gl_Position = ProjMat * viewPos;

    // Decode octahedral unit beam axis packed into unused UV2 ([0, 32766] -> [-1, +1])
    vec2 oct = (vec2(UV2) / 32766.0) * 2.0 - 1.0;
    vec3 localAxis = vec3(oct.x, oct.y, 1.0 - abs(oct.x) - abs(oct.y));
    if (localAxis.z < 0.0) {
        localAxis.xy = (1.0 - abs(localAxis.yx)) * vec2(localAxis.x >= 0.0 ? 1.0 : -1.0, localAxis.y >= 0.0 ? 1.0 : -1.0);
    }
    vec3 viewAxis = mat3(ModelViewMat) * localAxis;
    float axisLen = length(viewAxis);

    vec3 negApex = -BeamApex;

    vViewPos = viewPos.xyz;
    vViewNormal = mat3(ModelViewMat) * Normal;
    vWorldRelPos = worldPos;
    vProjDepthParams = vec2(ProjMat[2][2], ProjMat[3][2]);
    vConeOrigin = vec3(dot(negApex, BeamBasisR), dot(negApex, BeamBasisU), dot(negApex, BeamAxis));
    vConeRayUnnorm = vec3(dot(worldPos, BeamBasisR), dot(worldPos, BeamBasisU), dot(worldPos, BeamAxis));
    vViewAxis = axisLen > 1e-5 ? (viewAxis / axisLen) : vec3(0.0, 0.0, 1.0);
    vColor = Color;
    vUV = UV0;
    vMode = UV1;
}
