#version 300 es
// The space between the cells: dark fluid with slow clouds of light in it.
precision highp float;

in vec2 vUv;
uniform vec2 uAspect;
uniform float uTime;
uniform vec3 uDeep;       // darkest colour
uniform vec3 uTint;       // colour of this region of the brain
uniform vec3 uTint2;
uniform vec4 uDrift;      // direction the camera looks, activity
uniform vec4 uTouch;      // position, age, strength of the last touch
uniform float uVoice;

out vec4 fragColor;

float hash(vec2 p) {
    p = fract(p * vec2(123.34, 456.21));
    p += dot(p, p + 45.32);
    return fract(p.x * p.y);
}

float noise(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash(i), hash(i + vec2(1.0, 0.0)), f.x), mix(hash(i + vec2(0.0, 1.0)), hash(i + vec2(1.0, 1.0)), f.x), f.y);
}

float clouds(vec2 p) {
    float v = 0.0;
    float a = 0.55;
    for (int i = 0; i < 4; i++) {
        v += a * noise(p);
        p = mat2(1.6, 1.2, -1.2, 1.6) * p + 7.3;
        a *= 0.5;
    }
    return v;
}

void main() {
    vec2 p = (vUv - 0.5) * uAspect;
    vec2 q = p * 1.15 + uDrift.xy * 1.4;
    float t = uTime * 0.03;
    vec2 warp = vec2(clouds(q + t), clouds(q.yx - t + 4.0));
    float mist = clouds(q * 1.1 + warp * 1.7 + vec2(t, -t));
    float veil = clouds(q * 2.3 - warp * 1.2 - t * 1.4);
    float centre = exp(-dot(p, p) * 1.5);

    vec3 color = uDeep * (0.75 + 0.5 * centre);
    color += uTint * pow(mist, 2.4) * (0.20 + 0.34 * centre) * (0.85 + 0.6 * uDrift.w);
    color += uTint2 * pow(veil, 3.0) * 0.17 * (0.5 + centre);

    // Far away, the folds of the cortex.
    float fold = 1.0 - abs(2.0 * noise(q * 1.9 + warp * 2.3) - 1.0);
    float ridge = pow(fold, 7.0) * (0.35 + 0.65 * mist);
    color += mix(uTint, uTint2, veil) * ridge * 0.16 * (0.35 + centre);

    // A touch, or a voice, sends a wave through the fluid.
    float d = length((vUv - uTouch.xy) * uAspect);
    float ring = d - uTouch.z * 0.75;
    color += (uTint + uTint2) * exp(-ring * ring * 160.0) * uTouch.w * exp(-uTouch.z * 2.4) * 0.30;
    color += uTint * exp(-dot(p, p) * 2.6) * uVoice * 0.22;
    fragColor = vec4(color, 1.0);
}
