#import "Common/ShaderLib/GLSLCompat.glsllib"
#import "Common/ShaderLib/Sky/Atmosphere.glsllib"
#import "Common/ShaderLib/Sky/Preetham.glsllib"
uniform vec4 m_Color;
uniform float m_Intensity;
#ifdef TEXTURED
    #ifdef CUBE
        uniform samplerCube m_CubeTexture;
    #else
        uniform sampler2D m_Texture;
    #endif
#endif
#ifdef PHYSICAL
uniform sampler2D m_SkyView;
uniform vec3 m_PlanetCamera;
#endif
varying vec3 skyDirection;
void main() {
    vec3 direction = normalize(skyDirection);
    vec3 color;
    #ifdef SOLID
        color = m_Color.rgb;
    #elif defined(TEXTURED)
        #ifdef CUBE
            color = textureCube(m_CubeTexture, direction).rgb;
        #else
            vec2 uv = vec2(atan(direction.z, direction.x) / (2.0 * SKY_PI) + 0.5, acos(clamp(direction.y, -1.0, 1.0)) / SKY_PI);
            color = texture2D(m_Texture, uv).rgb;
        #endif
    #elif defined(PHYSICAL)
        color = texture2D(m_SkyView, skyViewUv(direction)).rgb;
        float disk = skySunDisk(direction);
        if (skyGround(m_PlanetCamera, direction) < 0.0) {
            float halfChord = sin(m_SunAngularRadius * 0.5);
            float solidAngle = 4.0 * SKY_PI * halfChord * halfChord;
            vec3 solarRadiance = skySunTransmittance(m_PlanetCamera, direction)
                    * m_SunColor * m_SunIntensity / max(1e-7, solidAngle);
            // Limit the source before coverage so FP16 clipping does not sharpen
            // the filtered edge again or modulate its energy between frames.
            color += min(solarRadiance, vec3(65000.0)) * disk;
        }
    #else
        color = skyPreetham(direction);
    #endif
    #if defined(TEXTURED) && defined(CAPTURE_DECODE_SRGB)
        color = mix(color / 12.92, pow((color + 0.055) / 1.055, vec3(2.4)), step(vec3(0.04045), color));
    #endif
    color *= m_Intensity;
    #if !defined(TEXTURED) && !defined(SOLID)
        // Solar discs exceed the representable range of the FP16 scene target.
        color = clamp(color, 0.0, 65000.0);
    #endif
    gl_FragColor = vec4(color, 1.0);
}
