@file:OptIn(UnstableApi::class)

package br.dg.editorvideo

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import kotlin.math.cos
import kotlin.math.sin

/**
 * Ajustes finos de imagem em uma única passada de GPU (prévia e exportação usam o mesmo efeito).
 *
 * Ordem: nitidez → exposição → balanço de cor → sombras/realces/reflexo → níveis e meios-tons
 * → contraste → brilho → saturação/vibração → matiz → vinheta.
 * As cores chegam ao shader no espaço de trabalho padrão do Media3 (BT.709 com curva SDR).
 */
class ImageAdjustEffect(private val fx: Fx) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): BaseGlShaderProgram =
        ImageAdjustProgram(fx, useHdr)

    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean = fx.isNeutral
}

private const val VERTEX_SHADER = """#version 100
attribute vec4 aFramePosition;
uniform mat4 uTransformationMatrix;
uniform mat4 uTexTransformationMatrix;
varying vec2 vTexSamplingCoord;
void main() {
  gl_Position = uTransformationMatrix * aFramePosition;
  vec4 texturePosition = vec4(aFramePosition.x * 0.5 + 0.5,
                              aFramePosition.y * 0.5 + 0.5, 0.0, 1.0);
  vTexSamplingCoord = (uTexTransformationMatrix * texturePosition).xy;
}
"""

private const val FRAGMENT_SHADER = """#version 100
precision highp float;
uniform sampler2D uTexSampler;
varying vec2 vTexSamplingCoord;

uniform vec2 uTexel;
uniform float uExposure;
uniform float uTemp;
uniform float uTint;
uniform float uHigh;
uniform float uShadows;
uniform float uGlare;
uniform float uBlack;
uniform float uWhite;
uniform float uGamma;
uniform float uContrast;
uniform float uBrightness;
uniform float uSat;
uniform float uVibrance;
uniform float uHueCos;
uniform float uHueSin;
uniform float uSharp;
uniform float uVignette;

const vec3 LUMA = vec3(0.2126, 0.7152, 0.0722);

vec3 hueRotate(vec3 c, float cs, float sn) {
  return vec3(
    dot(c, vec3(0.213 + cs * 0.787 - sn * 0.213, 0.715 - cs * 0.715 - sn * 0.715, 0.072 - cs * 0.072 + sn * 0.928)),
    dot(c, vec3(0.213 - cs * 0.213 + sn * 0.143, 0.715 + cs * 0.285 + sn * 0.140, 0.072 - cs * 0.072 - sn * 0.283)),
    dot(c, vec3(0.213 - cs * 0.213 - sn * 0.787, 0.715 - cs * 0.715 + sn * 0.715, 0.072 + cs * 0.928 + sn * 0.072)));
}

void main() {
  vec4 src = texture2D(uTexSampler, vTexSamplingCoord);
  vec3 c = src.rgb;

  // Sharpness (unsharp mask using the 4 neighbours)
  if (uSharp > 0.0) {
    vec3 n = texture2D(uTexSampler, vTexSamplingCoord + vec2(0.0, uTexel.y)).rgb;
    vec3 s = texture2D(uTexSampler, vTexSamplingCoord - vec2(0.0, uTexel.y)).rgb;
    vec3 e = texture2D(uTexSampler, vTexSamplingCoord + vec2(uTexel.x, 0.0)).rgb;
    vec3 w = texture2D(uTexSampler, vTexSamplingCoord - vec2(uTexel.x, 0.0)).rgb;
    vec3 blur = (n + s + e + w) * 0.25;
    c = c + (c - blur) * (uSharp * 2.5);
  }
  c = clamp(c, 0.0, 1.0);

  // Exposure in stops (approximate linear light)
  if (uExposure != 0.0) {
    vec3 lin = pow(max(c, vec3(0.0001)), vec3(2.2)) * exp2(uExposure);
    c = pow(clamp(lin, 0.0, 16.0), vec3(1.0 / 2.2));
  }

  // White balance: temperature (blue <-> yellow) and tint (green <-> magenta)
  c.r *= 1.0 + 0.25 * uTemp;
  c.b *= 1.0 - 0.25 * uTemp;
  c.g *= 1.0 - 0.20 * uTint;

  // Shadows, highlights and glare reduction
  float l = dot(clamp(c, 0.0, 1.0), LUMA);
  float mShadow = 1.0 - smoothstep(0.0, 0.6, l);
  float mHigh = smoothstep(0.4, 1.0, l);
  c += vec3(uShadows * 0.35 * mShadow + uHigh * 0.35 * mHigh);
  if (uGlare > 0.0) {
    float v = 0.15 * uGlare;
    c = (c - v) / (1.0 - v);                       // removes the light veil of the reflection
    float hl = smoothstep(0.55, 1.0, l);
    c -= uGlare * 0.30 * hl;                        // compresses blown-out areas
    c = mix(vec3(l), c, 1.0 + 0.4 * uGlare * hl);  // gives colour back to washed-out areas
  }

  // Levels (black / white point) and midtones (gamma)
  c = (c - uBlack) / max(uWhite - uBlack, 0.05);
  c = clamp(c, 0.0, 1.0);
  c = pow(c, vec3(1.0 / exp2(uGamma)));

  // Contrast and brightness
  c = (c - 0.5) * (1.0 + uContrast) + 0.5;
  c += uBrightness;
  c = clamp(c, 0.0, 1.0);

  // Saturation and vibrance
  float g = dot(c, LUMA);
  c = mix(vec3(g), c, max(uSat, 0.0));
  if (uVibrance != 0.0) {
    float mx = max(c.r, max(c.g, c.b));
    float mn = min(c.r, min(c.g, c.b));
    float amount = 1.0 + uVibrance * (1.0 - (mx - mn));
    c = mix(vec3(dot(c, LUMA)), c, max(amount, 0.0));
  }

  // Hue
  if (uHueSin != 0.0) {
    c = hueRotate(c, uHueCos, uHueSin);
  }

  // Vignette
  if (uVignette > 0.0) {
    float d = length(vTexSamplingCoord - vec2(0.5)) * 1.4142;
    c *= 1.0 - uVignette * smoothstep(0.3, 1.2, d);
  }

  gl_FragColor = vec4(clamp(c, 0.0, 1.0), src.a);
}
"""

private class ImageAdjustProgram(private val fx: Fx, useHdr: Boolean) :
    BaseGlShaderProgram(/* useHighPrecisionColorComponents= */ useHdr, /* texturePoolCapacity= */ 1) {

    private val glProgram: GlProgram

    init {
        try {
            glProgram = GlProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
        glProgram.setBufferAttribute(
            "aFramePosition",
            GlUtil.getNormalizedCoordinateBounds(),
            GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
        )
        val identity = GlUtil.create4x4IdentityMatrix()
        glProgram.setFloatsUniform("uTransformationMatrix", identity)
        glProgram.setFloatsUniform("uTexTransformationMatrix", identity)

        val rad = Math.toRadians(fx.hue.toDouble())
        val hueSin = if (fx.hue % 360f == 0f) 0f else sin(rad).toFloat()
        val hueCos = cos(rad).toFloat()
        f("uExposure", fx.exposure)
        f("uTemp", fx.temperature)
        f("uTint", fx.tint)
        f("uHigh", fx.highlights)
        f("uShadows", fx.shadows)
        f("uGlare", fx.glare)
        f("uBlack", fx.blackPoint)
        f("uWhite", fx.whitePoint)
        f("uGamma", fx.gamma)
        f("uContrast", fx.contrast)
        f("uBrightness", fx.brightness)
        f("uSat", 1f + fx.saturation / 100f)
        f("uVibrance", fx.vibrance)
        f("uHueCos", hueCos)
        f("uHueSin", hueSin)
        f("uSharp", fx.sharpness)
        f("uVignette", fx.vignette)
    }

    private fun f(name: String, v: Float) {
        glProgram.setFloatsUniformIfPresent(name, floatArrayOf(v))
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        glProgram.setFloatsUniformIfPresent(
            "uTexel",
            floatArrayOf(1f / inputWidth.coerceAtLeast(1), 1f / inputHeight.coerceAtLeast(1)),
        )
        return Size(inputWidth, inputHeight)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            glProgram.use()
            glProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, /* texUnitIndex= */ 0)
            glProgram.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, /* first= */ 0, /* count= */ 4)
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    override fun release() {
        super.release()
        try {
            glProgram.delete()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
    }
}
