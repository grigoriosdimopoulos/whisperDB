#version 300 es
// Dual filter blur, way up.
precision mediump float;
in highp vec2 vUv;
uniform sampler2D uImage;
uniform highp vec2 uTexel;
uniform float uGain;
out vec4 fragColor;
void main() {
    vec3 c = texture(uImage, vUv + uTexel * vec2(-2.0, 0.0)).rgb;
    c += texture(uImage, vUv + uTexel * vec2(2.0, 0.0)).rgb;
    c += texture(uImage, vUv + uTexel * vec2(0.0, -2.0)).rgb;
    c += texture(uImage, vUv + uTexel * vec2(0.0, 2.0)).rgb;
    c += texture(uImage, vUv + uTexel * vec2(-1.0, -1.0)).rgb * 2.0;
    c += texture(uImage, vUv + uTexel * vec2(1.0, -1.0)).rgb * 2.0;
    c += texture(uImage, vUv + uTexel * vec2(-1.0, 1.0)).rgb * 2.0;
    c += texture(uImage, vUv + uTexel * vec2(1.0, 1.0)).rgb * 2.0;
    fragColor = vec4(c * (uGain / 12.0), 1.0);
}
