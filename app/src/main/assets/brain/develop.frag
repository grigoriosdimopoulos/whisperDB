#version 300 es
// Puts light and glow together and turns them into colours of the screen.
precision highp float;
in vec2 vUv;
uniform sampler2D uImage;
uniform sampler2D uGlow;
uniform vec2 uAspect;
uniform float uTime;
uniform vec4 uLook;       // glow, exposure, vignette, darkness for readable text
uniform float uFringe;    // colour fringes towards the edge
out vec4 fragColor;

float hash(vec2 p) {
    p = fract(p * vec2(443.897, 441.423));
    p += dot(p, p.yx + 19.19);
    return fract((p.x + p.y) * p.x);
}

vec3 film(vec3 x) {
    return clamp((x * (2.51 * x + 0.03)) / (x * (2.43 * x + 0.59) + 0.14), 0.0, 1.0);
}

void main() {
    vec2 p = (vUv - 0.5) * uAspect;
    float r2 = dot(p, p);
    vec2 shift = (vUv - 0.5) * r2 * uFringe;
    vec3 c = vec3(texture(uImage, vUv + shift).r, texture(uImage, vUv).g, texture(uImage, vUv - shift).b);
    c += texture(uGlow, vUv).rgb * uLook.x;
    c *= uLook.y * (1.0 - uLook.w);
    c *= 1.0 - uLook.z * smoothstep(0.15, 1.3, r2);
    // Film turns strong light white; keep most of its colour, so that gold stays gold.
    float peak = max(c.r, max(c.g, c.b));
    vec3 pure = c * (film(vec3(peak)).x / max(peak, 1e-4));
    c = pow(mix(film(c), pure, 0.6), vec3(1.0 / 2.2));
    // Fine grain hides the steps of dark gradients.
    c += (hash(gl_FragCoord.xy * 0.37 + fract(uTime) * 61.0) - 0.5) * (2.2 / 255.0);
    fragColor = vec4(c, 1.0);
}
