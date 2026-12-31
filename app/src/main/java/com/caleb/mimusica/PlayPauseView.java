package com.caleb.mimusica;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.view.MotionEvent;
import android.view.animation.PathInterpolator;
import android.widget.ImageButton;

/**
 * Botón de reproducir/pausar copiado de BitChord (ExpandedPlayPauseMotion):
 * mismos iconos redondeados, un resorte (amortiguación 0.68, rigidez 170) que cambia entre los dos símbolos
 * encogiéndolos y apagándolos, encogerse a 0.90 al tocar (100 ms) y un disco suave de 60 dp mientras se toca.
 * El desenfoque de BitChord (solo Android 12+) no se copió.
 */
public class PlayPauseView extends ImageButton {
    static final float DAMPING = 0.68f, STIFFNESS = 170f;
    final Drawable playD, pauseD;
    final Paint circle = new Paint(Paint.ANTI_ALIAS_FLAG);
    float phase, vel;               // 0 = play, 1 = pausa
    boolean target, started;
    long last;
    float press = 1f, pressFrom = 1f, pressTo = 1f;
    long pressT0;
    float disc, discFrom, discTo;
    long discT0, discDur;
    final float d;
    static final PathInterpolator OUT_SLOW = new PathInterpolator(0f, 0f, 0.2f, 1f);   // LinearOutSlowIn

    public PlayPauseView(Context c) {
        super(c);
        d = c.getResources().getDisplayMetrics().density;
        playD = c.getDrawable(R.drawable.ic_bc_play).mutate();
        pauseD = c.getDrawable(R.drawable.ic_bc_pause).mutate();
        setBackgroundColor(Color.TRANSPARENT);
        setImageDrawable(null);
    }

    @Override
    public void setImageResource(int res) {
        if (res == R.drawable.ic_pause) setPlaying(true);
        else if (res == R.drawable.ic_play) setPlaying(false);
    }

    public void setPlaying(boolean p) {
        if (!started) {                       // primera vez: sin animación
            started = true;
            target = p;
            phase = p ? 1f : 0f;
            vel = 0f;
        } else if (p != target) {
            target = p;
            last = System.nanoTime();
        }
        invalidate();
    }

    static float smooth(float x) { x = Math.max(0f, Math.min(1f, x)); return x * x * (3f - 2f * x); }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) {
            animPress(0.90f, 100);
            animDisc(1f, 45, 0);
        } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
            animPress(1f, 100);
            animDisc(0f, 100, 85);          // se queda al menos 85 ms y se apaga en 100
        }
        return super.onTouchEvent(e);
    }

    void animPress(float to, long ms) { pressFrom = press; pressTo = to; pressT0 = System.nanoTime(); invalidate(); }

    void animDisc(float to, long ms, long delayMs) {
        discFrom = disc; discTo = to; discDur = ms; discT0 = System.nanoTime() + delayMs * 1000000L; invalidate();
    }

    @Override
    protected void onDraw(Canvas cv) {
        long now = System.nanoTime();
        boolean busy = false;
        // resorte
        float tgt = target ? 1f : 0f;
        if (Math.abs(phase - tgt) > 0.0001f || Math.abs(vel) > 0.001f) {
            float dt = Math.min(0.05f, Math.max(0f, (now - last) / 1e9f));
            last = now;
            float c = 2f * DAMPING * (float) Math.sqrt(STIFFNESS);
            int steps = Math.max(1, (int) Math.ceil(dt / 0.004f));
            float h = dt / steps;
            for (int i = 0; i < steps; i++) {
                float acc = -STIFFNESS * (phase - tgt) - c * vel;
                vel += acc * h;
                phase += vel * h;
            }
            if (Math.abs(phase - tgt) <= 0.0001f && Math.abs(vel) < 0.01f) { phase = tgt; vel = 0f; } else busy = true;
        }
        if (pressTo != press) {
            float t = (now - pressT0) / 1e8f;     // 100 ms
            if (t >= 1f) press = pressTo; else { press = pressFrom + (pressTo - pressFrom) * OUT_SLOW.getInterpolation(Math.max(0f, t)); busy = true; }
        }
        if (discTo != disc) {
            if (now < discT0) busy = true;
            else {
                float t = (now - discT0) / (discDur * 1e6f);
                if (t >= 1f) disc = discTo; else { disc = discFrom + (discTo - discFrom) * OUT_SLOW.getInterpolation(t); busy = true; }
            }
        }
        int w = getWidth(), h = getHeight();
        float cx = w / 2f, cy = h / 2f;
        float glyph = Math.min(74f * d, Math.min(w, h));
        // disco de presión
        if (disc > 0.002f) {
            float r = Math.min(60f * d, glyph * 1.7f) / 2f;
            int fill = Color.argb((int) (255 * 0.08f * disc), 255, 255, 255);
            circle.setShader(new RadialGradient(cx, cy, r, new int[]{fill, fill, fill & 0x00FFFFFF}, new float[]{0f, 0.92f, 1f}, Shader.TileMode.CLAMP));
            cv.drawCircle(cx, cy, r, circle);
        }
        cv.save();
        cv.scale(press, press, cx, cy);
        for (int k = 0; k < 2; k++) {
            boolean pause = k == 1;
            float wgt = pause ? phase : 1f - phase;
            float alpha = smooth(wgt);
            if (alpha <= 0f) continue;
            float sc = Math.max(0.35f, Math.min(1.08f, wgt));
            Drawable dr = pause ? pauseD : playD;
            int half = (int) (glyph / 2f);
            dr.setBounds((int) (cx - half), (int) (cy - half), (int) (cx + half), (int) (cy + half));
            dr.setAlpha((int) (255 * alpha));
            cv.save();
            cv.scale(sc, sc, cx, cy);
            dr.draw(cv);
            cv.restore();
        }
        cv.restore();
        if (busy) postInvalidateOnAnimation();
    }
}
