#version 150

uniform sampler2D SceneDepth;
uniform mat4 InverseProjection;
uniform vec2 ViewportSize;
uniform vec3 ScreenCenter;
uniform vec4 BeamShape;
uniform float BeamStrength;

in vec3 viewPosition;
flat in vec3 rayOrigin;
flat in mat3 viewToBeam;

out vec4 fragColor;

// Keep distances for which signedDistance + speed * distance <= 0.
void clipPlane(float signedDistance, float speed, inout vec2 interval) {
    if (abs(speed) < 0.00001) {
        if (signedDistance > 0.0) {
            interval.y = -1.0;
        }
    } else {
        float crossing = -signedDistance / speed;
        if (speed < 0.0) {
            interval.x = max(interval.x, crossing);
        } else {
            interval.y = min(interval.y, crossing);
        }
    }
}

void main() {
    vec3 viewRay = normalize(viewPosition);
    vec3 ray = viewToBeam * viewRay;
    vec2 interval = vec2(0.0, length(viewPosition) + 0.05);
    float depth = texelFetch(SceneDepth, ivec2(gl_FragCoord.xy), 0).r;
    if (depth < 1.0) {
        vec2 screenNdc = 2.0 * gl_FragCoord.xy / ViewportSize - 1.0;
        vec4 solid = InverseProjection * vec4(screenNdc, 2.0 * depth - 1.0, 1.0);
        interval.y = min(interval.y, dot(solid.xyz / solid.w, viewRay));
    }

    float lengthAlongBeam = ScreenCenter.z;
    float aperture = BeamShape.z;
    float end = BeamShape.w;
    vec2 extentSlope = (BeamShape.xy - aperture) / lengthAlongBeam;
    vec2 centerSlope = ScreenCenter.xy / lengthAlongBeam;
    vec2 positive = extentSlope + centerSlope;
    vec2 negative = extentSlope - centerSlope;
    clipPlane(rayOrigin.x - aperture - positive.x * rayOrigin.z, ray.x - positive.x * ray.z, interval);
    clipPlane(-rayOrigin.x - aperture - negative.x * rayOrigin.z, -ray.x - negative.x * ray.z, interval);
    clipPlane(rayOrigin.y - aperture - positive.y * rayOrigin.z, ray.y - positive.y * ray.z, interval);
    clipPlane(-rayOrigin.y - aperture - negative.y * rayOrigin.z, -ray.y - negative.y * ray.z, interval);
    clipPlane(-rayOrigin.z, -ray.z, interval);
    clipPlane(rayOrigin.z - lengthAlongBeam * end, ray.z, interval);
    if (interval.y <= interval.x) {
        discard;
    }

    const int STEPS = 12;
    float stepSize = (interval.y - interval.x) / float(STEPS);
    float density = 0.0;
    for (int i = 0; i < STEPS; ++i) {
        vec3 point = rayOrigin + ray * (interval.x + stepSize * (float(i) + 0.5));
        float t = clamp(point.z / lengthAlongBeam, 0.0, end);
        vec2 relative = (point.xy - ScreenCenter.xy * t) / mix(vec2(aperture), BeamShape.xy, t);
        float edge = max(abs(relative.x), abs(relative.y));
        float feather = 1.0 - smoothstep(0.36, 1.0, edge);
        float core = exp(-1.15 * dot(relative, relative));
        float brightness = mix(1.0, 0.42, smoothstep(0.04, 1.0, t));
        float fade = smoothstep(0.0, min(0.08, end * 0.35), end - t);
        density += feather * core * brightness * fade;
    }

    float alpha = 1.0 - exp(-0.095 * BeamStrength * density * stepSize);
    fragColor = vec4(1.0, 0.89, 0.73, alpha);
}
