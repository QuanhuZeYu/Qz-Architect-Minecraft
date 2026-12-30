#version 120

uniform sampler2D atlas;
uniform float opacity;
uniform float scanBand;
varying vec3 uv;

void main() {
    vec4 base = (uv.z > 0.5 ? vec4(1.0) : texture2D(atlas, uv.xy)) * gl_Color;
    float highlight = 1.0 - smoothstep(0.0, scanBand, abs(gl_FogFragCoord));
    vec3 color = mix(base.rgb, vec3(0.3, 0.9, 1.0), highlight * 0.75);
    gl_FragColor = vec4(color, base.a * opacity);
}
