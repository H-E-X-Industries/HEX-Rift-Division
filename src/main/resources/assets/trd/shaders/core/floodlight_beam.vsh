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
out vec4 vColor;
out vec2 vUV;
flat out ivec2 vMode;

void main() {
    vec4 viewPos = ModelViewMat * vec4(Position, 1.0);
    gl_Position = ProjMat * viewPos;

    vViewPos = viewPos.xyz;
    vViewNormal = mat3(ModelViewMat) * Normal;
    vColor = Color;
    vUV = UV0;
    vMode = UV1;
}
