#version 300 es
// Dendrites and axons: ribbons that always face the viewer and are shaded like tubes.
precision highp float;
precision highp sampler2D;

layout(location = 0) in vec4 aCenter;   // point on the fibre, radius
layout(location = 1) in vec4 aTangent;  // direction of the fibre, side (-1 or 1)
layout(location = 2) in vec4 aPath;     // distance from the cell body, neuron, kind (0 dendrite, 1 axon), opacity

uniform mat4 uView;
uniform mat4 uProjection;
uniform vec3 uFocus;        // focal distance, how fast things blur, smallest visible width
uniform vec3 uFog;          // begin, density, unused
uniform float uTime;
uniform sampler2D uSpikes;  // per neuron: the last four moments it fired
uniform sampler2D uNeurons; // per neuron: colour, excitement

out vec2 vAcross;           // -1..1 across the tube, sharpness of its edge
out vec3 vColor;
out float vFade;
out float vSpike;
out float vKind;
out float vGrain;

vec3 sway(vec3 p) {
    float t = uTime * 0.22;
    return vec3(sin(p.y * 0.55 + t + p.z * 0.31), sin(p.z * 0.47 + t * 1.13 + p.x * 0.29), sin(p.x * 0.51 + t * 0.91 + p.y * 0.37)) * 0.085;
}

void main() {
    int id = int(aPath.y + 0.5);
    vec4 neuron = texelFetch(uNeurons, ivec2(id, 0), 0);
    vec4 spikes = texelFetch(uSpikes, ivec2(id, 0), 0);
    float along = aPath.x;
    float axon = aPath.z;

    // The action potential: a sharp front with a glowing tail, running away from the cell body.
    float speed = mix(5.2, 9.0, axon);
    float width = mix(0.5, 0.62, axon);
    vec4 behind = (uTime - spikes) * speed - along;
    vec4 pulse = exp(-behind * behind / (width * width)) + 0.42 * step(0.0, behind) * exp(-behind / (width * 4.6));
    float reach = mix(exp(-along * 0.32), 1.0, axon);
    vSpike = dot(pulse, vec4(1.0)) * reach;

    vec3 center = aCenter.xyz + sway(aCenter.xyz);
    vec4 view = uView * vec4(center, 1.0);
    vec3 tangent = normalize(mat3(uView) * aTangent.xyz);
    vec3 side = cross(tangent, normalize(view.xyz));
    float sideLength = length(side);
    side = sideLength > 1e-3 ? side / sideLength : vec3(1.0, 0.0, 0.0);

    float depth = -view.z;
    float radius = aCenter.w * (1.0 + 0.55 * min(vSpike, 1.5));
    // Out of focus things get wider, softer and fainter by the same amount of light.
    float blur = abs(depth - uFocus.x) * uFocus.y * smoothstep(0.0, 1.0, depth * 0.35);
    float thinnest = depth * uFocus.z;
    float shown = max(sqrt(radius * radius + blur * blur), thinnest);
    float light = radius / shown;

    vec3 position = view.xyz + side * aTangent.w * shown;
    gl_Position = uProjection * vec4(position, 1.0);

    float fog = exp(-max(0.0, depth - uFog.x) * uFog.y);
    float near = smoothstep(0.5, 3.2, depth);
    vFade = light * fog * near * aPath.w;
    vAcross = vec2(aTangent.w, clamp(blur / max(radius, 1e-4), 0.0, 1.0));
    vColor = neuron.rgb * (0.55 + 0.45 * neuron.a);
    vKind = axon;
    vGrain = along * 7.0 + float(id) * 3.7;
}
