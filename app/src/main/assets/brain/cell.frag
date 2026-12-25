#version 300 es
precision highp float;

in vec2 vPoint;
in vec3 vColor;
in vec4 vState;
in float vFade;

uniform vec3 uSignal;
uniform vec2 uLevel;
uniform float uTime;

out vec4 fragColor;

float wave(vec2 p, float seed) {
    return sin(p.x * 3.1 + seed * 17.0 + uTime * 0.35) * sin(p.y * 2.7 - seed * 11.0 - uTime * 0.27) +
        0.5 * sin(p.x * 6.3 - p.y * 5.1 + seed * 29.0 + uTime * 0.5);
}

void main() {
    float glow = vState.x;
    float kind = vState.y;
    float r = length(vPoint);
    vec3 color;
    if (kind < 0.5) {
        // A living surface: the outline is never a perfect circle.
        float shape = r * (1.0 + 0.055 * wave(vPoint * 0.8, vState.w));
        float inside = smoothstep(1.12, 0.80, shape);
        float height = sqrt(max(0.0, 1.0 - shape * shape));
        float rim = pow(clamp(1.0 - height, 0.0, 1.0), 2.2);
        float texture = 0.80 + 0.20 * wave(vPoint * 2.6, vState.w + 0.37);
        vec2 n = (vPoint - vec2(0.12, 0.10)) * 2.9;
        float nucleus = exp(-dot(n, n));
        vec3 membrane = vColor * (rim * 0.55 + 0.22 + 0.30 * height) * texture;
        vec3 core = mix(vColor, uSignal, 0.45) * nucleus * (0.55 + 1.5 * glow);
        vec3 sharp = (membrane * (1.0 + glow * 0.8) + core) * inside;
        vec3 soft = vColor * exp(-r * r * 1.4) * 0.55;
        float halo = exp(-r * 1.55) * smoothstep(2.6, 1.2, r);
        color = mix(sharp, soft, smoothstep(0.3, 1.0, vState.z)) * uLevel.x * 1.25;
        color += vColor * halo * 0.10 * uLevel.x + mix(uSignal, vColor, 0.25) * halo * 1.1 * glow * uLevel.y;
    } else if (kind < 1.5) {
        float core = exp(-r * r * 2.6);
        float halo = exp(-r * 1.9) * smoothstep(3.2, 1.6, r);
        color = vColor * core * 0.55 * uLevel.x + (uSignal * 0.8 + vColor * 0.4) * (core * 1.6 + halo) * glow * uLevel.y;
    } else {
        float core = exp(-r * r * 2.2);
        color = mix(vColor, uSignal, 0.35) * core * (0.10 + 0.55 * glow) * uLevel.x;
    }
    fragColor = vec4(color * vFade, 1.0);
}
