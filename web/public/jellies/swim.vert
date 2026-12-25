// Shared by Android GLES and the Studio's WebGL preview. Positions are
// normalized to the viewport, distances are in units of its shorter side.
attribute vec2 position;
uniform vec2 viewport;
uniform float clockSeconds;
uniform float animal;
uniform float sensitivity;
uniform vec3 taps[4]; // screen x, screen y, seconds since contact
varying mediump vec2 local;
varying mediump float frame;
varying mediump float flash;
varying mediump float bend;
varying mediump float hue;

vec2 swim(vec2 home, float t, float phase) {
    return home + vec2(.105 * sin(t * .55 + phase), .066 * cos(t * .70 + phase)
            + .012 * sin(3.0 * t + phase));
}

void main() {
    // The third component is the width of the entire sprite including its glow.
    vec3 body = vec3(.76, .16, .22);
    if (animal == 1.0) body = vec3(.24, .79, .26);
    if (animal == 2.0) body = vec3(.21, .29, .40);
    if (animal == 3.0) body = vec3(.77, .71, .45);
    if (animal == 4.0) body = vec3(.49, .51, .84);
    vec2 scale = viewport / min(viewport.x, viewport.y);
    float phase = animal * 2.4;
    vec2 center = swim(body.xy, clockSeconds, phase);
    vec2 offset = vec2(0.0);
    float pulse = 0.0;
    for (int i = 0; i < 4; ++i) {
        float age = taps[i].z;
        if (age < 3.0) {
            vec2 atTap = swim(body.xy, clockSeconds - age, phase);
            vec2 away = (atTap - taps[i].xy) * scale;
            float distanceToBell = length(away);
            float kick = sensitivity * (1.0 - smoothstep(.08, .96 + body.z * .35, distanceToBell));
            // A short jet followed by drag and a slower return to the current.
            float t = max(0.0, age - .12 * distanceToBell);
            vec2 direction = away + vec2(.035 * cos(phase), -.09);
            direction /= max(.025, length(direction));
            offset += direction * kick * .39 * (1.0 - exp(-10.0*t)) * exp(-1.4*t)
                      * (1.0 - smoothstep(2.0, 2.8, t));
            pulse += kick * (1.0 - exp(-35.0*t)) * exp(-5.0*t);
        }
    }
    flash = min(1.0, pulse);
    offset /= max(1.0, length(offset) / .36);
    center = clamp(center + offset / scale, vec2(.055), vec2(.945));
    float angle = .21 * sin(clockSeconds * .78 + phase) + 2.6 * offset.x;
    float cs = cos(angle), sn = sin(angle);
    local = position * .5 + .5;
    vec2 p = (local - vec2(.5, .25)) * vec2(1.0, 1.5) * body.z;
    p *= vec2(1.0 - .32 * flash, 1.0 + .18 * flash);
    center += mat2(cs, sn, -sn, cs) * p / scale;
    gl_Position = vec4(center * vec2(2.0,-2.0) + vec2(-1.0,1.0), 0.0, 1.0);
    bend = offset.x * .26;
    frame = mod(clockSeconds * (9.0 + animal * .75) + phase * 3.0, 24.0);
    hue = animal;
}
