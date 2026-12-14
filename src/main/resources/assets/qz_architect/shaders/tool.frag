#version 120

uniform sampler2D atlas;
uniform float ambient;
varying vec2 uv;
varying vec3 tint;
varying vec3 normal;
varying vec4 tangent;
varying vec4 material;
varying vec3 emissive;

void main() {
    vec3 texel = texture2D(atlas, uv).rgb;
    vec3 detail = texture2D(atlas, uv + vec2(1.0 / 3.0, 0.0)).rgb * 2.0 - 1.0;
    vec3 mask = texture2D(atlas, uv + vec2(2.0 / 3.0, 0.0)).rgb;
    vec3 bitangent = cross(normal, tangent.xyz) * tangent.w;
    vec3 n = normalize(normal * detail.z + (tangent.xyz * detail.x + bitangent * detail.y) * material.z);
    float metal = material.x * mask.b;
    float rough = clamp(material.y * mask.g, 0.05, 1.0);
    vec3 albedo = tint * pow(texel, vec3(2.2));
    vec3 key = normalize(vec3(-0.48, 0.84, 0.55));
    vec3 halfVector = normalize(key + vec3(0.0, 0.0, 1.0));
    float spec = pow(max(dot(n, halfVector), 0.0), mix(68.0, 6.0, rough));
    float edge = pow(1.0 - abs(n.z), 3.0);
    vec3 reflection = mix(vec3(0.04), albedo, metal);
    vec3 light = albedo * (0.46 + 0.86 * max(dot(n, key), 0.0));
    light += reflection * (spec * 1.25 + edge * 0.58) * (1.0 - 0.7 * rough);
    vec3 glow = emissive * texel;
    vec3 rgb = light * ambient + glow;
    gl_FragColor = vec4(pow(max(rgb, vec3(0.0)), vec3(1.0 / 2.2)), material.a);
}
