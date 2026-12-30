#version 120

uniform vec4 scanPlane;
varying vec3 uv;

void main() {
    gl_Position = gl_ModelViewProjectionMatrix * gl_Vertex;
    uv = gl_MultiTexCoord0.xyz;
    gl_FrontColor = gl_Color;
    gl_FogFragCoord = dot(gl_Vertex.xyz, scanPlane.xyz) + scanPlane.w;
}
