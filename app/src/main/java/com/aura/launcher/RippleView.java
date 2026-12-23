package com.aura.launcher;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.annotation.TargetApi;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RenderEffect;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;
import android.view.View;
import android.view.animation.LinearInterpolator;

/** Infinix XOS-style fingerprint ripple: a flash core and three staggered glowing rings; on Android 13+ the screen under
 *  the ring is also refracted. The view is GONE and nothing runs unless a ripple is playing. */
class RippleView extends View {
    private static final float DURATION = 550f, STAGGER = 70f, RING_TIME = DURATION - 2 * STAGGER;
    private final View content;
    private final float dp, base;
    private final Paint core = new Paint(Paint.ANTI_ALIAS_FLAG), halo = new Paint(Paint.ANTI_ALIAS_FLAG),
            ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix m = new Matrix();
    private final RadialGradient coreGrad, haloGrad;
    private final ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
    private float cx, cy, progress = 1f;
    private Warp warp;

    RippleView(Context c, View content) {
        super(c);
        this.content = content;
        dp = getResources().getDisplayMetrics().density;
        base = 56 * dp;
        // unit-radius gradients, placed with a matrix: nothing is allocated while drawing
        coreGrad = new RadialGradient(0, 0, 1, new int[]{0xFFFFFFFF, 0xCCE6FBFF, 0x5560DFFF, 0x0060DFFF},
                new float[]{0f, .25f, .6f, 1f}, Shader.TileMode.CLAMP);
        haloGrad = new RadialGradient(0, 0, 1, new int[]{0x0000E5FF, 0x0000E5FF, 0x8880EEFF, 0x0000E5FF},
                new float[]{0f, .62f, .84f, 1f}, Shader.TileMode.CLAMP);
        core.setShader(coreGrad);
        halo.setShader(haloGrad);
        ring.setStyle(Paint.Style.STROKE);

        if (Build.VERSION.SDK_INT >= 33) {
            try { warp = new Warp(); } catch (Exception ignored) { warp = null; }   // falls back to the rings alone
        }

        anim.setDuration((long) DURATION);
        anim.setInterpolator(new LinearInterpolator());   // every ring eases on its own clock
        anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            public void onAnimationUpdate(ValueAnimator a) {
                progress = (Float) a.getAnimatedValue();
                if (warp != null && progress < 1f) warp.frame(RippleView.this.content, cx, cy, easeOut(progress), base * 2.8f, 1f - progress);
                invalidate();
            }
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator a) { clear(); }
        });
        setVisibility(GONE);
    }

    void start(float x, float y) {
        anim.cancel();
        cx = x;
        cy = y;
        progress = 0f;
        setVisibility(VISIBLE);
        anim.start();
    }

    void stop() {
        if (anim.isStarted()) anim.cancel();
        else clear();
    }

    private void clear() {
        progress = 1f;
        if (warp != null) warp.off(content);
        setVisibility(GONE);
    }

    private static float easeOut(float t) {
        float u = 1f - t;
        return 1f - u * u * u;
    }

    private void disc(Canvas canvas, Paint p, Shader s, float radius, float alpha) {
        m.setScale(radius, radius);
        m.postTranslate(cx, cy);
        s.setLocalMatrix(m);
        p.setAlpha((int) (255 * alpha));
        canvas.drawCircle(cx, cy, radius, p);
    }

    @Override protected void onDraw(Canvas canvas) {
        if (progress >= 1f) return;
        float ms = progress * DURATION;
        // under-display scanner flash
        float f = Math.min(1f, ms / 300f);
        disc(canvas, core, coreGrad, base * (.45f + .55f * easeOut(f)), (1f - f) * (1f - f * .3f));
        for (int i = 0; i < 3; i++) {
            float t = (ms - i * STAGGER) / RING_TIME;
            if (t <= 0f || t >= 1f) continue;
            float e = easeOut(t), r = base * (.15f + 2.65f * e), a = .85f * (1f - e), w = (6f - 5f * e) * dp;
            disc(canvas, halo, haloGrad, r * 1.18f, a * .7f);
            ring.setStrokeWidth(w * 3f);
            ring.setColor(0xFF4FDcFF);
            ring.setAlpha((int) (255 * a * .25f));
            canvas.drawCircle(cx, cy, r, ring);
            ring.setStrokeWidth(w);
            ring.setColor(0xFFEFFFFF);
            ring.setAlpha((int) (255 * a));
            canvas.drawCircle(cx, cy, r, ring);
        }
    }

    /** Android 13+: bends whatever the content view shows along the expanding edge. */
    @TargetApi(33)
    private static class Warp {
        private static final String AGSL =
                "uniform shader content;\n" +
                "uniform float2 uCenter;\n" +
                "uniform float uProgress;\n" +
                "uniform float uMaxRadius;\n" +
                "uniform float uIntensity;\n" +
                "half4 main(float2 p) {\n" +
                "  float2 d = p - uCenter;\n" +
                "  float dist = length(d);\n" +
                "  float band = uMaxRadius * 0.18;\n" +
                "  float x = dist - uProgress * uMaxRadius;\n" +
                "  float env = 1.0 - smoothstep(0.0, band, abs(x));\n" +
                "  float2 n = d / max(dist, 0.001);\n" +
                "  float wave = sin(x * (3.14159 / band)) * env;\n" +
                "  half4 c = content.eval(p - n * wave * band * 0.45 * uIntensity);\n" +
                "  float rim = env * env * env * env * uIntensity;\n" +
                "  c.rgb += half3(0.55, 0.95, 1.0) * half(rim * 0.4);\n" +
                "  return c;\n" +
                "}\n";
        private final RuntimeShader shader = new RuntimeShader(AGSL);

        void frame(View v, float cx, float cy, float progress, float maxRadius, float intensity) {
            shader.setFloatUniform("uCenter", cx, cy);
            shader.setFloatUniform("uProgress", progress);
            shader.setFloatUniform("uMaxRadius", maxRadius);
            shader.setFloatUniform("uIntensity", intensity);
            // an effect takes a snapshot of the uniforms, so it is set again each frame
            v.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "content"));
        }

        void off(View v) { v.setRenderEffect(null); }
    }
}
