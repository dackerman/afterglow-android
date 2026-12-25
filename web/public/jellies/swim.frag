precision mediump float;
uniform sampler2D atlas;
varying vec2 local;
varying float frame;
varying float flash;
varying float bend;
varying float hue;

vec3 sampleBell(float f, vec2 uv) {
    vec2 cell = vec2(mod(f, 6.0), floor(f / 6.0));
    return texture2D(atlas, (cell + clamp(uv, .004, .996)) / vec2(6.0, 4.0)).rgb;
}

void main() {
    vec2 uv = local;
    uv.x += bend * smoothstep(.27, .95, local.y);
    float n = floor(frame);
    vec3 light = mix(sampleBell(n, uv), sampleBell(mod(n + 1.0, 24.0), uv), fract(frame));
    if (hue > .5 && hue < 2.5) light = light.brg * vec3(1.1, .8, 1.0);
    if (hue < .5 || (hue > 2.5 && hue < 3.5)) light = vec3(light.g * .55, light.g * .60, light.b);
    vec2 edge = min(uv, 1.0 - uv);
    float strength = smoothstep(0.0, .065, min(edge.x, edge.y));
    strength *= (hue < 1.5 ? .58 : 1.0);
    light += flash * (light * .68 + vec3(.46, .32, .29) * max(light.r, light.b));
    gl_FragColor = vec4(light * strength, 1.0);
}
