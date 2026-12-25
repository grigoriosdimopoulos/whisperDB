#version 300 es
// Dual filter blur, way down.
precision mediump float;
in highp vec2 vUv;
uniform sampler2D uImage;
uniform highp vec2 uTexel;
uniform float uThreshold;
out vec4 fragColor;
void main() {
    vec3 c = texture(uImage, vUv).rgb * 4.0;
    c += texture(uImage, vUv + uTexel * vec2(-1.0, -1.0)).rgb;
    c += texture(uImage, vUv + uTexel * vec2(1.0, -1.0)).rgb;
    c += texture(uImage, vUv + uTexel * vec2(-1.0, 1.0)).rgb;
    c += texture(uImage, vUv + uTexel * vec2(1.0, 1.0)).rgb;
    c *= 0.125;
    float l = max(c.r, max(c.g, c.b));
    c *= max(l - uThreshold, 0.0) / max(l, 1e-4);
    fragColor = vec4(min(c, vec3(16.0)), 1.0);
}
