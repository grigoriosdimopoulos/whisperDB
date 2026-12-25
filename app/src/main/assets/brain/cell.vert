#version 300 es
// Cell bodies, synapses and drifting particles: discs that face the viewer.
precision highp float;
precision highp sampler2D;

layout(location = 0) in vec2 aCorner;
layout(location = 1) in vec4 aCenter;  // position, radius
layout(location = 2) in vec4 aInfo;    // neuron, kind (0 body, 1 synapse, 2 particle), distance along the axon, seed

uniform mat4 uView;
uniform mat4 uProjection;
uniform vec3 uFocus;
uniform vec3 uFog;
uniform float uTime;
uniform sampler2D uSpikes;
uniform sampler2D uNeurons;

out vec2 vPoint;
out vec3 vColor;
out vec4 vState;            // glow of a spike, kind, blur, seed
out float vFade;

vec3 sway(vec3 p) {
    float t = uTime * 0.22;
    return vec3(sin(p.y * 0.55 + t + p.z * 0.31), sin(p.z * 0.47 + t * 1.13 + p.x * 0.29), sin(p.x * 0.51 + t * 0.91 + p.y * 0.37)) * 0.085;
}

void main() {
    int id = int(aInfo.x + 0.5);
    float kind = aInfo.y;
    vec4 neuron = texelFetch(uNeurons, ivec2(id, 0), 0);
    vec4 since = uTime - texelFetch(uSpikes, ivec2(id, 0), 0);

    vec3 center = aCenter.xyz;
    float radius = aCenter.w;
    float glow = 0.0;
    if (kind < 0.5) {
        vec4 s = step(vec4(0.0), since) * exp(-since * 3.2);
        glow = min(dot(s, vec4(1.0)), 1.6) + neuron.a * 0.35;
        radius *= 1.0 + 0.14 * glow;
    } else if (kind < 1.5) {
        // The synapse lights up when the signal has travelled the whole axon.
        vec4 late = since - aInfo.z / 9.0;
        glow = min(dot(step(vec4(0.0), late) * exp(-late * 4.5), vec4(1.0)), 1.6);
        radius *= 1.0 + 0.9 * glow;
    } else {
        float t = uTime * 0.05 + aInfo.w * 40.0;
        center += vec3(sin(t * 1.3 + aInfo.w * 9.0), cos(t * 1.7 + aInfo.w * 5.0), sin(t + aInfo.w * 3.0)) * 0.6;
        glow = pow(0.5 + 0.5 * sin(uTime * (0.4 + aInfo.w) + aInfo.w * 60.0), 6.0);
    }
    center += sway(center);

    vec4 view = uView * vec4(center, 1.0);
    float depth = -view.z;
    float blur = abs(depth - uFocus.x) * uFocus.y * smoothstep(0.0, 1.0, depth * 0.35);
    float grow = kind < 0.5 ? 2.6 : 3.2;
    float shown = max(sqrt(radius * radius + blur * blur), depth * uFocus.z);
    view.xy += aCorner * shown * grow;
    gl_Position = uProjection * view;

    float fog = exp(-max(0.0, depth - uFog.x) * uFog.y);
    float light = (radius * radius) / (shown * shown);
    vFade = mix(light, sqrt(light), 0.4) * fog * smoothstep(0.6, 3.2, depth);
    vPoint = aCorner * grow;
    vColor = neuron.rgb;
    vState = vec4(glow, kind, clamp(blur / max(radius, 1e-4), 0.0, 1.0), aInfo.w);
}
