#version 120

uniform vec4 parts[96];
uniform vec4 surfaces[32];
uniform float vertical;
varying vec2 uv;
varying vec3 normal;
varying vec4 tangent;
varying vec3 material;
varying vec3 emissive;

vec3 rotateBy(vec3 v, vec4 q) {
    return v + 2.0 * cross(q.xyz, cross(q.xyz, v) + q.w * v);
}

void main() {
    int node = int(gl_MultiTexCoord0.z) * 3;
    int surface = int(gl_MultiTexCoord0.w) * 2;
    vec4 q = normalize(parts[node + 1]);
    vec3 size = parts[node + 2].xyz;
    vec3 position = rotateBy(gl_Vertex.xyz * size, q) + parts[node].xyz;
    gl_Position = gl_ModelViewProjectionMatrix * vec4(position, 1.0);
    vec3 axis = vec3(1.0, vertical, 1.0);
    normal = normalize(gl_NormalMatrix * rotateBy(gl_Normal / max(size, vec3(0.0001)), q)) * axis;
    tangent.xyz = normalize(gl_NormalMatrix * rotateBy(gl_MultiTexCoord1.xyz, q)) * axis;
    tangent.w = gl_MultiTexCoord1.w;
    uv = gl_MultiTexCoord0.xy;
    gl_FrontColor = gl_Color;
    gl_FogFragCoord = surfaces[surface].a;
    material = surfaces[surface].xyz;
    emissive = surfaces[surface + 1].rgb;
}
