#version 150

in vec3 Position;
in vec4 Color;
in vec2 UV0;
in ivec2 UV1;
in ivec2 UV2;
in vec3 Normal;

uniform mat4 ModelViewMat;
uniform mat4 ProjMat;

out vec3 vViewPos;
out vec3 vViewNormal;
flat out vec3 vViewAxis;
out vec4 vColor;
out vec2 vUV;
flat out ivec2 vMode;

void main() {
    vec4 viewPos = ModelViewMat * vec4(Position, 1.0);
    gl_Position = ProjMat * viewPos;

    // Decode octahedral unit beam axis packed into unused UV2 ([0, 32766] -> [-1, +1])
    vec2 oct = (vec2(UV2) / 32766.0) * 2.0 - 1.0;
    vec3 localAxis = vec3(oct.x, oct.y, 1.0 - abs(oct.x) - abs(oct.y));
    if (localAxis.z < 0.0) {
        localAxis.xy = (1.0 - abs(localAxis.yx)) * vec2(localAxis.x >= 0.0 ? 1.0 : -1.0, localAxis.y >= 0.0 ? 1.0 : -1.0);
    }
    vec3 viewAxis = mat3(ModelViewMat) * localAxis;
    float axisLen = length(viewAxis);

    vViewPos = viewPos.xyz;
    vViewNormal = mat3(ModelViewMat) * Normal;
    vViewAxis = axisLen > 1e-5 ? (viewAxis / axisLen) : vec3(0.0, 0.0, 1.0);
    vColor = Color;
    vUV = UV0;
    vMode = UV1;
}
