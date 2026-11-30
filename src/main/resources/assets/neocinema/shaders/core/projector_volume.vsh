#version 150

in vec3 Position;

uniform mat4 ModelViewMat;
uniform mat4 ProjMat;
uniform vec3 LensPosition;
uniform vec3 RightAxis;
uniform vec3 ForwardAxis;

out vec3 viewPosition;
flat out vec3 rayOrigin;
flat out mat3 viewToBeam;

void main() {
    viewPosition = (ModelViewMat * vec4(Position, 1.0)).xyz;
    gl_Position = ProjMat * vec4(viewPosition, 1.0);
    mat3 beamToWorld = mat3(RightAxis, vec3(0.0, 1.0, 0.0), ForwardAxis);
    viewToBeam = inverse(mat3(ModelViewMat) * beamToWorld);
    rayOrigin = viewToBeam * -(ModelViewMat * vec4(LensPosition, 1.0)).xyz;
}
