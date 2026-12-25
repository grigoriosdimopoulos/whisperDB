#version 300 es
precision mediump float;

in vec2 vAcross;
in vec3 vColor;
in float vFade;
in float vSpike;
in float vKind;
in highp float vGrain;

uniform vec3 uSignal;   // colour of an action potential
uniform vec2 uLevel;    // brightness of the tissue, brightness of the signals

out vec4 fragColor;

void main() {
    float x = vAcross.x;
    float edge = max(1.0 - x * x, 0.0);
    // In focus: a translucent tube with bright walls, as under a fluorescence microscope. Out of focus: a soft band.
    float tube = 0.55 * pow(edge, 0.5) * x * x + 0.42 * edge * edge + 0.10 * edge;
    float soft = edge * edge * 0.55;
    float body = mix(tube, soft, smoothstep(0.3, 0.9, vAcross.y));
    // Granules drift along inside; axons are wrapped in beads of myelin.
    float grain = 0.86 + 0.14 * sin(vGrain * 2.3 + x * 1.7) * sin(vGrain * 0.9 - x * 2.1);
    float myelin = mix(grain, 0.66 + 0.34 * smoothstep(-0.7, 0.0, sin(vGrain * 1.25)), vKind);
    vec3 tissue = vColor * body * myelin * uLevel.x;
    float hot = edge * edge;
    // Golden light, white only in the very heart of a strong signal.
    vec3 signal = mix(uSignal, vColor, 0.18) * min(vSpike, 1.8) * (hot * 1.15 + body * 0.35);
    signal += mix(uSignal, vec3(1.0, 0.92, 0.76), 0.5) * smoothstep(0.6, 1.6, vSpike) * hot * hot * 0.5;
    fragColor = vec4((tissue + signal * uLevel.y) * vFade, 1.0);
}
