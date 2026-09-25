#version 150

uniform float EternalTime;
uniform vec2  ScreenSize;
uniform vec2  CamRot;

in vec4 vertexColor;
in vec2 texCoord0;

out vec4 fragColor;

#define PI 3.14159265358979323846
#define NUM_STAR_LAYERS 6

float hash(vec2 p) {
    return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453123);
}

vec2 hash2(vec2 p) {
    vec2 q = vec2(
        dot(p, vec2(127.1, 311.7)),
        dot(p, vec2(269.5, 183.3))
    );
    return fract(sin(q) * 43758.5453123);
}

float noise(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);

    f = f * f * (3.0 - 2.0 * f);

    float a = hash(i + vec2(0.0, 0.0));
    float b = hash(i + vec2(1.0, 0.0));
    float c = hash(i + vec2(0.0, 1.0));
    float d = hash(i + vec2(1.0, 1.0));

    return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
}

float fbm(vec2 p, int octaves) {
    float v = 0.0;
    float amp = 0.5;

    for (int i = 0; i < octaves; i++) {
        v += amp * noise(p);
        p *= 2.0;
        amp *= 0.5;
    }

    return v;
}

vec3 getBackgroundColor(vec2 uv) {
    vec3 bg1 = vec3(0.25, 0.03, 0.45);
    vec3 bg2 = vec3(0.10, 0.15, 0.40);
    vec3 bg3 = vec3(0.02, 0.08, 0.25);

    float mixVal = uv.y * 0.5 + 0.5;

    vec3 base = mix(bg2, bg1, mixVal);
    base = mix(base, bg3, pow(clamp(uv.y * 0.8 + 0.5, 0.0, 1.0), 2.0));

    return base * 0.9;
}

vec3 addCloudPattern(vec2 uv, float time) {
    vec2 flowUV = uv + vec2(time * 0.08, time * 0.03);

    float pattern1 = fbm(flowUV * 3.2, 5);
    float pattern2 = fbm(flowUV * 6.5 + 10.0, 4);
    float pattern3 = fbm(flowUV * 9.0 + 20.0, 3);
    float pattern4 = fbm(flowUV * 12.0 + 30.0, 3);

    vec3 cloudColor1 = vec3(0.20, 0.55, 1.00);
    vec3 cloudColor2 = vec3(0.55, 0.30, 1.00);
    vec3 cloudColor3 = vec3(0.30, 0.85, 0.90);
    vec3 cloudColor4 = vec3(1.00, 0.45, 0.85);

    vec3 col = vec3(0.0);
    col += cloudColor1 * pattern1 * 0.50;
    col += cloudColor2 * pattern2 * 0.35;
    col += cloudColor3 * pattern3 * 0.25;
    col += cloudColor4 * pattern4 * 0.30;

    return col;
}

vec3 renderWaterRipples(vec2 uv, float time) {
    float wave1 = sin(uv.x * 10.0 + uv.y * 5.0 - time * 2.5) * 0.5;
    float wave2 = sin(uv.x * 16.0 - uv.y * 8.0 + time * 3.2) * 0.35;
    float wave3 = sin(uv.x * 22.0 + time * 4.0) * 0.25;
    float wave4 = sin(uv.y * 18.0 - time * 2.0) * 0.25;

    float intensity = (wave1 + wave2 + wave3 + wave4) * 0.5 + 0.5;
    intensity = smoothstep(0.25, 0.8, intensity) * 0.45;

    vec3 waterColor = vec3(0.4, 0.7, 1.0);
    vec3 pinkHighlight = vec3(1.0, 0.5, 0.8);

    return mix(waterColor, pinkHighlight, intensity * 1.2) * intensity;
}

vec3 renderStar(vec2 localPos, float size, float brightness, float randSeed, int starType) {
    float hue = randSeed * 6.2831853;

    vec3 color1 = vec3(
        0.6 + 0.4 * cos(hue),
        0.5 + 0.3 * cos(hue + 2.0),
        1.0
    );

    vec3 color2 = vec3(
        0.9,
        0.6 + 0.3 * sin(hue * 2.0),
        0.9
    );

    vec3 baseColor = mix(color1, color2, randSeed);

    if (randSeed > 0.7) {
        baseColor = mix(baseColor, vec3(1.0, 0.5, 0.9), 0.75);
    }

    float starVal = 0.0;
    float glowVal = 0.0;

    if (starType == 0) {
        float d2 = dot(localPos, localPos);

        glowVal = exp(-d2 / (0.015 * size)) * brightness * 0.8;
        starVal = exp(-d2 / (0.004 * size)) * brightness * 1.2;
    }
    else if (starType == 1) {
        float crossThick = 0.08 * size;
        float crossLen  = 0.55 * size;

        float cross = 0.0;

        if (abs(localPos.x) < crossThick && abs(localPos.y) < crossLen) {
            cross = 1.0 - smoothstep(0.0, crossLen, abs(localPos.y));
        }

        if (abs(localPos.y) < crossThick && abs(localPos.x) < crossLen) {
            float v = 1.0 - smoothstep(0.0, crossLen, abs(localPos.x));
            cross = max(cross, v);
        }

        starVal = cross * brightness * 1.1;
        glowVal = exp(-dot(localPos, localPos) / (0.02 * size)) * brightness * 0.35;
    }
    else {
        vec2 p = localPos;
        float angle = atan(p.y, p.x);
        float r = length(p);

        float rOuter = 0.45 * size;
        float rInner = 0.18 * size;

        float sector = mod(angle + PI * 0.5, 2.0 * PI / 5.0) - PI / 5.0;
        float t = abs(sector) * 2.0 / PI;

        float rBoundary = mix(rOuter, rInner, clamp(t, 0.0, 1.0));

        float distToStar = r - rBoundary;
        float starEdge = 1.0 - smoothstep(-0.02 * size, 0.02 * size, distToStar);
        float core = exp(-r * r / (0.015 * size));

        starVal = starEdge * brightness * 1.15;
        glowVal = core * brightness * 0.5;
    }

    vec3 finalStarColor = baseColor * (starVal + glowVal);
    finalStarColor += baseColor * glowVal * 0.35;

    return finalStarColor;
}

void main() {
    vec2 uv = (gl_FragCoord.xy - 0.5 * ScreenSize.xy) / ScreenSize.y;

    float pitch = radians(CamRot.x);
    float yaw   = radians(CamRot.y);

    vec2 parallax = vec2(yaw, -pitch) * 0.5;

    float time = EternalTime;

    vec3 finalColor = getBackgroundColor(uv);

    finalColor += addCloudPattern(uv + parallax, time);
    finalColor += renderWaterRipples(uv + parallax * 0.3, time);

    for (int i = 0; i < NUM_STAR_LAYERS; i++) {
        float layer = float(i);
        float depth = layer / float(NUM_STAR_LAYERS - 1);

        float scale = 8.0 + depth * 130.0;

        vec2 flow = vec2(
            time * 0.15,
            sin(time * 0.6) * 0.04
        ) * (1.0 - depth * 0.5);

        vec2 layerUV = uv * scale + parallax * (1.0 - depth) + flow;

        vec3 layerColor = vec3(0.0);

        vec2 baseCell = floor(layerUV);

        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                vec2 offset = vec2(dx, dy);
                vec2 cell = baseCell + offset;

                float rand = hash(cell);

                if (rand < 0.62) {
                    continue;
                }

                vec2 starPos = hash2(cell + 13.7);
                vec2 starWorldPos = cell + starPos;

                vec2 local = layerUV - starWorldPos;

                float size = 0.08 + rand * 0.22;
                size *= mix(1.5, 0.65, depth);

                float brightness = (rand - 0.62) / 0.38;
                brightness *= 0.5 + 0.5 * (1.0 - depth);

                int starType = int(floor(hash(cell + 10.0) * 3.0));

                float twinkle = 0.65 + 0.35 * sin(
                    time * (3.5 + rand * 6.0) + cell.x * 10.0 + cell.y * 4.0
                );

                brightness *= twinkle;

                layerColor += renderStar(local, size, brightness, rand, starType);
            }
        }

        finalColor += layerColor * (1.0 - depth * 0.6);
    }

    finalColor = finalColor / (1.0 + finalColor * 0.5);
    finalColor = pow(finalColor, vec3(1.0 / 1.8));

    fragColor = vec4(finalColor, 1.0) * vertexColor;
}