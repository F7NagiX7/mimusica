package com.caleb.mimusica;

import android.Manifest;
import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.Layout;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity implements ServiceConnection {

    static final int C_BG = 0xFF0C0C0E, C_PANEL = 0xFF17181C, C_CARD = 0xFF1C1D22, C_CHIP = 0xFF1F2025,
            C_TXT = 0xFFFFFFFF, C_MUT = 0xFF9A9CA5, C_ACC = 0xFF1ED760;
    static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT, WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    /** Un álbum o un artista con sus canciones. */
    static final class Group {
        final String name, sub;
        final ArrayList<Track> tracks = new ArrayList<>();

        Group(String name, String sub) {
            this.name = name;
            this.sub = sub;
        }
    }

    /** Imagen cuadrada: el alto siempre es igual al ancho. */
    static final class Sq extends ImageView {
        Sq(Context c) {
            super(c);
        }

        @Override
        protected void onMeasure(int w, int h) {
            super.onMeasure(w, w);
        }
    }

    final ArrayList<Track> all = new ArrayList<>(), searchRes = new ArrayList<>(), favs = new ArrayList<>();
    final HashMap<Long, Track> byId = new HashMap<>();
    final ArrayList<Group> albums = new ArrayList<>(), artists = new ArrayList<>();
    final ArrayList<Track> raw = new ArrayList<>();
    final LinkedHashMap<String, Integer> folderCount = new LinkedHashMap<>();
    final ExecutorService lyrEx = Executors.newSingleThreadExecutor();
    Lyrics.Doc lyr;
    long lyrFor = -1;
    int lyrIdx = -2, lyrCur = -1, lyrOff;
    String lyrRaw;
    boolean lyrKeep, fetching;
    /** Línea de la letra cuyo color se puede animar sin volver a medir el texto. */
    static final class LineSpan extends android.text.style.CharacterStyle {
        int color;
        float mul = 1f;            // multiplicador de opacidad (para mezclar dos posiciones de píxel sin capas)
        float lin;                 // avance lineal de la palabra/letra (0..1), sin suavizar: el barrido avanza a ritmo constante como en BitChord
        float rise, glow, glowR = 12f;          // px que sube la letra, intensidad del brillo (0..1) y su radio (fijo: cambiarlo cada cuadro se traba)

        LineSpan(int c) {
            color = c;
        }

        @Override
        public void updateDrawState(android.text.TextPaint tp) {
            tp.setColor(mul >= 0.999f ? color : ((int) (((color >>> 24) & 0xFF) * mul) << 24) | (color & 0xFFFFFF));
            if (glow > 0.01f) tp.setShadowLayer(glowR, 0f, 0f, ((int) (0xB3 * glow) << 24) | 0xFFFFFF);
        }
    }
    static final int LYR_DIM = 0x66FFFFFF, LYR_ON = 0xFFFFFFFF;

    /** Los tiempos por palabra solo se usan si caen donde suena esa línea; si no, se cae al cálculo normal. */
    boolean realOk(int i, long now) {
        if (lyr == null || lyr.ws == null || i < 0 || i >= lyr.ws.length || lyr.ws[i] == null) return false;
        long[] a = lyr.ws[i], b = lyr.we[i];
        return a.length > 0 && now >= a[0] - 2500 && now <= b[b.length - 1] + 8000;
    }

    /** Pinta letra por letra: fw[k] (0..1) es cuánto de la palabra k ya sonó; cada letra se enciende en su turno. */
    static void paintChars(LineSpan[] sp, int[] wd, int[] wi, int[] wn, float[] fw, boolean letters, float dp, float[] held) {
        ArgbEvaluator ev = new ArgbEvaluator();
        for (int c = 0; c < sp.length; c++) {
            float f = letters ? fw[wd[c]] * wn[c] - wi[c] : fw[wd[c]];
            f = Math.max(0f, Math.min(1f, f));
            sp[c].lin = f;
            f = f * f * (3f - 2f * f);
            sp[c].color = f <= 0f ? LYR_DIM : f >= 1f ? LYR_ON : (int) ev.evaluate(f, LYR_DIM, LYR_ON);
            float rf = f;
            if (held != null && held[wd[c]] > 0f) {      // con tiempos reales: la subida dura lo mismo que una nota normal, no lo que dura una nota larga
                float dur = held[wd[c]];
                float dl = letters ? dur / Math.max(1, wn[c]) : dur;
                float rt = letters ? Math.max(180f, Math.min(450f, dl)) : Math.max(250f, Math.min(700f, dl));
                rf = Math.min(1f, sp[c].lin * dl / rt);
                rf = rf * rf * (3f - 2f * rf);
            }
            sp[c].rise = dp * 2f * rf;                                                  // sube 2dp cuando le toca y se queda arriba; 0 si la opción está apagada
            boolean long_ = held != null && held[wd[c]] >= 700f;                        // solo las notas largas brillan
            float env = (float) Math.sin(Math.PI * f);
            sp[c].glowR = dp * 9f;
            sp[c].glow = 0f;                                   // sube y baja muy suave
        }
    }
    Lyrics.Doc fullFor;
    boolean fullReady;
    int fullIdx = -1;
    static final int REQ_WRITE = 77;
    Track pendT;
    TagWriter.Edits pendEd;
    static final int REQ_DELETE = 78;
    static final int REQ_FONT = 79;
    static final int REQ_IMG = 80;
    static final int REQ_STATS_OUT = 81;
    static final int REQ_STATS_IN = 82;
    Track delT;
    LinearLayout lyrLines;
    TextView lyrSub;
    ImageView lyrCover;
    ImageButton lyrHeart;
    final Handler h = new Handler(Looper.getMainLooper());
    final TextView[] chips = new TextView[4];
    final ImageView[] navIcon = new ImageView[3];
    final TextView[] navLbl = new TextView[3];

    PlayerService svc;
    String emptyText = "Leyendo tu música…";
    boolean dragging;
    int page, tab;
    static final int DEF_TINT = 0xFF1F3A33;
    int acc = C_ACC, tint = DEF_TINT;
    long themeFor = -1;
    Fade winFade, playerFade, lyrFade;
    GradientDrawable playBg;
    ValueAnimator tintAnim;
    boolean lastPl, restoreTried;
    LinearLayout artBox;
    ListView artList;
    TextView artName, artCount, artPlay, artShuf;
    ImageView artPic;
    TrackAdapter artAdapter;
    Fade artFade;
    final ArrayList<Track> artTracks = new ArrayList<>();
    String artSrc = "";
    final Random artRnd = new Random();
    final LinearInterpolator lin = new LinearInterpolator();

    FrameLayout root, pages, content;
    LinearLayout pageHome, pageSearch, pageLib, homeBox, mini, nav;
    ScrollView homeScroll, player;
    ListView musicList, searchList, libList;
    ImageButton locFab;
    int locDir = 0;
    GridView albumGrid, artistGrid;
    TrackAdapter musicAdapter, searchAdapter, libAdapter;
    GroupAdapter albumAdapter, artistAdapter;
    TextView greetTv, libInfo, libEmpty;
    EditText q;

    ImageView miniArt, pArt, nArt;
    ImageButton pMore;
    boolean artDrag;
    TextView miniTitle, miniSub, pSource, pTitle, pArtist, pCur, pDur, nTitle, nArtist;
    ImageButton miniPlay, pPlay, pShuf, pRep, pHeart;
    View miniFill, miniRest;
    LinearLayout nextCard, lyricsCard, lyrBox;
    ScrollView lyrScroll;
    TextView lyrBody, lyrTitle;
    SeekBar pSeek;

    final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            tick();
            h.postDelayed(this, 300);
        }
    };

    /* ====================== Utilidades de interfaz ====================== */

    float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    TextView tv(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        Typeface cf = Fonts.custom();
        if (cf != null) t.setTypeface(bold ? Fonts.boldFace() : cf);
        else if (bold) t.setTypeface(null, Typeface.BOLD);
        return t;
    }

    TextView one(TextView t) {
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    ImageButton ib(int res, int tint) {
        ImageButton b = new ImageButton(this);
        b.setImageResource(res);
        b.setColorFilter(tint);
        b.setBackgroundColor(0x00000000);
        b.setScaleType(ImageView.ScaleType.FIT_CENTER);
        b.setPadding(dp(10), dp(10), dp(10), dp(10));
        return b;
    }

    GradientDrawable rect(int color, int r) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(r);
        return g;
    }

    /** Curvas de movimiento suaves: arrancan rápido y frenan despacio (como las apps de Google y Apple). */
    static final android.view.animation.Interpolator EASE_OUT = new android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f);
    /** Resorte amortiguado: llega, se pasa un poquito y se asienta (en vez de una curva plana). */
    static final class Spring implements android.view.animation.Interpolator {
        final float z, w;
        Spring(float damping, float freq) { z = damping; w = freq; }
        @Override
        public float getInterpolation(float t) {
            if (t >= 1f) return 1f;
            float wd = w * (float) Math.sqrt(1 - z * z);
            return 1f - (float) (Math.exp(-z * w * t) * (Math.cos(wd * t) + z * w / wd * Math.sin(wd * t)));
        }
    }
    static final Spring SPRING = new Spring(0.72f, 11f), SPRING_SOFT = new Spring(0.82f, 9f);
    static final android.view.animation.Interpolator EASE_IN = new android.view.animation.PathInterpolator(0.3f, 0f, 0.8f, 0.15f);

    /** Aparece con un fundido y un leve deslizamiento hacia arriba. */
    void fadeIn(View v, long delay) {
        v.animate().cancel();
        v.setAlpha(0f);
        v.setTranslationY(dp(18));
        v.animate().alpha(1f).translationY(0f).setStartDelay(delay).setDuration(360)
                .setInterpolator(EASE_OUT).start();
    }

    /** Pone a un diálogo la animación de entrada y salida (aparece con zoom suave). */
    android.app.Dialog soft(android.app.Dialog d) {
        if (d.getWindow() != null) d.getWindow().setWindowAnimations(R.style.DialogAnim);
        return d;
    }

    /** Un pulso corto para confirmar un toque (play, corazón, aleatorio, repetir). */
    void pop(final View v) {
        v.animate().cancel();
        v.animate().scaleX(0.82f).scaleY(0.82f).setStartDelay(0).setDuration(70)
                .withEndAction(() -> v.animate().scaleX(1f).scaleY(1f).setDuration(420)
                        .setInterpolator(SPRING).start()).start();
    }

    /** "Vidrio" barato: blanco muy transparente con un borde fino. No desenfoca nada. */
    GradientDrawable glass(int r) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(0x1AFFFFFF);
        g.setCornerRadius(r);
        g.setStroke(dp(1), 0x2EFFFFFF);
        return g;
    }

    /** Al tocar, la vista se encoge un poquito (solo transformación: casi no cuesta). */
    void press(View v) {
        v.setOnTouchListener((vw, e) -> {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                vw.animate().scaleX(0.95f).scaleY(0.95f).setStartDelay(0).setDuration(100).setInterpolator(EASE_OUT).start();
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                vw.animate().scaleX(1f).scaleY(1f).setStartDelay(0).setDuration(380).setInterpolator(SPRING).start();
            }
            return false;
        });
    }

    /** base = color más vivo de la portada (0 si no hay). Cambia degradado y acento. */
    void applyTheme(int base) {
        if (!Store.flag(this, "tintart", true)) base = 0;
        int nt = DEF_TINT, na = C_ACC;
        if (base != 0) {
            float[] hsv = new float[3];
            Color.colorToHSV(base, hsv);
            if (hsv[1] >= 0.12f) {
                float hue = hsv[0], sat = hsv[1];
                hsv[1] = Math.min(sat, 0.75f);
                hsv[2] = 0.42f;
                nt = Color.HSVToColor(hsv);
                hsv[0] = hue;
                hsv[1] = Math.max(0.45f, Math.min(sat, 0.85f));
                hsv[2] = 0.95f;
                na = Color.HSVToColor(hsv);
            } else {
                nt = 0xFF2B2D33;
            }
        }
        acc = na;
        if (tintAnim != null) tintAnim.cancel();
        tintAnim = ValueAnimator.ofObject(new ArgbEvaluator(), tint, nt);
        tintAnim.setDuration(380);
        tintAnim.addUpdateListener(an -> {
            tint = (Integer) an.getAnimatedValue();
            winFade.setTop(tint);
            playerFade.setTop(tint);
            updatePlayerBg();
            lyrFade.setTop(tint);
            updateHeroScrim();
        });
        tintAnim.start();
        applyAccent();
    }

    GradientDrawable heroScrim;
    LinearLayout heroTop, mainCol;
    SeekBar volSeek;
    int topInset;
    boolean volDrag;

    /** El borde de abajo de la portada toma el color que el fondo tiene en esa altura, para que no se note el corte. */
    void updateHeroScrim() {
        if (heroScrim == null) return;
        DisplayMetrics m = getResources().getDisplayMetrics();
        int edge = playerDark();
        heroScrim.setColors(new int[]{edge & 0x00FFFFFF, edge});
    }

    /** Imagen cuyo borde de abajo se desvanece (deja ver el fondo desenfocado de atrás). */
    class FadeImage extends ImageView {
        boolean noFade;
        final android.graphics.Paint fp = new android.graphics.Paint();
        final android.graphics.Paint topP = new android.graphics.Paint();
        float topH;
        FadeImage(Context c) {
            super(c);
            fp.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_OUT));
        }
        @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            topH = Math.min(h * 0.2f, dp(110));
            topP.setShader(new android.graphics.LinearGradient(0, 0, 0, topH, 0x61000000, 0x00000000, android.graphics.Shader.TileMode.CLAMP));
            int n = 16;                                   // BitChord: alpha = smootherStep(t) repartido en 16 tramos, no una recta
            int[] cs = new int[n + 1];
            float[] ps = new float[n + 1];
            for (int i = 0; i <= n; i++) {
                float t = i / (float) n;
                float e = t * t * t * (t * (t * 6f - 15f) + 10f);
                cs[i] = ((int) (e * 255f + 0.5f) << 24);
                ps[i] = t;
            }
            fp.setShader(new android.graphics.LinearGradient(0, h * 0.58f, 0, h, cs, ps, android.graphics.Shader.TileMode.CLAMP));
        }
        @Override protected void onDraw(android.graphics.Canvas c) {
            if (noFade) { super.onDraw(c); return; }
            int n = c.saveLayer(0, 0, getWidth(), getHeight(), null);
            super.onDraw(c);
            c.drawRect(0, 0, getWidth(), topH, topP);          // velo suave arriba para que se lea la barra de estado
            c.drawRect(0, 0, getWidth(), getHeight(), fp);
            c.restoreToCount(n);
        }
        Bitmap cropSrc, cropOut;
        static final boolean TRIM_COVER = false;   // BitChord muestra la carátula entera (con su marco)
        /** Quita el borde (blanco / esquinas redondeadas que traen algunas carátulas): el ~7 % de cada lado, como el recorte de BitChord. */
        Bitmap trimmed(Bitmap b) {
            if (!TRIM_COVER || b == null || b.isRecycled() || b.getWidth() < 64 || b.getHeight() < 64) return b;
            if (b == cropSrc && cropOut != null && !cropOut.isRecycled()) return cropOut;
            try {
                int dx = Math.round(b.getWidth() * 0.07f), dy = Math.round(b.getHeight() * 0.07f);
                Bitmap c = Bitmap.createBitmap(b, dx, dy, b.getWidth() - 2 * dx, b.getHeight() - 2 * dy);
                cropSrc = b;
                cropOut = c;
                return c;
            } catch (Throwable e) { return b; }
        }
        @Override public void setImageBitmap(Bitmap b) {
            Bitmap t = trimmed(b);
            super.setImageBitmap(t);
            setBlur(t);
        }
        @Override public void setImageResource(int r) {
            super.setImageResource(r);
            setBlur(null);
        }
    }

    /* ===== Fondo del reproductor: desenfoque gaussiano + progresivo + degradado dinámico + superposición ===== */
    final ExecutorService blurEx = Executors.newSingleThreadExecutor();
    int blurTok = 0, heroPx = 0;
    Bitmap blurSrc, blurRes;
    com.caleb.mimusica.nowplaying.BackdropHandle meshBd;   // fondo en Compose (solo vertical); null = se usa el fondo clásico
    FrameLayout meshWrap;
    LinearLayout meshCol;
    boolean barTinted;
    android.graphics.drawable.Drawable blurDraw, bgShown;

    void setBlur(final Bitmap b) {
        if (Looper.myLooper() != Looper.getMainLooper()) { h.post(() -> setBlur(b)); return; }
        if (player == null) return;
        if (meshBd != null) {                       // fondo de malla 6x6 (Kotlin + Compose): se calcula en segundo plano
            ++blurTok;
            if (b == null || b.isRecycled()) { blurSrc = null; blurDraw = null; blurRes = null; meshBd.setArt(null, 0); return; }
            if (b == blurSrc) return;
            blurSrc = b;
            Track ct = svc == null ? null : svc.current();
            meshBd.setArt(b, ct == null ? 0 : (int) ct.id);
            return;
        }
        final int tok = ++blurTok;
        if (b == null || b.isRecycled()) { blurSrc = null; blurDraw = null; blurRes = null; tintBars(null); crossTo(playerBg, tok); return; }
        if (b == blurSrc && blurDraw != null) { tintBars(blurRes); crossTo(blurDraw, tok); return; }
        DisplayMetrics dm = getResources().getDisplayMetrics();
        final int sw = dm.widthPixels, sh = dm.heightPixels;
        final float hf = Math.min(0.8f, (heroPx > 0 ? heroPx : Math.min(sw, (int) (sh * 0.5f))) / (float) sh);
        blurEx.execute(() -> {
            Bitmap out = null;
            try {
                if (tok != blurTok || b.isRecycled()) return;
                Bitmap src = b;
                if (b.getConfig() == null || "HARDWARE".equals(b.getConfig().name())) src = b.copy(Bitmap.Config.ARGB_8888, false);
                if (src == null) return;
                int W = 90, H = Math.max(120, Math.round(W * sh / (float) sw));
                out = composeBg(src, W, H, hf);
            } catch (Throwable e) { out = null; }
            final Bitmap res = out;
            h.post(() -> {
                if (tok != blurTok) return;
                if (res == null) { tintBars(null); crossTo(playerBg, tok); return; }
                android.graphics.drawable.BitmapDrawable bd = new android.graphics.drawable.BitmapDrawable(getResources(), res);
                bd.setFilterBitmap(true);
                bd.setDither(true);
                bd.setGravity(Gravity.FILL);
                blurSrc = b;
                blurDraw = bd;
                blurRes = res;
                tintBars(res);
                crossTo(bd, tok);
            });
        });
    }

    float landArtTarget = 1f;
    int navNow = -1;

    /** Pinta la barra de navegación del teléfono con el color de abajo del fondo (vertical, con el reproductor abierto). */
    void navTint(Bitmap pv) {
        if (true) return;   // pedido de Caleb: la barra de navegación ya no se pinta de colores
        if (meshBd == null || land() || !playerOpen()) return;
        int c = C_BG;
        if (pv != null && !pv.isRecycled()) {
            int w = pv.getWidth(), y = pv.getHeight() - 1, r = 0, g = 0, b = 0;
            for (int x = 0; x < w; x++) { int p = pv.getPixel(x, y); r += (p >> 16) & 0xFF; g += (p >> 8) & 0xFF; b += p & 0xFF; }
            c = 0xFF000000 | ((r / w) << 16) | ((g / w) << 8) | (b / w);
        }
        setNavColor(c);
    }

    void setNavColor(int to) {
        if (true) { getWindow().setNavigationBarColor(0x00000000); return; }
        final int from = navNow == -1 ? C_BG : navNow;
        navNow = to;
        if (from == to) { getWindow().setNavigationBarColor(to); return; }
        android.animation.ValueAnimator va = android.animation.ValueAnimator.ofObject(new android.animation.ArgbEvaluator(), from, to);
        va.setDuration(500);
        va.addUpdateListener(a -> getWindow().setNavigationBarColor((Integer) a.getAnimatedValue()));
        va.start();
    }

    /**
     * Deslizar la portada hacia los lados cambia de canción (como BitChord): sigue al dedo, y al soltar o cambia
     * (sale, y la nueva entra desde el otro lado) o vuelve a su sitio con un pequeño rebote.
     */
    void swipeArt(final View v) {
        final float[] st = new float[2];
        final boolean[] drag = {false};
        final int slop = android.view.ViewConfiguration.get(this).getScaledTouchSlop();
        final android.view.VelocityTracker[] vt = {null};
        v.setOnTouchListener((vw, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    st[0] = e.getRawX(); st[1] = e.getRawY(); drag[0] = false;
                    if (vt[0] != null) vt[0].recycle();
                    vt[0] = android.view.VelocityTracker.obtain();
                    vt[0].addMovement(e);
                    return false;
                case MotionEvent.ACTION_MOVE: {
                    if (vt[0] != null) vt[0].addMovement(e);
                    float dx = e.getRawX() - st[0], dy = e.getRawY() - st[1];
                    if (!drag[0] && Math.abs(dx) > slop * 2 && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                        drag[0] = true;
                        vw.cancelLongPress();
                        if (vw.getParent() != null) vw.getParent().requestDisallowInterceptTouchEvent(true);
                        vw.animate().cancel();
                    }
                    if (drag[0]) {
                        vw.setTranslationX(dx * 0.6f);
                        vw.setAlpha(1f - Math.min(0.5f, Math.abs(dx) / (vw.getWidth() * 1.5f)));
                        return true;
                    }
                    return false;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    if (!drag[0]) { if (vt[0] != null) { vt[0].recycle(); vt[0] = null; } return false; }
                    drag[0] = false;
                    float dx = e.getRawX() - st[0];
                    float vx = 0;
                    if (vt[0] != null) { vt[0].addMovement(e); vt[0].computeCurrentVelocity(1000); vx = vt[0].getXVelocity(); vt[0].recycle(); vt[0] = null; }
                    boolean go = e.getActionMasked() == MotionEvent.ACTION_UP && svc != null
                            && (Math.abs(dx) > vw.getWidth() * 0.22f || Math.abs(vx) > 1100f)
                            && (dx != 0) && (Math.signum(vx) == Math.signum(dx) || Math.abs(dx) > vw.getWidth() * 0.22f);
                    if (!go) {
                        vw.animate().translationX(0).alpha(1f).setDuration(380)
                                .setInterpolator(new android.view.animation.OvershootInterpolator(1.6f)).start();
                        return true;
                    }
                    final int dir = dx < 0 ? 1 : -1;               // izquierda = siguiente, derecha = anterior
                    vw.animate().translationX(-dir * vw.getWidth() * 0.35f).alpha(0f).setDuration(140)
                            .setInterpolator(new android.view.animation.AccelerateInterpolator())
                            .withEndAction(() -> {
                                if (svc == null) return;
                                if (dir > 0) svc.next(false); else svc.prev();
                                vw.setTranslationX(dir * vw.getWidth() * 0.18f);
                                vw.animate().translationX(0).alpha(1f).setDuration(380)
                                        .setInterpolator(new android.view.animation.OvershootInterpolator(1.2f)).start();
                            }).start();
                    return true;
                }
            }
            return false;
        });
    }

    /** Horizontal (como BitChord): la portada se encoge a 0.88 al pausar y vuelve a 1 al reproducir (500 ms, curva ease-out cúbica). */
    void landArtScale(boolean playing) {
        if (!land() || pArt == null) return;
        float tgt = !playing ? 0.88f : artDrag ? 0.94f : 1f;
        if (tgt == landArtTarget) return;
        landArtTarget = tgt;
        pArt.animate().cancel();
        pArt.animate().scaleX(tgt).scaleY(tgt).setStartDelay(0).setDuration(500)
                .setInterpolator(new android.view.animation.PathInterpolator(0.215f, 0.61f, 0.355f, 1f)).start();
    }

    /** Fracción del alto del fondo donde termina la portada (empieza la malla). */
    float seamFrac() {
        int H = meshWrap != null && meshWrap.getHeight() > 0 ? meshWrap.getHeight() : getResources().getDisplayMetrics().heightPixels;
        return heroPx / (float) Math.max(1, H);
    }

    /** Posición vertical (0..1) de una vista dentro del reproductor; si aún no tiene medidas, la de reserva. */
    float barFrac(View v, float fallback) {
        try {
            if (v == null || player == null || v.getHeight() == 0 || player.getHeight() == 0) return fallback;
            int[] a = new int[2], b = new int[2];
            v.getLocationInWindow(a);
            player.getLocationInWindow(b);
            float f = (a[1] - b[1] + v.getHeight() / 2f) / player.getHeight();
            return f > 0f && f < 1f ? f : fallback;
        } catch (Throwable e) { return fallback; }
    }

    /**
     * Las barras toman el color del fondo que tienen detrás (como en BitChord): se lee la fila del fondo a la altura de
     * cada barra, se aclara y se baja un poco el color. Sin fondo de carátula vuelven a blanco.
     */
    void tintBars(Bitmap bm) {
        if (seekFill == null || volFill == null) return;
        if (bm == null || bm.isRecycled()) {
            barTinted = false;
            seekFill.setColor(pale());
            volFill.setColor(pale());
            return;
        }
        barTinted = true;
        tintOne(seekFill, bm, barFrac(pSeek, 0.645f));
        tintOne(volFill, bm, barFrac(volSeek, 0.886f));
    }

    void tintOne(GradientDrawable g, Bitmap bm, float yf) {
        int W = bm.getWidth(), H = bm.getHeight();
        int y = Math.max(0, Math.min(H - 1, Math.round(yf * (H - 1))));
        final int n = 8;
        int[] cs = new int[n];
        float[] hsv = new float[3];
        for (int i = 0; i < n; i++) {
            int x = Math.round(i * (W - 1) / (n - 1f)), r = 0, gg = 0, bb = 0, k = 0;
            for (int dx = -3; dx <= 3; dx++) {
                int px = bm.getPixel(Math.max(0, Math.min(W - 1, x + dx)), y);
                r += (px >> 16) & 255; gg += (px >> 8) & 255; bb += px & 255; k++;
            }
            Color.colorToHSV(0xFF000000 | ((r / k) << 16) | ((gg / k) << 8) | (bb / k), hsv);
            hsv[1] *= 0.6f;
            hsv[2] = Math.min(0.95f, 0.55f + 1.4f * hsv[2]);
            cs[i] = (Color.HSVToColor(hsv) & 0x00FFFFFF) | 0xF2000000;
        }
        g.setOrientation(GradientDrawable.Orientation.LEFT_RIGHT);
        g.setColors(cs);
    }

    /** Cambio suave de fondo (fundido de 450 ms); después se aplana para no encadenar transiciones. */
    void crossTo(final android.graphics.drawable.Drawable nd, int tok) {
        if (player == null || nd == null) return;
        android.graphics.drawable.Drawable cur = bgShown != null ? bgShown : player.getBackground();
        if (cur == nd) { player.setBackground(nd); return; }
        bgShown = nd;
        if (cur == null || !player.isShown()) { player.setBackground(nd); return; }
        android.graphics.drawable.TransitionDrawable td = new android.graphics.drawable.TransitionDrawable(new android.graphics.drawable.Drawable[]{cur, nd});
        player.setBackground(td);
        td.startTransition(450);
        h.postDelayed(() -> { if (bgShown == nd && player != null) player.setBackground(nd); }, 520);
    }

    static float smooth(float t) { t = Math.max(0f, Math.min(1f, t)); return t * t * (3 - 2 * t); }

    static int mix(int a, int b, float t) {
        int ar = (a >> 16) & 255, ag = (a >> 8) & 255, ab = a & 255;
        int br = (b >> 16) & 255, bg = (b >> 8) & 255, bb = b & 255;
        return 0xFF000000 | ((int) (ar + (br - ar) * t) << 16) | ((int) (ag + (bg - ag) * t) << 8) | (int) (ab + (bb - ab) * t);
    }

    /**
     * Fondo: la carátula (recortada al ancho de la pantalla), repetida hacia abajo como reflejo (espejo),
     * muy desenfocada y un poco oscurecida. Parámetros calibrados contra la captura de BitChord
     * (reflejo en ~53 % del alto, desenfoque ≈ 15 % del ancho, brillo ×0.7).
     * Se hace en un bitmap pequeño que se estira con filtro, así que sale suave y barato.
     */
    static Bitmap composeBg(Bitmap cover, int W, int H, float hf) {
        int h0 = Math.max(8, Math.round(H * 0.465f));   // plano del reflejo ≈ borde de abajo de la portada
        int cw = cover.getWidth(), chh = cover.getHeight();
        float sc = Math.max(W / (float) cw, h0 / (float) chh);
        int rw = Math.max(1, Math.round(W / sc)), rh = Math.max(1, Math.round(h0 / sc));
        int rx = Math.max(0, (cw - rw) / 2), ry = Math.max(0, (chh - rh) / 2);
        Bitmap cr = Bitmap.createBitmap(W, h0, Bitmap.Config.ARGB_8888);
        android.graphics.Paint fp = new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG);
        android.graphics.ColorMatrix cmx = new android.graphics.ColorMatrix();
        // carátulas oscuras: colores más vivos (como las de BitChord); claras: sin subir nada
        Bitmap tiny = Bitmap.createScaledBitmap(cover, 8, 8, true);
        int[] tp = new int[64];
        tiny.getPixels(tp, 0, 8, 0, 0, 8, 8);
        float avgLum = 0;
        for (int q : tp) avgLum += 0.299f * ((q >> 16) & 255) + 0.587f * ((q >> 8) & 255) + 0.114f * (q & 255);
        avgLum /= 64f;
        cmx.setSaturation(avgLum < 75f ? 1.5f : 1.0f);
        fp.setColorFilter(new android.graphics.ColorMatrixColorFilter(cmx));
        new android.graphics.Canvas(cr).drawBitmap(cover,
                new android.graphics.Rect(rx, ry, Math.min(cw, rx + rw), Math.min(chh, ry + rh)),
                new android.graphics.Rect(0, 0, W, h0),
                fp);
        int[] crp = new int[W * h0];
        cr.getPixels(crp, 0, W, 0, 0, W, h0);
        int[] px = new int[W * H];
        for (int y = 0; y < H; y++) {
            int t = y % (2 * h0);
            int sy = t < h0 ? t : 2 * h0 - 1 - t;
            System.arraycopy(crp, sy * W, px, y * W, W);
        }
        for (int k = 0; k < 3; k++) { boxBlur(px, W, H, 8, true); boxBlur(px, W, H, 8, false); }
        java.util.Random rnd = new java.util.Random(7);
        for (int i = 0; i < px.length; i++) {
            float k = 1.18f - 0.23f * ((i / W) / (float) (H - 1));   // más claro bajo la portada, más oscuro abajo
            int c = px[i];
            float rf = ((c >> 16) & 255) * k, gf = ((c >> 8) & 255) * k, bf = (c & 255) * k;
            // las carátulas blancas no pueden dar un fondo blanco (se perderían los controles blancos):
            // a partir de cierto brillo se comprime, igual que BitChord limita la luminosidad de sus colores
            float lum = 0.299f * rf + 0.587f * gf + 0.114f * bf;
            if (lum > 130f) {
                float f = (130f + (lum - 130f) * 0.22f) / lum;
                rf *= f; gf *= f; bf *= f;
            }
            int r = (int) rf + rnd.nextInt(3) - 1;
            int g = (int) gf + rnd.nextInt(3) - 1;
            int b = (int) bf + rnd.nextInt(3) - 1;
            px[i] = 0xFF000000 | (Math.max(0, Math.min(255, r)) << 16) | (Math.max(0, Math.min(255, g)) << 8) | Math.max(0, Math.min(255, b));
        }
        Bitmap res = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        res.setPixels(px, 0, W, 0, 0, W, H);
        return res;
    }

    /** Desenfoque de caja en una dirección sobre una imagen w×h. */
    static void boxBlur(int[] px, int w, int hh, int r, boolean horiz) {
        int n = horiz ? w : hh, lines = horiz ? hh : w;
        int[] out = new int[n];
        int c = 2 * r + 1;
        for (int line = 0; line < lines; line++) {
            int a = 0, rr = 0, g = 0, bl = 0;
            for (int d = -r; d <= r; d++) {
                int k = Math.max(0, Math.min(n - 1, d));
                int v = horiz ? px[line * w + k] : px[k * w + line];
                a += v >>> 24; rr += (v >> 16) & 255; g += (v >> 8) & 255; bl += v & 255;
            }
            for (int i = 0; i < n; i++) {
                out[i] = ((a / c) << 24) | ((rr / c) << 16) | ((g / c) << 8) | (bl / c);
                int kin = Math.min(n - 1, i + r + 1), kout = Math.max(0, i - r);
                int vi = horiz ? px[line * w + kin] : px[kin * w + line];
                int vo = horiz ? px[line * w + kout] : px[kout * w + line];
                a += (vi >>> 24) - (vo >>> 24);
                rr += ((vi >> 16) & 255) - ((vo >> 16) & 255);
                g += ((vi >> 8) & 255) - ((vo >> 8) & 255);
                bl += (vi & 255) - (vo & 255);
            }
            for (int i = 0; i < n; i++) {
                if (horiz) px[line * w + i] = out[i]; else px[i * w + line] = out[i];
            }
        }
    }

    int pale() { return 0xEBFFFFFF; }   // blanco al 92 %: deja ver el color del fondo, como la barra de BitChord

    GradientDrawable playerBg;
    GradientDrawable seekFill, volFill, lastFill;
    ImageView volLo, volHi;

    /** Color oscuro del fondo del reproductor (el de la carátula, apagado). */
    int playerDark() {
        float[] h = new float[3];
        Color.colorToHSV(tint, h);
        h[1] = Math.min(1f, h[1] * 0.95f);
        h[2] = Math.min(0.30f, h[2] * 0.42f);
        return Color.HSVToColor(h);
    }

    /** Fondo: oscuro arriba (donde se funde la portada) y con otro tono de la carátula abajo. */
    void updatePlayerBg() {
        if (playerBg == null) return;
        float[] h = new float[3];
        Color.colorToHSV(tint, h);
        h[0] = (h[0] + 50f) % 360f;
        h[1] = Math.max(0.35f, Math.min(0.8f, h[1] + 0.1f));
        h[2] = 0.50f;
        int d = playerDark();
        playerBg.setColors(new int[]{d, d, Color.HSVToColor(h)});
    }

    /** Barra redondeada y gruesa: fondo claro y relleno sólido. */
    android.graphics.drawable.LayerDrawable barDrawable(int h, int fill) {
        GradientDrawable bgD = new GradientDrawable();
        bgD.setColor(0x42FFFFFF);                  // 26 %
        bgD.setCornerRadius(dp(40));
        bgD.setSize(-1, h);
        GradientDrawable fg = new GradientDrawable();
        fg.setColor(fill);
        fg.setCornerRadius(dp(40));
        fg.setSize(-1, h);
        lastFill = fg;
        android.graphics.drawable.ClipDrawable clip =
                new android.graphics.drawable.ClipDrawable(fg, Gravity.START, android.graphics.drawable.ClipDrawable.HORIZONTAL);
        android.graphics.drawable.LayerDrawable ld =
                new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{bgD, clip});
        ld.setId(0, android.R.id.background);
        ld.setId(1, android.R.id.progress);
        if (Build.VERSION.SDK_INT >= 23) {   // en Android 5.1 las capas se ajustan solas a la altura de la barra
            for (int i = 0; i < 2; i++) {
                ld.setLayerHeight(i, h);
                ld.setLayerGravity(i, Gravity.CENTER_VERTICAL | Gravity.FILL_HORIZONTAL);
            }
        }
        return ld;
    }

    /** La barra se engorda bajo el dedo y vuelve con un rebote suave, como la de BitChord (sin círculo). */
    void growBar(final SeekBar sb, int fromDp, int toDp) {
        if (Build.VERSION.SDK_INT < 23 || sb == null || !(sb.getProgressDrawable() instanceof android.graphics.drawable.LayerDrawable)) return;
        final android.graphics.drawable.LayerDrawable ld = (android.graphics.drawable.LayerDrawable) sb.getProgressDrawable();
        android.animation.ValueAnimator va = android.animation.ValueAnimator.ofInt(dp(fromDp), dp(toDp));
        va.setDuration(260);
        va.setInterpolator(new android.view.animation.OvershootInterpolator(1.6f));
        va.addUpdateListener(a -> {
            int hh = (Integer) a.getAnimatedValue();
            for (int i = 0; i < 2; i++) ld.setLayerHeight(i, Math.max(dp(2), hh));
            sb.invalidate();
        });
        va.start();
    }

    /** Pone la barra de volumen según el volumen real del teléfono. */
    void syncVolume() {
        if (volSeek == null || volDrag) return;
        android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
        if (am == null) return;
        int mx = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC);
        if (volSeek.getMax() != mx) volSeek.setMax(mx);
        volSeek.setProgress(am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC));
    }

    /** La app dibuja bajo la barra de estado: este es el espacio que hay que dejar arriba en cada pantalla. */
    void applyTopInset(int t) {
        topInset = t;
        if (mainCol != null) mainCol.setPadding(0, t, 0, 0);
        if (heroTop != null) heroTop.setPadding(dp(16), t + dp(10), dp(16), dp(10));
        if (lyrBox != null) lyrBox.setPadding(0, t, 0, 0);
        if (land() && player != null) {
            if (meshCol != null && meshCol.getLayoutParams() instanceof FrameLayout.LayoutParams) {   // con el fondo de Compose el margen va en el contenido, y el fondo cubre toda la pantalla
                ((FrameLayout.LayoutParams) meshCol.getLayoutParams()).topMargin = t;
                meshCol.requestLayout();
            } else player.setPadding(0, t, player.getPaddingRight(), 0);
        }
    }

    GradientDrawable nextTint;

    void applyAccent() {
        if (playBg == null) return;
        if (nextTint != null) nextTint.setColor((acc & 0xFFFFFF) | 0x4D000000);
        playBg.setColor(acc);
        miniFill.setBackgroundColor(acc);
        if (!barTinted) {
            if (seekFill != null) seekFill.setColor(pale());
            if (volFill != null) volFill.setColor(pale());
        }
        if (pCur != null) {
            pCur.setTextColor(0xD9FFFFFF);
            pDur.setTextColor(0xD9FFFFFF);
            volLo.setColorFilter(0xE6FFFFFF);
            volHi.setColorFilter(0xE6FFFFFF);
        }
        if (svc != null) {
            Track t = svc.current();
            if (t != null) refreshHeart(t);
            pShuf.setColorFilter(svc.shuffle ? acc : 0xCCFFFFFF);
            pRep.setColorFilter(svc.repeat > 0 ? acc : 0xCCFFFFFF);
        }
        musicAdapter.notifyDataSetChanged();
        searchAdapter.notifyDataSetChanged();
        libAdapter.notifyDataSetChanged();
    }

    void round(View v, final int r) {
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View vw, Outline o) {
                o.setRoundRect(0, 0, vw.getWidth(), vw.getHeight(), r);
            }
        });
        v.setClipToOutline(true);
    }

    void makeCircle(View v) {
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View vw, Outline o) {
                o.setOval(0, 0, vw.getWidth(), vw.getHeight());
            }
        });
        v.setClipToOutline(true);
    }

    ListView listView(BaseAdapter a) {
        ListView l = new ListView(this);
        l.setDivider(null);
        l.setSelector(android.R.color.transparent);
        l.setAdapter(a);
        l.setFastScrollEnabled(true);
        return l;
    }

    GridView grid(BaseAdapter a, int cols) {
        GridView g = new GridView(this);
        g.setNumColumns(cols);
        g.setHorizontalSpacing(dp(12));
        g.setVerticalSpacing(dp(16));
        g.setPadding(dp(16), dp(8), dp(16), dp(8));
        g.setClipToPadding(false);
        g.setSelector(android.R.color.transparent);
        g.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        g.setAdapter(a);
        return g;
    }

    static String fmt(int ms) {
        int s = Math.max(ms, 0) / 1000;
        return (s / 60) + ":" + (s % 60 < 10 ? "0" : "") + (s % 60);
    }

    String greeting() {
        int hr = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        if (hr >= 6 && hr < 12) return "Buenos días";
        if (hr >= 12 && hr < 20) return "Buenas tardes";
        return "Buenas noches";
    }

    long dayKey() {
        Calendar c = Calendar.getInstance();
        return c.get(Calendar.YEAR) * 1000L + c.get(Calendar.DAY_OF_YEAR);
    }

    /* ====================== Adaptadores ====================== */

    class TrackAdapter extends BaseAdapter {
        final ArrayList<Track> d;

        TrackAdapter(ArrayList<Track> d) {
            this.d = d;
        }

        @Override public int getCount() { return d.size(); }
        @Override public Object getItem(int i) { return d.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int i, View v, ViewGroup parent) {
            if (v == null) {
                LinearLayout r = new LinearLayout(MainActivity.this);
                r.setGravity(Gravity.CENTER_VERTICAL);
                r.setPadding(dp(16), dp(7), dp(16), dp(7));
                ImageView iv = new ImageView(MainActivity.this);
                round(iv, dp(8));
                r.addView(iv, new LinearLayout.LayoutParams(dp(50), dp(50)));
                LinearLayout col = new LinearLayout(MainActivity.this);
                col.setOrientation(LinearLayout.VERTICAL);
                TextView a = one(tv("", 15, C_TXT, false));
                TextView b = one(tv("", 12, C_MUT, false));
                col.addView(a);
                col.addView(b);
                LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, WRAP, 1f);
                cp.leftMargin = dp(12);
                cp.rightMargin = dp(8);
                r.addView(col, cp);
                TextView du = tv("", 12, C_MUT, false);
                r.addView(du);
                r.setTag(new View[]{iv, a, b, du});
                press(r);
                if (i < 14) fadeIn(r, 30L * i);
                v = r;
            }
            View[] w = (View[]) v.getTag();
            Track t = d.get(i);
            Track cur = svc == null ? null : svc.current();
            Art.bind(MainActivity.this, (ImageView) w[0], t, 128);
            ((TextView) w[1]).setText(t.title);
            ((TextView) w[1]).setTextColor(cur != null && cur.id == t.id ? acc : C_TXT);
            ((TextView) w[2]).setText(t.album.isEmpty() ? t.artist : t.artist + " · " + t.album);
            ((TextView) w[3]).setText(fmt((int) t.duration));
            return v;
        }
    }

    class GroupAdapter extends BaseAdapter {
        final ArrayList<Group> d;
        final boolean circular;

        GroupAdapter(ArrayList<Group> d, boolean circular) {
            this.d = d;
            this.circular = circular;
        }

        @Override public int getCount() { return d.size(); }
        @Override public Object getItem(int i) { return d.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int i, View v, ViewGroup parent) {
            if (v == null) {
                LinearLayout c = new LinearLayout(MainActivity.this);
                c.setOrientation(LinearLayout.VERTICAL);
                Sq iv = new Sq(MainActivity.this);
                if (circular) makeCircle(iv);
                else round(iv, dp(14));
                c.addView(iv, new LinearLayout.LayoutParams(MATCH, WRAP));
                TextView a = one(tv("", 13, C_TXT, true));
                TextView b = one(tv("", 11, C_MUT, false));
                if (circular) {
                    a.setGravity(Gravity.CENTER);
                    b.setGravity(Gravity.CENTER);
                }
                LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(MATCH, WRAP);
                ap.topMargin = dp(6);
                c.addView(a, ap);
                c.addView(b, new LinearLayout.LayoutParams(MATCH, WRAP));
                c.setTag(new View[]{iv, a, b});
                press(c);
                if (i < 14) fadeIn(c, 30L * i);
                v = c;
            }
            View[] w = (View[]) v.getTag();
            Group g = d.get(i);
            if (circular) Art.bindArtist(MainActivity.this, (ImageView) w[0], g.name, g.tracks.get(0), 320);
            else Art.bind(MainActivity.this, (ImageView) w[0], g.tracks.get(0), 320);
            ((TextView) w[1]).setText(g.name);
            int n = g.tracks.size();
            ((TextView) w[2]).setText(circular ? n + (n == 1 ? " canción" : " canciones") : g.sub);
            return v;
        }
    }

    /* ====================== Construcción de pantallas ====================== */

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        reopenPlayer = saved != null && saved.getBoolean("po", false);
        Fonts.load(this);
        winFade = new Fade(tint, C_BG, 0.6f);
        playerFade = new Fade(tint, C_BG, 0.65f);
        lyrFade = new Fade(tint, C_BG, 1f);
        getWindow().setBackgroundDrawable(winFade);
        getWindow().setStatusBarColor(0x00000000);
        getWindow().setNavigationBarColor(0x00000000);   // fondo invisible: se ven solo los tres botones
        if (Build.VERSION.SDK_INT >= 29) getWindow().setNavigationBarContrastEnforced(false);

        root = new FrameLayout(this);
        root.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        root.setOnApplyWindowInsetsListener((v, ins) -> {
            applyTopInset(ins.getSystemWindowInsetTop());
            return ins;
        });

        LinearLayout main = new LinearLayout(this);
        mainCol = main;
        main.setOrientation(LinearLayout.VERTICAL);
        pages = new FrameLayout(this);
        buildHome();
        buildSearch();
        buildLib();
        buildArtist();
        buildPlaylist();
        pages.addView(pageHome, new FrameLayout.LayoutParams(MATCH, MATCH));
        pages.addView(pageSearch, new FrameLayout.LayoutParams(MATCH, MATCH));
        pages.addView(pageLib, new FrameLayout.LayoutParams(MATCH, MATCH));
        pages.addView(artBox, new FrameLayout.LayoutParams(MATCH, MATCH));
        pages.addView(plBox, new FrameLayout.LayoutParams(MATCH, MATCH));
        main.addView(pages, new LinearLayout.LayoutParams(MATCH, 0, 1f));
        buildMini();
        main.addView(mini);
        buildNav();
        LinearLayout.LayoutParams navp = new LinearLayout.LayoutParams(MATCH, WRAP);
        navp.setMargins(dp(12), dp(4), dp(12), dp(8));
        main.addView(nav, navp);
        root.addView(main, new FrameLayout.LayoutParams(MATCH, MATCH));

        buildPlayer();
        root.addView(player, new FrameLayout.LayoutParams(MATCH, MATCH));
        player.setVisibility(View.GONE);
        buildLyricsFull();
        applyTopInset(topInset);
        if (land()) {
            FrameLayout.LayoutParams lbp = new FrameLayout.LayoutParams(getResources().getDisplayMetrics().widthPixels - landPane(), MATCH);
            lbp.gravity = Gravity.END;
            root.addView(lyrBox, lbp);
            landX = tv("✕", 20, 0xCCFFFFFF, true);
            landX.setPadding(dp(14), dp(8), dp(14), dp(8));
            landX.setOnClickListener(v -> closePlayer());
            landX.setVisibility(View.GONE);
            FrameLayout.LayoutParams xp = new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP | Gravity.START);
            root.addView(landX, xp);
        } else root.addView(lyrBox, new FrameLayout.LayoutParams(MATCH, MATCH));

        setContentView(root);
        if (saved == null) {                       // al abrir la app: aparece con un fundido y un zoom suave
            root.setAlpha(0f);
            root.setScaleX(1.045f);
            root.setScaleY(1.045f);
            root.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(60).setDuration(520)
                    .setInterpolator(EASE_OUT).start();
        }
        showPage(0);
        showTab(0);

        bindService(new Intent(this, PlayerService.class), this, BIND_AUTO_CREATE);
        ask();
    }

    /** Lleva la lista a la canción que está sonando, sin abrir el reproductor. */
    void locateCurrent() {
        Track cur = svc == null ? null : svc.current();
        if (cur == null) {
            Toast.makeText(this, "No hay nada sonando", Toast.LENGTH_SHORT).show();
            return;
        }
        int at = -1;
        for (int i = 0; i < all.size(); i++) if (all.get(i).id == cur.id) { at = i; break; }
        if (at < 0) {
            Toast.makeText(this, "Esa canción no está en tu lista", Toast.LENGTH_SHORT).show();
            return;
        }
        final int pos = at;
        int first = musicList.getFirstVisiblePosition();
        if (Math.abs(pos - first) > 25) musicList.setSelectionFromTop(Math.max(0, pos > first ? pos - 12 : pos + 12), 0);   // si está muy lejos, primero se acerca de golpe y luego se desliza
        musicList.post(() -> musicList.smoothScrollToPositionFromTop(pos, dp(90), 350));
    }

    /** Como en Namida: el botón solo aparece cuando la canción que suena quedó fuera de la pantalla; la flecha dice hacia dónde está. */
    void updateLocate() {
        if (locFab == null || musicList == null) return;
        Track cur = svc == null ? null : svc.current();
        int dir = 0;
        if (cur != null && musicList.getVisibility() == View.VISIBLE && playerOpen() == false) {
            int at = -1;
            for (int i = 0; i < all.size(); i++) if (all.get(i).id == cur.id) { at = i; break; }
            if (at >= 0) {
                int f = musicList.getFirstVisiblePosition(), l = musicList.getLastVisiblePosition();
                if (at < f) dir = -1;       // está más arriba
                else if (at > l) dir = 1;   // está más abajo
            }
        }
        if (dir == locDir) return;
        locDir = dir;
        if (dir == 0) {
            locFab.animate().alpha(0f).scaleX(0.8f).scaleY(0.8f).setDuration(160).withEndAction(() -> {
                if (locDir == 0) locFab.setVisibility(View.GONE);
            }).start();
        } else {
            if (locFab.getVisibility() != View.VISIBLE) {
                locFab.setScaleX(0.8f);
                locFab.setScaleY(0.8f);
                locFab.setVisibility(View.VISIBLE);
            }
            locFab.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(180).start();
        }
    }

    void buildHome() {
        pageHome = new LinearLayout(this);
        pageHome.setOrientation(LinearLayout.VERTICAL);

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(16), 0, dp(6), 0);
        LinearLayout tb = new LinearLayout(this);
        tb.setOrientation(LinearLayout.VERTICAL);
        head.addView(tb, new LinearLayout.LayoutParams(0, WRAP, 1f));
        ImageButton bRef = ib(R.drawable.ic_refresh, C_TXT);
        bRef.setOnClickListener(v -> ask());
        ImageButton bSearch = ib(R.drawable.ic_search, C_TXT);
        bSearch.setOnClickListener(v -> showPage(1));
        ImageButton bFolder = ib(R.drawable.ic_folder, C_TXT);
        bFolder.setOnClickListener(v -> pickFolders());
        ImageButton bSet = ib(R.drawable.ic_settings, C_TXT);
        bSet.setOnClickListener(v -> showSettings());
        head.addView(bFolder, new LinearLayout.LayoutParams(dp(40), dp(40)));
        head.addView(bSet, new LinearLayout.LayoutParams(dp(40), dp(40)));
        head.addView(bRef, new LinearLayout.LayoutParams(dp(40), dp(40)));
        head.addView(bSearch, new LinearLayout.LayoutParams(dp(40), dp(40)));
        pageHome.addView(head);

        greetTv = tv(greeting(), 30, C_TXT, true);
        greetTv.setPadding(dp(16), dp(0), dp(16), 0);
        pageHome.addView(greetTv);
        TextView sub = tv("Que la música te acompañe hoy.", 14, C_MUT, false);
        sub.setPadding(dp(16), dp(2), dp(16), dp(12));
        pageHome.addView(sub);

        HorizontalScrollView cs = new HorizontalScrollView(this);
        cs.setHorizontalScrollBarEnabled(false);
        LinearLayout cr = new LinearLayout(this);
        cr.setPadding(dp(16), 0, dp(8), dp(6));
        String[] names = {"Inicio", "Música", "Álbumes", "Artistas"};
        for (int i = 0; i < 4; i++) {
            final int ti = i;
            TextView c = tv(names[i], 14, C_TXT, false);
            c.setPadding(dp(18), dp(9), dp(18), dp(9));
            c.setOnClickListener(v -> showTab(ti));
            press(c);
            chips[i] = c;
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(WRAP, WRAP);
            cp.rightMargin = dp(8);
            cr.addView(c, cp);
        }
        cs.addView(cr);
        pageHome.addView(cs);

        content = new FrameLayout(this);
        homeScroll = new ScrollView(this);
        homeScroll.setVerticalScrollBarEnabled(false);
        homeBox = new LinearLayout(this);
        homeBox.setOrientation(LinearLayout.VERTICAL);
        homeBox.setPadding(0, 0, 0, dp(16));
        homeScroll.addView(homeBox);

        musicAdapter = new TrackAdapter(all);
        musicList = listView(musicAdapter);
        musicList.setOnItemClickListener((p, v, pos, id) -> playList(all, pos, "Mi música"));
        musicList.setOnItemLongClickListener((p, v, pos, id) -> {
            if (pos >= 0 && pos < all.size()) showTrackMenu(all.get(pos));
            return true;
        });
        albumAdapter = new GroupAdapter(albums, false);
        albumGrid = grid(albumAdapter, 2);
        albumGrid.setOnItemClickListener((p, v, pos, id) -> playGroup(albums.get(pos)));
        artistAdapter = new GroupAdapter(artists, true);
        artistGrid = grid(artistAdapter, 3);
        artistGrid.setOnItemClickListener((p, v, pos, id) -> openArtist(artists.get(pos)));

        content.addView(homeScroll, new FrameLayout.LayoutParams(MATCH, MATCH));
        content.addView(musicList, new FrameLayout.LayoutParams(MATCH, MATCH));
        locFab = ib(R.drawable.ic_locate, 0xFFFFFFFF);
        android.graphics.drawable.GradientDrawable fg = new android.graphics.drawable.GradientDrawable();
        fg.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
        fg.setCornerRadius(dp(18));
        fg.setColor(0xE6221E1D);
        fg.setStroke(dp(1), 0x40FFFFFF);
        locFab.setBackground(fg);
        locFab.setElevation(dp(6));
        locFab.setAlpha(0f);
        locFab.setVisibility(View.GONE);
        locFab.setOnClickListener(v -> locateCurrent());
        FrameLayout.LayoutParams lfp = new FrameLayout.LayoutParams(dp(52), dp(52), Gravity.BOTTOM | Gravity.END);
        lfp.rightMargin = dp(14);
        lfp.bottomMargin = dp(14);
        content.addView(locFab, lfp);
        content.addView(albumGrid, new FrameLayout.LayoutParams(MATCH, MATCH));
        content.addView(artistGrid, new FrameLayout.LayoutParams(MATCH, MATCH));
        pageHome.addView(content, new LinearLayout.LayoutParams(MATCH, 0, 1f));
    }

    void buildSearch() {
        pageSearch = new LinearLayout(this);
        pageSearch.setOrientation(LinearLayout.VERTICAL);
        TextView t = tv("Buscar", 30, C_TXT, true);
        t.setPadding(dp(16), dp(16), dp(16), dp(10));
        pageSearch.addView(t);
        q = new EditText(this);
        q.setHint("¿Qué quieres escuchar?");
        q.setHintTextColor(C_MUT);
        q.setTextColor(C_TXT);
        q.setTextSize(15);
        q.setSingleLine(true);
        q.setBackground(glass(dp(26)));
        q.setPadding(dp(18), dp(12), dp(18), dp(12));
        LinearLayout.LayoutParams qp = new LinearLayout.LayoutParams(MATCH, WRAP);
        qp.setMargins(dp(16), 0, dp(16), dp(8));
        pageSearch.addView(q, qp);
        searchAdapter = new TrackAdapter(searchRes);
        searchList = listView(searchAdapter);
        searchList.setOnItemClickListener((p, v, pos, id) -> playList(searchRes, pos, "Búsqueda"));
        searchList.setOnItemLongClickListener((p, v, pos, id) -> {
            if (pos >= 0 && pos < searchRes.size()) showTrackMenu(searchRes.get(pos));
            return true;
        });
        pageSearch.addView(searchList, new LinearLayout.LayoutParams(MATCH, 0, 1f));
        q.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable e) { filterSearch(); }
        });
    }

    void buildLib() {
        pageLib = new LinearLayout(this);
        pageLib.setOrientation(LinearLayout.VERTICAL);
        TextView t = tv("Tu biblioteca", 30, C_TXT, true);
        t.setPadding(dp(16), dp(16), dp(16), 0);
        pageLib.addView(t);
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);
        LinearLayout ph = new LinearLayout(this);
        ph.setGravity(Gravity.CENTER_VERTICAL);
        ph.setPadding(dp(16), dp(14), dp(16), dp(6));
        ph.addView(tv("Playlists", 19, C_TXT, true), new LinearLayout.LayoutParams(0, WRAP, 1f));
        TextView nw = pill("＋ Nueva", v -> newPlaylist(null));
        ph.addView(nw, new LinearLayout.LayoutParams(WRAP, dp(34)));
        head.addView(ph);
        plRows = new LinearLayout(this);
        plRows.setOrientation(LinearLayout.VERTICAL);
        head.addView(plRows);
        TextView fh = tv("Favoritas", 19, C_TXT, true);
        fh.setPadding(dp(16), dp(16), dp(16), 0);
        head.addView(fh);
        libInfo = tv("", 13, C_MUT, false);
        libInfo.setPadding(dp(16), dp(2), dp(16), dp(10));
        head.addView(libInfo);
        libEmpty = tv("Todavía no tienes favoritas.\nToca el corazón en el reproductor para guardar una canción aquí.", 14, C_MUT, false);
        libEmpty.setGravity(Gravity.CENTER);
        libEmpty.setPadding(dp(32), dp(24), dp(32), dp(16));
        head.addView(libEmpty);
        libAdapter = new TrackAdapter(favs);
        libList = new ListView(this);
        libList.setDivider(null);
        libList.setSelector(android.R.color.transparent);
        libList.addHeaderView(head, null, false);
        libList.setAdapter(libAdapter);
        libList.setFastScrollEnabled(true);
        libList.setOnItemClickListener((p, v, pos, id) -> {
            int i = pos - libList.getHeaderViewsCount();
            if (i >= 0 && i < favs.size()) playList(favs, i, "Tus favoritas");
        });
        libList.setOnItemLongClickListener((p, v, pos, id) -> {
            int i = pos - libList.getHeaderViewsCount();
            if (i >= 0 && i < favs.size()) showTrackMenu(favs.get(i));
            return true;
        });
        pageLib.addView(libList, new LinearLayout.LayoutParams(MATCH, 0, 1f));
    }

    void buildMini() {
        mini = new LinearLayout(this);
        mini.setOrientation(LinearLayout.VERTICAL);
        mini.setPadding(dp(12), dp(4), dp(12), dp(4));
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(glass(dp(18)));
        round(card, dp(18));
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(8), dp(8), dp(4), dp(6));
        miniArt = new ImageView(this);
        round(miniArt, dp(8));
        row.addView(miniArt, new LinearLayout.LayoutParams(dp(44), dp(44)));
        LinearLayout tc = new LinearLayout(this);
        tc.setOrientation(LinearLayout.VERTICAL);
        miniTitle = one(tv("", 14, C_TXT, true));
        miniSub = one(tv("", 12, C_MUT, false));
        tc.addView(miniTitle);
        tc.addView(miniSub);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, WRAP, 1f);
        tp.leftMargin = dp(10);
        row.addView(tc, tp);
        miniPlay = ib(R.drawable.ic_play, C_TXT);
        ImageButton mn = ib(R.drawable.ic_next, C_TXT);
        row.addView(miniPlay, new LinearLayout.LayoutParams(dp(44), dp(44)));
        row.addView(mn, new LinearLayout.LayoutParams(dp(44), dp(44)));
        card.addView(row);
        FrameLayout bar = new FrameLayout(this);
        miniRest = new View(this);
        miniRest.setBackgroundColor(0x33FFFFFF);
        miniFill = new View(this);
        miniFill.setBackgroundColor(acc);
        miniFill.setPivotX(0f);
        miniFill.setScaleX(0f);
        bar.addView(miniRest, new FrameLayout.LayoutParams(MATCH, MATCH));
        bar.addView(miniFill, new FrameLayout.LayoutParams(MATCH, MATCH));
        card.addView(bar, new LinearLayout.LayoutParams(MATCH, dp(3)));
        mini.addView(card);
        mini.setVisibility(View.GONE);
        card.setOnClickListener(v -> openPlayer());
        press(card);
        miniPlay.setOnClickListener(v -> toggle());
        press(miniPlay);
        mn.setOnClickListener(v -> {
            if (svc != null) svc.next(false);
        });
    }

    void buildNav() {
        nav = new LinearLayout(this);
        nav.setBackground(glass(dp(28)));
        int[] ic = {R.drawable.ic_home, R.drawable.ic_search, R.drawable.ic_library};
        String[] lb = {"Inicio", "Buscar", "Tu biblioteca"};
        for (int i = 0; i < 3; i++) {
            final int pi = i;
            LinearLayout it = new LinearLayout(this);
            it.setOrientation(LinearLayout.VERTICAL);
            it.setGravity(Gravity.CENTER);
            it.setPadding(0, dp(8), 0, dp(8));
            ImageView ivn = new ImageView(this);
            ivn.setImageResource(ic[i]);
            navIcon[i] = ivn;
            navLbl[i] = tv(lb[i], 11, C_MUT, false);
            navLbl[i].setGravity(Gravity.CENTER);
            it.addView(ivn, new LinearLayout.LayoutParams(dp(24), dp(24)));
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(MATCH, WRAP);
            nlp.topMargin = dp(2);
            it.addView(navLbl[i], nlp);
            it.setOnClickListener(v -> showPage(pi));
            press(it);
            nav.addView(it, new LinearLayout.LayoutParams(0, WRAP, 1f));
        }
    }

    void buildPlayer() {
        player = land() ? new ScrollView(this) {      // horizontal: una sola pantalla, sin deslizar
            @Override public boolean onInterceptTouchEvent(MotionEvent e) { return false; }
            @Override public boolean onTouchEvent(MotionEvent e) { return true; }   // no deja pasar los toques a la lista de atrás (antes cambiaba de canción)
        } : new ScrollView(this);
        playerBg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xFF000000, 0xFF000000, 0xFF000000});
        player.setBackground(playerBg);
        updatePlayerBg();
        player.setFillViewport(true);
        player.setVerticalScrollBarEnabled(false);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, 0, 0, land() ? 0 : dp(16));

        /* portada a todo el ancho, que se funde con el fondo (estilo Apple Music) */
        final boolean ls = land();                                   // en horizontal: portada y controles a la izquierda, letra a la derecha
        final int paneW = ls ? landPane() : dm.widthPixels;
        final int heroH = ls ? dp(40) : Math.min((int) (paneW * 1.125f), (int) (dm.heightPixels * 0.54f));   // la portada de BitChord ocupa ~810 px en 720x1600
        heroPx = heroH;
        if (ls) player.setPadding(0, 0, dm.widthPixels - paneW, 0);
        FrameLayout hero = new FrameLayout(this);
        pArt = new FadeImage(this);
        pArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
        pArt.setOnLongClickListener(v -> {
            Track cur = svc == null ? null : svc.current();
            if (cur == null) return false;
            coverSearch(cur);
            return true;
        });
        if (ls) ((FadeImage) pArt).noFade = true;
        swipeArt(pArt);
        View scrimTop = new View(this);
        scrimTop.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x99000000, 0x00000000}));
        if (!ls) {
            hero.addView(pArt, new FrameLayout.LayoutParams(MATCH, MATCH));
            hero.addView(scrimTop, new FrameLayout.LayoutParams(MATCH, dp(170), Gravity.TOP));
        }
        heroTop = new LinearLayout(this);
        heroTop.setOrientation(LinearLayout.VERTICAL);
        heroTop.setGravity(Gravity.CENTER_HORIZONTAL);
        heroTop.setPadding(dp(16), topInset + dp(7), dp(16), dp(10));
        View handle = new View(this);
        handle.setBackground(rect(0xCCFFFFFF, dp(3)));
        heroTop.addView(handle, new LinearLayout.LayoutParams(dp(44), dp(5)));
        pSource = one(tv("", 10, 0xFFFFFFFF, true));
        pSource.setGravity(Gravity.CENTER);
        pSource.setShadowLayer(dp(3), 0, dp(1), 0x99000000);
        LinearLayout.LayoutParams psp = new LinearLayout.LayoutParams(MATCH, WRAP);
        psp.topMargin = dp(8);
        if (ls) pSource.setVisibility(View.GONE);
        heroTop.addView(pSource, psp);
        heroTop.setOnClickListener(v -> closePlayer());
        hero.addView(heroTop, new FrameLayout.LayoutParams(MATCH, WRAP, Gravity.TOP));
        col.addView(hero, new LinearLayout.LayoutParams(MATCH, ls ? WRAP : heroH));
        if (ls) hero.setVisibility(View.GONE);      // en horizontal no hay franja de cabecera: el cierre es la ✕ de arriba
        updateHeroScrim();

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        if (ls) body.setPadding((paneW - landCover()) / 2, dp(4), (paneW - landCover()) / 2, dp(6));
        else body.setPadding(dp(30), dp(4), dp(30), dp(25));   // BitChord: margen lateral de 30 dp
        col.addView(body, new LinearLayout.LayoutParams(MATCH, WRAP));
        if (ls) player.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, orr, ob) -> {
            int h = (b - t) - (ls ? player.getPaddingTop() + player.getPaddingBottom() : heroH);
            LinearLayout.LayoutParams blp = (LinearLayout.LayoutParams) body.getLayoutParams();
            if (h > dp(200) && blp.height != h) {
                blp.height = h;
                body.setLayoutParams(blp);
            }
        });

        /* título, artista, corazón y más opciones */
        LinearLayout tr = new LinearLayout(this);
        tr.setGravity(Gravity.CENTER_VERTICAL);
        if (ls) {                                   // horizontal: carátula pequeña y redondeada al lado del título (como Apple Music)
            pArt.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View v, Outline o) {
                    o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), dp(10));
                }
            });
            pArt.setClipToOutline(true);
            int cs = landCover();
            body.addView(pArt, new LinearLayout.LayoutParams(cs, cs));
            body.addView(new View(this), new LinearLayout.LayoutParams(MATCH, 0, 0.5f));
        }
        LinearLayout tc = new LinearLayout(this);
        tc.setOrientation(LinearLayout.VERTICAL);
        pTitle = one(tv("", ls ? 17 : 20, C_TXT, true));       // BitChord: título y artista de 20 sp
        pArtist = one(tv("", ls ? 14 : 20, 0x99FFFFFF, false));
        tc.addView(pTitle);
        tc.addView(pArtist);
        tr.addView(tc, new LinearLayout.LayoutParams(0, WRAP, 1f));
        pHeart = ib(R.drawable.ic_heart_o, 0xCCFFFFFF);
        pHeart.setOnClickListener(v -> {
            Track t = svc == null ? null : svc.current();
            if (t == null) return;
            Store.toggleFav(this, t.id);
            refreshHeart(t);
            pop(pHeart);
            svc.syncSession();
            if (page == 2) loadFavs();
        });
        ImageButton more = ib(R.drawable.ic_more, C_TXT);
        pMore = more;
        GradientDrawable mb = new GradientDrawable();
        mb.setShape(GradientDrawable.OVAL);
        mb.setColor(0xB32A2A32);
        if (ls) more.setBackground(mb);
        more.setPadding(dp(8), dp(8), dp(8), dp(8));
        more.setOnClickListener(v -> {
            Track cur = svc == null ? null : svc.current();
            if (cur != null) showTrackMenu(cur);
        });
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(dp(34), dp(34));
        mlp.leftMargin = dp(8);
        tr.addView(more, mlp);
        if (!ls) tr.setMinimumHeight(dp(60));        // BitChord: cabecera de 60 dp con título y artista centrados
        body.addView(tr, new LinearLayout.LayoutParams(MATCH, WRAP));
        final View spA = new View(this), spB = new View(this), spC = new View(this);   // huecos que se reparten como en BitChord (ver abajo)
        body.addView(spA, new LinearLayout.LayoutParams(MATCH, 0, ls ? 0.8f : 1f));   // vertical: este hueco se estira o se encoge; B y C crecen un poco (pesos) y nunca empujan los botones de abajo fuera de la pantalla

        /* una línea de la letra: al tocarla se abre la letra grande */
        lyricsCard = new LinearLayout(this);
        lyricsCard.setGravity(Gravity.CENTER_VERTICAL);
        lyrBody = tv("", 16, 0x80FFFFFF, false);
        lyrBody.setMaxLines(1);
        lyrBody.setEllipsize(TextUtils.TruncateAt.END);
        lyrBody.setMaxWidth(dm.widthPixels - dp(110));
        lyricsCard.addView(lyrBody, new LinearLayout.LayoutParams(WRAP, WRAP));
        TextView chev = tv("›", 22, 0x99FFFFFF, false);
        chev.setPadding(dp(8), 0, 0, 0);
        lyricsCard.addView(chev, new LinearLayout.LayoutParams(WRAP, WRAP));
        lyricsCard.setVisibility(View.GONE);
        lyricsCard.setOnClickListener(v -> { if (lyr == null) fetchOnline(); else openLyrics(); });
        press(lyricsCard);
        LinearLayout.LayoutParams lcp = new LinearLayout.LayoutParams(MATCH, WRAP);
        lcp.topMargin = dp(18);
        lcp.bottomMargin = ls ? dp(2) : -dp(2);
        if (!ls) body.addView(lyricsCard, lcp);

        /* barra de tiempo gruesa */
        pSeek = new SeekBar(this);
        pSeek.setProgressDrawable(barDrawable(ls ? dp(6) : dp(7), pale()));
        seekFill = lastFill;
        GradientDrawable th = new GradientDrawable();
        th.setShape(GradientDrawable.OVAL);
        th.setColor(0x00000000);
        th.setSize(dp(12), dp(12));
        pSeek.setThumb(th);
        pSeek.setPadding(dp(6), 0, dp(6), 0);
        pSeek.setSplitTrack(false);
        LinearLayout.LayoutParams skp = new LinearLayout.LayoutParams(MATCH, dp(24));
        skp.topMargin = dp(6);
        skp.leftMargin = -dp(6);
        skp.rightMargin = -dp(6);
        body.addView(pSeek, skp);
        LinearLayout times = new LinearLayout(this);
        pCur = tv("0:00", 12, 0xD9FFFFFF, false);
        pDur = tv("-0:00", 12, 0xD9FFFFFF, false);
        times.addView(pCur);
        times.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        times.addView(pDur);
        LinearLayout.LayoutParams tmp = new LinearLayout.LayoutParams(MATCH, WRAP);
        if (!ls) tmp.topMargin = -dp(3);
        if (!ls) body.addView(times, tmp);
        body.addView(spB, ls ? new LinearLayout.LayoutParams(MATCH, 0, 1.2f) : new LinearLayout.LayoutParams(MATCH, dp(8), 0.2f));

        /* controles grandes, sin fondo */
        LinearLayout ctl = new LinearLayout(this);
        ctl.setGravity(Gravity.CENTER_VERTICAL);
        ImageButton prev = ib(R.drawable.ic_rew, 0xFFFFFFFF);
        pPlay = new PlayPauseView(this);          // reproducir/pausar como BitChord
        ImageButton next = ib(R.drawable.ic_ffw, 0xFFFFFFFF);
        final int pq = ls ? dp(13) : dp(11), pl = ls ? dp(10) : dp(10);   // iconos de rebobinar/avanzar ~1.45x más grandes, como BitChord
        prev.setPadding(pq, pq, pq, pq);
        next.setPadding(pq, pq, pq, pq);
        playBg = new GradientDrawable();          // ya no se dibuja; se conserva para el color de acento
        final int chh = ls ? dp(48) : dp(80);
        ctl.addView(prev, new LinearLayout.LayoutParams(0, chh, 1f));
        ctl.addView(pPlay, new LinearLayout.LayoutParams(0, ls ? dp(48) : dp(92), 1f));   // BitChord: zona táctil de 92 dp
        ctl.addView(next, new LinearLayout.LayoutParams(0, chh, 1f));
        LinearLayout.LayoutParams cpp = new LinearLayout.LayoutParams(MATCH, WRAP);
        cpp.topMargin = dp(8);
        if (!ls) { cpp.leftMargin = -dp(10); cpp.rightMargin = -dp(10); }   // en BitChord los botones de transporte llegan más a los lados
        body.addView(ctl, cpp);
        body.addView(spC, ls ? new LinearLayout.LayoutParams(MATCH, 0, 1.0f) : new LinearLayout.LayoutParams(MATCH, dp(7), 0.2f));
        /* Como BitChord: los controles de abajo tienen su altura real y la portada ocupa lo que sobra (en BitChord la portada va con «weight»).
           Si sobra más que la portada máxima, el resto se reparte entre los huecos alrededor de los controles (hasta 48 dp) y el hueco de arriba. */
        if (!ls) player.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, orr, ob) -> {
            int H = b - t, W = r - l;
            if (H <= dp(300) || W <= 0) return;
            int aMin = dp(20), bBase = dp(8), cBase = dp(7);
            int[] mins = {aMin, bBase, cBase};
            View[] vs = {spA, spB, spC};
            for (int i = 0; i < 3; i++) {
                LinearLayout.LayoutParams q = (LinearLayout.LayoutParams) vs[i].getLayoutParams();
                q.weight = 0f;
                q.height = mins[i];
            }
            LinearLayout.LayoutParams blp = (LinearLayout.LayoutParams) body.getLayoutParams();
            int keep = blp.height;
            blp.height = WRAP;
            body.measure(View.MeasureSpec.makeMeasureSpec(W, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            int nat = body.getMeasuredHeight();
            int avail = H - nat;
            int heroMin = (int) (H * 0.3f);
            int hh = Math.max(heroMin, Math.min(heroH, avail));
            int left = Math.max(0, avail - hh);                    // sobra solo cuando la portada ya llegó a su tamaño máximo
            int spread = Math.min(dp(48), left);
            spread -= spread % 2;
            int[] hs = {aMin + (left - spread), bBase + spread / 2, cBase + spread / 2};
            for (int i = 0; i < 3; i++) ((LinearLayout.LayoutParams) vs[i].getLayoutParams()).height = hs[i];
            blp.height = H - hh;
            LinearLayout.LayoutParams hlp = (LinearLayout.LayoutParams) hero.getLayoutParams();
            boolean ch = keep != blp.height || hlp.height != hh;
            hlp.height = hh;
            if (ch) {
                heroPx = hh;
                hero.setLayoutParams(hlp);
                body.setLayoutParams(blp);
                for (View x : vs) x.setLayoutParams(x.getLayoutParams());
                if (meshBd != null) meshBd.setSeam(hh);
            }
        });

        /* volumen del teléfono */
        LinearLayout vol = new LinearLayout(this);
        vol.setGravity(Gravity.CENTER_VERTICAL);
        ImageView vl = new ImageView(this);
        volLo = vl;
        vl.setImageResource(R.drawable.ic_vol_low);
        vl.setColorFilter(0xE6FFFFFF);
        vol.addView(vl, new LinearLayout.LayoutParams(ls ? dp(22) : dp(20), ls ? dp(22) : dp(20)));
        volSeek = new SeekBar(this);
        volSeek.setProgressDrawable(barDrawable(ls ? dp(6) : dp(6), pale()));
        volFill = lastFill;
        GradientDrawable th2 = new GradientDrawable();
        th2.setShape(GradientDrawable.OVAL);
        th2.setColor(0x00000000);
        th2.setSize(dp(12), dp(12));
        volSeek.setThumb(th2);
        volSeek.setPadding(dp(6), 0, dp(6), 0);
        volSeek.setSplitTrack(false);
        LinearLayout.LayoutParams vsp = new LinearLayout.LayoutParams(0, dp(28), 1f);
        vsp.leftMargin = ls ? dp(10) : dp(4);
        vsp.rightMargin = ls ? dp(10) : dp(4);
        vol.addView(volSeek, vsp);
        ImageView vh = new ImageView(this);
        volHi = vh;
        vh.setImageResource(R.drawable.ic_vol_high);
        vh.setColorFilter(0xE6FFFFFF);
        vol.addView(vh, new LinearLayout.LayoutParams(ls ? dp(22) : dp(20), ls ? dp(22) : dp(20)));
        LinearLayout.LayoutParams volp = new LinearLayout.LayoutParams(MATCH, WRAP);
        volp.topMargin = dp(6);
        if (!ls) body.addView(vol, volp);
        body.addView(new View(this), ls ? new LinearLayout.LayoutParams(MATCH, 0, 0.4f) : new LinearLayout.LayoutParams(MATCH, 0));

        /* fila de abajo: letra, aleatorio y repetir */
        LinearLayout bot = new LinearLayout(this);
        bot.setGravity(Gravity.CENTER_VERTICAL);
        ImageButton lyBtn = ib(R.drawable.ic_lyrics, 0xFFFFFFFF);
        lyBtn.setOnClickListener(v -> { if (lyr == null) fetchOnline(); else openLyrics(); });
        pShuf = ib(R.drawable.ic_shuffle, 0xCCFFFFFF);
        pRep = ib(R.drawable.ic_repeat, 0xCCFFFFFF);
        if (!ls) {
            bot.addView(lyBtn, new LinearLayout.LayoutParams(0, dp(48), 1f));
            outBtn = ib(R.drawable.ic_out_phone, 0xCCFFFFFF);
            outBtn.setOnClickListener(v -> showOutput());
            outTxt = one(tv("Este teléfono", 11, 0xE6FFFFFF, false));     // el nombre de la salida va justo debajo del icono, así siempre se ve
            outTxt.setGravity(Gravity.CENTER);
            outTxt.setOnClickListener(v -> showOutput());
            LinearLayout oc = new LinearLayout(this);
            oc.setOrientation(LinearLayout.VERTICAL);
            oc.setGravity(Gravity.CENTER_HORIZONTAL);
            oc.addView(outBtn, new LinearLayout.LayoutParams(dp(48), dp(48)));
            oc.addView(outTxt, new LinearLayout.LayoutParams(MATCH, WRAP));
            bot.setGravity(Gravity.TOP);
            bot.addView(oc, new LinearLayout.LayoutParams(0, WRAP, 1f));
            bot.addView(pHeart, new LinearLayout.LayoutParams(0, dp(48), 1f));
            LinearLayout.LayoutParams botp = new LinearLayout.LayoutParams(MATCH, WRAP);
            botp.topMargin = dp(6);
            body.addView(bot, botp);
        } else {                           // como Apple Music: aleatorio y repetir a los lados de los controles, corazón junto a «más»
            GradientDrawable hb = new GradientDrawable();
            hb.setShape(GradientDrawable.OVAL);
            hb.setColor(0xB32A2A32);
            pHeart.setBackground(hb);
            pHeart.setPadding(dp(8), dp(8), dp(8), dp(8));
            LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(dp(34), dp(34));
            hlp.leftMargin = dp(8);
            tr.addView(pHeart, Math.max(0, tr.getChildCount() - 1), hlp);
        }

        /* a continuación */
        nextCard = new LinearLayout(this);
        nextCard.setOrientation(LinearLayout.VERTICAL);
        nextCard.setBackground(glass(dp(22)));
        nextCard.setPadding(dp(14), dp(12), dp(14), dp(12));
        nextCard.addView(tv("A continuación", 12, 0xB3FFFFFF, true));
        LinearLayout nr = new LinearLayout(this);
        nr.setGravity(Gravity.CENTER_VERTICAL);
        nArt = new ImageView(this);
        round(nArt, dp(8));
        nr.addView(nArt, new LinearLayout.LayoutParams(dp(44), dp(44)));
        LinearLayout nc = new LinearLayout(this);
        nc.setOrientation(LinearLayout.VERTICAL);
        nTitle = one(tv("", 14, 0xFFFFFFFF, true));
        nArtist = one(tv("", 12, 0xB3FFFFFF, false));
        nc.addView(nTitle);
        nc.addView(nArtist);
        LinearLayout.LayoutParams ncp = new LinearLayout.LayoutParams(0, WRAP, 1f);
        ncp.leftMargin = dp(12);
        nr.addView(nc, ncp);
        LinearLayout.LayoutParams nrp = new LinearLayout.LayoutParams(MATCH, WRAP);
        nrp.topMargin = dp(8);
        nextCard.addView(nr, nrp);
        LinearLayout.LayoutParams ncd = new LinearLayout.LayoutParams(MATCH, WRAP);
        ncd.topMargin = dp(18);
        ncd.leftMargin = dp(24);
        ncd.rightMargin = dp(24);
        ncd.topMargin = dp(8);
        if (ls) nextCard.setVisibility(View.GONE); else col.addView(nextCard, ncd);

        landArtTarget = 1f;
        meshBd = null;
        meshWrap = null;
        meshCol = null;
        try {                                        // fondo de BitChord en Compose (malla 6x6 o manchas), detrás de los controles; vertical y horizontal
            final com.caleb.mimusica.nowplaying.BackdropHandle bh = com.caleb.mimusica.nowplaying.Backdrop.create(this);
            bh.setSeam(ls ? 0 : heroH);
            bh.setStyle(Store.flag(this, "bggrad", false) ? com.caleb.mimusica.nowplaying.BackdropKt.STYLE_GRADIENT : com.caleb.mimusica.nowplaying.BackdropKt.STYLE_MESH);
            if (pMore != null && ls) pMore.setBackground(bh.glass(1000f, dp(1), 0));       // vertical: solo los tres puntos, sin círculo
            if (ls && pHeart != null) pHeart.setBackground(bh.glass(1000f, dp(1), 0));
            if (!ls) {                                   // vidrio esmerilado real + un tinte del color de la portada
                nextTint = new GradientDrawable();
                nextTint.setCornerRadius(dp(22));
                nextTint.setColor((acc & 0xFFFFFF) | 0x4D000000);
                nextCard.setBackground(new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{bh.glass(dp(22), dp(1), 84), nextTint}));
            }
            bh.onReady = () -> { if (meshBd == bh) { Bitmap pv = bh.preview(seamFrac()); tintBars(pv); navTint(pv); } };
            FrameLayout wrap = new FrameLayout(this);
            wrap.addView(bh.getView(), new FrameLayout.LayoutParams(MATCH, MATCH));
            FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(MATCH, MATCH);
            if (ls) {                                // horizontal: el fondo cubre toda la pantalla y los controles quedan en el panel izquierdo
                cp.rightMargin = dm.widthPixels - paneW;
                cp.topMargin = topInset;
                player.setPadding(0, 0, 0, 0);
            }
            wrap.addView(col, cp);
            player.addView(wrap);
            meshBd = bh;
            meshWrap = wrap;
            meshCol = col;
        } catch (Throwable e) {
            meshBd = null;
            meshWrap = null;
            meshCol = null;
            if (col.getParent() instanceof ViewGroup) ((ViewGroup) col.getParent()).removeView(col);
            player.removeAllViews();
            if (ls) player.setPadding(0, topInset, dm.widthPixels - paneW, 0);
            player.addView(col);
        }

        pPlay.setOnClickListener(v -> toggle());
        next.setOnClickListener(v -> {
            if (svc != null) svc.next(false);
        });
        prev.setOnClickListener(v -> {
            if (svc != null) svc.prev();
        });
        pShuf.setOnClickListener(v -> {
            if (svc != null) {
                svc.toggleShuffle();
                pop(pShuf);
            }
        });
        pRep.setOnClickListener(v -> {
            if (svc != null) {
                svc.cycleRepeat();
                pop(pRep);
            }
        });
        volSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean user) {
                if (!user) return;
                android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
                if (am != null) am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, p, 0);
            }
            @Override public void onStartTrackingTouch(SeekBar sb) { volDrag = true; growBar(sb, 6, 10); }
            @Override public void onStopTrackingTouch(SeekBar sb) { volDrag = false; growBar(sb, 10, 6); }
        });
        pSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean user) {
                if (user) {
                    pCur.setText(fmt(p));
                    pDur.setText("-" + fmt(Math.max(0, s.getMax() - p)));
                }
            }
            @Override public void onStartTrackingTouch(SeekBar s) { dragging = true; growBar(s, ls ? 6 : 7, ls ? 10 : 11); artDrag = true; landArtScale(svc != null && svc.isPlaying()); }
            @Override public void onStopTrackingTouch(SeekBar s) {
                dragging = false;
                growBar(s, ls ? 10 : 11, ls ? 6 : 7);
                artDrag = false;
                landArtScale(svc != null && svc.isPlaying());
                if (svc != null) svc.seekTo(s.getProgress());
            }
        });
    }

    /* ====================== Letra ====================== */

    void buildLyricsFull() {
        lyrBox = new LinearLayout(this);
        lyrBox.setOrientation(LinearLayout.VERTICAL);
        lyrBox.setBackground(!land() && meshBd != null ? meshBd.flat() : lyrFade);
        // barrita de arriba: tocarla cierra la letra (como la hoja de Apple Music)
        View grab = new View(this);
        GradientDrawable gb = new GradientDrawable();
        gb.setColor(0x66FFFFFF);
        gb.setCornerRadius(dp(3));
        grab.setBackground(gb);
        FrameLayout gh = new FrameLayout(this);
        gh.setOnClickListener(v -> closeLyrics());
        FrameLayout.LayoutParams gp2 = new FrameLayout.LayoutParams(dp(40), dp(5));
        gp2.gravity = Gravity.CENTER;
        gh.addView(grab, gp2);
        lyrBox.addView(gh, new LinearLayout.LayoutParams(MATCH, dp(26)));

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(30), dp(4), dp(22), dp(14));
        lyrCover = new ImageView(this);
        lyrCover.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), dp(8));
            }
        });
        lyrCover.setClipToOutline(true);
        top.addView(lyrCover, new LinearLayout.LayoutParams(dp(54), dp(54)));
        LinearLayout names = new LinearLayout(this);
        names.setOrientation(LinearLayout.VERTICAL);
        lyrTitle = one(tv("Letra", 16, C_TXT, true));
        lyrSub = one(tv("", 16, 0x8CFFFFFF, false));
        names.addView(lyrTitle);
        names.addView(lyrSub);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(0, WRAP, 1f);
        np.leftMargin = dp(14);
        top.addView(names, np);
        lyrHeart = ib(R.drawable.ic_heart_o, C_TXT);
        lyrHeart.setBackground(glass(dp(20)));
        lyrHeart.setPadding(dp(9), dp(9), dp(9), dp(9));
        lyrHeart.setOnClickListener(v -> {
            Track c = svc == null ? null : svc.current();
            if (c == null) return;
            Store.toggleFav(this, c.id);
            pop(lyrHeart);
            loadFavs();
            refresh();
            svc.syncSession();
            refreshLyrHeart();
        });
        lyrHeart.setVisibility(View.GONE);
        top.addView(lyrHeart, new LinearLayout.LayoutParams(dp(40), dp(40)));
        ImageButton more = ib(R.drawable.ic_more, C_TXT);
        more.setBackground(null);
        more.setPadding(dp(9), dp(9), dp(9), dp(9));
        more.setOnClickListener(v -> showLyricsMenu());
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(dp(40), dp(40));
        mp.leftMargin = dp(4);
        top.addView(more, mp);
        lyrBox.addView(top);

        lyrScroll = new ScrollView(this);
        lyrScroll.setVerticalScrollBarEnabled(false);
        lyrLines = new LinearLayout(this);
        lyrLines.setOrientation(LinearLayout.VERTICAL);
        lyrScroll.addView(lyrLines, new FrameLayout.LayoutParams(MATCH, WRAP));
        lyrBox.addView(lyrScroll, new LinearLayout.LayoutParams(MATCH, 0, 1f));
        if (land()) {                      // la letra comparte el fondo del reproductor y no lleva cabecera propia
            gh.setVisibility(View.GONE);
            top.setVisibility(View.GONE);
            lyrBox.setBackground(null);
        }
        lyrBox.setVisibility(View.GONE);
    }

    /** Botón pequeño de vidrio. */
    TextView pill(String s, View.OnClickListener ck) {
        TextView p = tv(s, 13, C_TXT, true);
        p.setGravity(Gravity.CENTER);
        p.setPadding(dp(14), 0, dp(14), 0);
        p.setBackground(glass(dp(18)));
        p.setOnClickListener(ck);
        press(p);
        return p;
    }

    /** Adelanta o atrasa la letra de esta canción (se recuerda). MIN_VALUE = volver a 0. */
    void nudgeLyrics(int delta) {
        if (lyr == null || lyrFor < 0) return;
        lyrOff = delta == Integer.MIN_VALUE ? 0 : Math.max(-30000, Math.min(30000, lyrOff + delta));
        Store.setLyrOffset(this, lyrFor, lyrOff);
        h.removeCallbacks(bakeOffset);
        if (lyrOff != 0) h.postDelayed(bakeOffset, 4000);
    }

    /** Pasados unos segundos sin tocar "Sincro", el ajuste se mete en las marcas de tiempo y se guarda en el archivo (si no, se perdía al reinstalar). */
    final Runnable bakeOffset = new Runnable() {
        @Override public void run() {
            final long id = lyrFor;
            final Track t = byId.get(id);
            if (t == null || lyr == null || lyr.times == null || lyrRaw == null || lyrOff == 0) return;
            final String w = Store.words(MainActivity.this, id);
            final String isrc = w == null ? null : Store.isrc(MainActivity.this, id);
            final String shifted = Lyrics.shift(lyrRaw, -lyrOff);
            final String sw = w == null ? null : Lyrics.shiftWords(w, -lyrOff);
            Store.saveLyr(MainActivity.this, id, shifted);
            if (sw != null) Store.saveWords(MainActivity.this, id, sw, isrc);
            Store.setLyrOffset(MainActivity.this, id, 0);
            lyrOff = 0;
            reloadLyrics();
            saveToFile(t, Lyrics.embedWords(shifted, sw));
        }
    };

    String offsetText() {
        return lyrOff == 0 ? "Sincro 0 s"
                : String.format(Locale.US, "Sincro %+.1f s", lyrOff / 1000.0).replace('.', ',');
    }

    /** Editar el texto (corregir ortografía). Se guarda en la app, no toca el archivo de música. */
    void editLyrics() {
        if (lyrRaw == null || lyrFor < 0) return;
        final long id = lyrFor;
        final EditText e = new EditText(this);
        e.setText(lyrRaw);
        e.setTextSize(14);
        e.setGravity(Gravity.TOP | Gravity.START);
        e.setMinLines(8);
        e.setMaxLines(14);
        e.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        FrameLayout box = new FrameLayout(this);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(e, new FrameLayout.LayoutParams(MATCH, WRAP));
        new AlertDialog.Builder(this, R.style.MiDialog)
                .setTitle("Editar letra")
                .setView(box)
                .setPositiveButton("Guardar", (d, w) -> {
                    String t = e.getText().toString().trim();
                    if (t.isEmpty()) Store.clearLyr(this, id);
                    else Store.saveLyr(this, id, t);
                    reloadLyrics();
                    Track tr = byId.get(id);
                    if (!t.isEmpty() && tr != null) saveToFile(tr, t);
                })
                .setNeutralButton("Original", (d, w) -> {
                    Store.clearLyr(this, id);
                    reloadLyrics();
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    /** Busca la letra correcta (con tiempos) en internet y reemplaza la del archivo. */
    void fetchOnline() {
        final Track t = svc == null ? null : svc.current();
        if (t == null) return;
        startFetch(t, t.title, t.artist);
    }

    void startFetch(final Track t, final String title, final String artist) {
        if (fetching) return;
        fetching = true;
        Toast.makeText(this, "Buscando letra en internet…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String found = null;
            boolean net = true;
            try {
                Prov.cur = Prov.order(this);
                found = Online.find(title, artist, t.album, (long) t.duration);
            } catch (java.io.IOException e) {
                net = false;
            } catch (Exception ignored) { }
            final String ft = found;
            final boolean fnet = net;
            h.post(() -> {
                fetching = false;
                if (ft == null) {
                    if (!fnet) {
                        Toast.makeText(this, "No hay conexión a internet", Toast.LENGTH_LONG).show();
                    } else {
                        manualSearch(t, title, artist);
                    }
                    return;
                }
                Store.saveLyr(this, t.id, ft);
                if (Online.lastWords != null || Online.lastIsrc != null) Store.saveWords(this, t.id, Online.lastWords == null ? "" : Online.lastWords, Online.lastIsrc);
                Store.setLyrOffset(this, t.id, 0);
                Track c = svc == null ? null : svc.current();
                if (c != null && c.id == t.id) reloadLyrics();
                saveToFile(t, Lyrics.embedWords(ft, Online.lastWords));
                boolean sy = Lyrics.parse(ft).times != null;
                boolean ww = Online.lastWords != null;
                String why = ww ? "" : "\nlrc.red: " + (LrcRed.note.isEmpty() ? "sin datos" : LrcRed.note);
                Toast.makeText(this, sy ? (!Online.lastSource.isEmpty() ? "Letra de " + Online.lastSource + " ✓ (" + (ww ? "palabra por palabra" : "solo por línea: ningún servicio tiene tiempos por palabra de esta canción") + ")"
                        : "Letra corregida ✓ (por línea)" + why)
                        : "Letra corregida ✓ (solo texto: no encontré una con tiempos)", Toast.LENGTH_LONG).show();
            });
        }).start();
    }

    /** Si no la encuentra sola: dejas cambiar título y artista (a veces el archivo los trae mal) y reintenta. */
    void manualSearch(final Track t, String title, String artist) {
        final EditText et = new EditText(this);
        et.setHint("Título de la canción");
        et.setText(Online.cleanTitle(title));
        et.setSingleLine(true);
        final EditText ea = new EditText(this);
        ea.setHint("Artista");
        ea.setText(Online.cleanArtist(artist));
        ea.setSingleLine(true);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(et);
        box.addView(ea);
        new AlertDialog.Builder(this, R.style.MiDialog)
                .setTitle("No la encontré")
                .setMessage("Revisa cómo está escrito el título y el artista. Puedes cambiarlos y volver a buscar.")
                .setView(box)
                .setPositiveButton("Buscar", (d, w) ->
                        startFetch(t, et.getText().toString().trim(), ea.getText().toString().trim()))
                .setNegativeButton("Cancelar", null)
                .show();
    }

    /** Escribe la letra dentro del archivo de música para no tener que corregirla otra vez. */
    void saveToFile(Track t, String text) {
        TagWriter.Edits e = new TagWriter.Edits();
        e.lyrics = text;
        pendT = t;
        pendEd = e;
        doWrite();
    }

    void doWrite() {
        final Track t = pendT;
        final TagWriter.Edits ed = pendEd;
        if (t == null || ed == null) return;
        final String what = ed.cover != null ? "la carátula" : ed.tags() ? "las etiquetas" : "la letra";
        final boolean cur = svc != null && svc.current() != null && svc.current().id == t.id;
        final int[] st = cur ? svc.detach() : null;   // se suelta el archivo mientras se reescribe
        Toast.makeText(this, "Guardando " + what + " en el archivo…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            int res;
            android.content.IntentSender consent = null;
            try {
                res = TagWriter.write(this, t.uri(), ed, getCacheDir());
            } catch (SecurityException e) {
                res = TagWriter.DENIED;
                consent = TagWriter.consent(this, t.uri(), e);
            }
            final int fr = res;
            final android.content.IntentSender fc = consent;
            lastWrite = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(new java.util.Date()) + " " + what + " → "
                    + (res == TagWriter.OK ? "OK" : res == TagWriter.DENIED ? "falta permiso" : res == TagWriter.UNSUPPORTED ? "formato no admitido " + TagCore.why : "ERROR " + TagWriter.why);
            h.post(() -> {
                if (st != null && svc != null) svc.attach(st[0], st[1] == 1);
                String keep = ed.tags() ? "" : (ed.cover != null ? " La carátula no se cambió." : " Quedó guardada en la app.");
                switch (fr) {
                    case TagWriter.OK:
                        pendT = null;
                        pendEd = null;
                        if (ed.cover != null) coverSaved(t, ed.cover);
                        Toast.makeText(this, ed.cover != null ? (ed.cover.length == 0 ? "Carátula quitada del archivo ✓" : "Carátula guardada dentro del archivo ✓") : ed.tags() ? "Etiquetas guardadas ✓" : "Letra guardada dentro del archivo ✓", Toast.LENGTH_LONG).show();
                        if (ed.tags()) tagsSaved(t, ed);
                        break;
                    case TagWriter.UNSUPPORTED:
                        pendT = null;
                        Toast.makeText(this, "Este formato no permite guardar " + what + " dentro del archivo (solo MP3, FLAC y M4A)." + (TagCore.why.isEmpty() ? "" : " [" + TagCore.why + "]") + keep, Toast.LENGTH_LONG).show();
                        break;
                    case TagWriter.DENIED:
                        if (fc != null) {
                            try {
                                startIntentSenderForResult(fc, REQ_WRITE, null, 0, 0, 0);
                                break;
                            } catch (Exception ignored) { }
                        }
                        if (Build.VERSION.SDK_INT <= 28
                                && !hasPerm(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
                            askPerms(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, 3);
                            break;
                        }
                        pendT = null;
                        Toast.makeText(this, "Android no me dejó modificar el archivo." + keep, Toast.LENGTH_LONG).show();
                        break;
                    default:
                        pendT = null;
                        Toast.makeText(this, "No pude escribir en el archivo (el original quedó igual)." + keep + (TagWriter.why.isEmpty() ? "" : " [" + TagWriter.why + "]"), Toast.LENGTH_LONG).show();
                        break;
                }
            });
        }).start();
    }

    /** La portada del archivo cambió: se lee de nuevo desde el archivo y se avisa a la base de música de Android. */
    void coverSaved(final Track t, byte[] written) {
        Art.fresh(t, written);
        artChanged();
        new Thread(() -> {
            try (Cursor c = getContentResolver().query(t.uri(), new String[]{MediaStore.Audio.Media.DATA}, null, null, null)) {
                if (c != null && c.moveToFirst() && c.getString(0) != null) {
                    android.media.MediaScannerConnection.scanFile(this, new String[]{c.getString(0)}, null, null);
                }
            } catch (Exception ignored) { }
        }).start();
    }

    /** Después de cambiar las etiquetas del archivo: se actualiza también la base de música de Android y la app. */
    void tagsSaved(Track t, TagWriter.Edits ed) {
        try {
            android.content.ContentValues v = new android.content.ContentValues();
            if (ed.title != null) v.put(MediaStore.Audio.Media.TITLE, ed.title);
            if (ed.artist != null) v.put(MediaStore.Audio.Media.ARTIST, ed.artist);
            if (ed.album != null) v.put(MediaStore.Audio.Media.ALBUM, ed.album);
            getContentResolver().update(t.uri(), v, null, null);
        } catch (Exception ignored) { }
        closeArtist(false);
        load();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_IMG) {
            if (res == RESULT_OK && data != null && data.getData() != null && imgDest != null) {
                final Uri u = data.getData();
                final java.io.File dst = imgDest;
                new Thread(() -> {
                    final String err = Covers.saveUri(this, u, dst);
                    h.post(() -> {
                        if (err != null) Toast.makeText(this, err, Toast.LENGTH_LONG).show();
                        else if (imgTrack != null && dst.equals(Art.coverTmp(this))) {
                            embedCover(imgTrack, dst);
                            imgTrack = null;
                        } else {
                            Toast.makeText(this, "Imagen cambiada ✓", Toast.LENGTH_SHORT).show();
                            artChanged();
                            imgTrack = null;
                        }
                    });
                }).start();
            }
        } else if (req == REQ_STATS_OUT || req == REQ_STATS_IN) {
            if (res == RESULT_OK && data != null && data.getData() != null) {
                final Uri u = data.getData();
                final boolean out = req == REQ_STATS_OUT;
                new Thread(() -> {
                    String msg;
                    try {
                        if (out) {
                            java.io.OutputStream os = getContentResolver().openOutputStream(u, "wt");
                            Stats.export(this, os);
                            os.close();
                            msg = "Estadísticas guardadas ✓";
                        } else {
                            java.io.InputStream is = getContentResolver().openInputStream(u);
                            boolean ok = Stats.importFrom(this, is);
                            is.close();
                            msg = ok ? "Estadísticas importadas ✓" : "Ese archivo no es de estadísticas";
                        }
                    } catch (Exception ex) {
                        msg = "No se pudo " + (out ? "guardar" : "importar") + " el archivo";
                    }
                    final String m = msg;
                    h.post(() -> Toast.makeText(this, m, Toast.LENGTH_LONG).show());
                }).start();
            }
        } else if (req == REQ_FONT) {
            if (res == RESULT_OK && data != null && data.getData() != null) importFont(data.getData());
        } else if (req == REQ_WRITE) {
            if (res == RESULT_OK) {
                doWrite();
            } else {
                pendT = null;
                pendEd = null;
                Toast.makeText(this, "Sin permiso no se puede cambiar el archivo.", Toast.LENGTH_LONG).show();
            }
        } else if (req == REQ_DELETE) {
            Track t = delT;
            delT = null;
            if (t == null) return;
            if (res != RESULT_OK) {
                Toast.makeText(this, "No se eliminó la canción", Toast.LENGTH_SHORT).show();
            } else if (Build.VERSION.SDK_INT >= 30) {
                deleted(t);                    // el sistema ya la borró
            } else {
                delT = t;
                tryDelete();
            }
        }
    }

    /* ====================== Menú al mantener presionado ====================== */

    View menuItem(int icon, String label, final android.app.Dialog d, final Runnable run) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(20), 0, dp(20), 0);
        ImageView iv = new ImageView(this);
        iv.setImageResource(icon);
        iv.setColorFilter(0xFFE8E8EC);
        r.addView(iv, new LinearLayout.LayoutParams(dp(24), dp(24)));
        TextView tx = one(tv(label, 16, 0xFFE8E8EC, false));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, WRAP, 1f);
        tp.leftMargin = dp(20);
        r.addView(tx, tp);
        r.setOnClickListener(v -> {
            d.dismiss();
            run.run();
        });
        press(r);
        r.setLayoutParams(new LinearLayout.LayoutParams(MATCH, dp(52)));
        return r;
    }

    View menuDivider() {
        View v = new View(this);
        v.setBackgroundColor(0x24FFFFFF);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH, dp(1));
        lp.setMargins(dp(20), dp(4), dp(20), dp(4));
        v.setLayoutParams(lp);
        return v;
    }

    void showTrackMenu(final Track t) {
        final long inPl = menuPlId;
        menuPlId = -1;
        final android.app.Dialog d = soft(new android.app.Dialog(this));
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF202124);
        bg.setCornerRadius(dp(20));
        bg.setStroke(dp(1), 0x22FFFFFF);
        panel.setBackground(bg);
        panel.setPadding(0, dp(6), 0, dp(10));

        LinearLayout hd = new LinearLayout(this);
        hd.setGravity(Gravity.CENTER_VERTICAL);
        hd.setPadding(dp(20), dp(10), dp(10), dp(6));
        TextView title = one(tv(t.title, 17, C_TXT, true));
        hd.addView(title, new LinearLayout.LayoutParams(0, WRAP, 1f));
        View sep = new View(this);
        sep.setBackgroundColor(0x33FFFFFF);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(dp(1), dp(28));
        sp.leftMargin = dp(10);
        hd.addView(sep, sp);
        boolean fav0 = Store.isFav(this, t.id);
        final ImageButton heart = ib(fav0 ? R.drawable.ic_heart : R.drawable.ic_heart_o, fav0 ? acc : C_TXT);
        heart.setOnClickListener(v -> {
            boolean now = Store.toggleFav(this, t.id);
            heart.setImageResource(now ? R.drawable.ic_heart : R.drawable.ic_heart_o);
            heart.setColorFilter(now ? acc : C_TXT);
            pop(heart);
            loadFavs();
            refresh();
            if (svc != null) svc.syncSession();
        });
        hd.addView(heart, new LinearLayout.LayoutParams(dp(48), dp(48)));
        panel.addView(hd);

        panel.addView(menuItem(R.drawable.ic_info, "Información de canción", d, () -> showInfo(t)));
        panel.addView(menuItem(R.drawable.ic_plus, "Agregar a playlist", d, () -> addToPlaylist(t)));
        if (inPl >= 0) {
            panel.addView(menuItem(R.drawable.ic_remove, "Quitar de esta playlist", d, () -> {
                Playlists.remove(this, inPl, t.id);
                rebuildPlaylists();
                if (plOpen()) loadPlaylist();
            }));
            panel.addView(menuItem(R.drawable.ic_up, "Subir en la playlist", d, () -> {
                Playlists.move(this, inPl, t.id, -1);
                if (plOpen()) loadPlaylist();
            }));
            panel.addView(menuItem(R.drawable.ic_down, "Bajar en la playlist", d, () -> {
                Playlists.move(this, inPl, t.id, 1);
                if (plOpen()) loadPlaylist();
            }));
        }
        final boolean inQ = svc != null && svc.inQueue(t.id);
        final Track curT = svc == null ? null : svc.current();
        if (inQ && (curT == null || curT.id != t.id)) {
            panel.addView(menuItem(R.drawable.ic_remove, "Eliminar de esta cola", d, () -> {
                if (svc != null) svc.removeFromQueue(t.id);
                Toast.makeText(this, "Quitada de la cola", Toast.LENGTH_SHORT).show();
            }));
        }
        panel.addView(menuDivider());
        if (svc != null) {
            panel.addView(menuItem(R.drawable.ic_next, "Reproducir después de canción actual", d, () -> {
                svc.playNext(t);
                Toast.makeText(this, "Sonará después de la actual", Toast.LENGTH_SHORT).show();
            }));
            final boolean already = svc.stopAfterId == t.id;
            panel.addView(menuItem(R.drawable.ic_stop_after,
                    already ? "Cancelar parar después de esta canción" : "Parar después de esta canción", d, () -> {
                if (already) {
                    svc.stopAfterId = -1;
                    Toast.makeText(this, "Cancelado", Toast.LENGTH_SHORT).show();
                } else {
                    if (!svc.inQueue(t.id)) svc.playNext(t);
                    svc.stopAfterId = t.id;
                    Toast.makeText(this, "Se detendrá cuando termine esta canción", Toast.LENGTH_SHORT).show();
                }
            }));
            panel.addView(menuDivider());
        }
        panel.addView(menuItem(R.drawable.ic_edit, "Editar etiquetas", d, () -> editTags(t)));
        panel.addView(menuItem(R.drawable.ic_search, "Buscar carátula en internet", d, () -> coverSearch(t)));
        panel.addView(menuItem(R.drawable.ic_share, "Compartir", d, () -> {
            Intent si = new Intent(Intent.ACTION_SEND);
            si.setType("audio/*");
            si.putExtra(Intent.EXTRA_STREAM, t.uri());
            si.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            try {
                startActivity(Intent.createChooser(si, "Compartir canción"));
            } catch (Exception e) {
                Toast.makeText(this, "No pude abrir el menú de compartir", Toast.LENGTH_SHORT).show();
            }
        }));
        panel.addView(menuItem(R.drawable.ic_trash, "Eliminar permanentemente", d, () -> confirmDelete(t)));

        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(panel);
        d.setContentView(sv);
        android.view.Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
            w.setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.9f), WRAP);
            w.setDimAmount(0.6f);
        }
        d.show();
        sv.setAlpha(0f);
        sv.setScaleX(0.94f);
        sv.setScaleY(0.94f);
        sv.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(0).setDuration(200)
                .setInterpolator(new DecelerateInterpolator()).start();
    }

    void showInfo(Track t) {
        String mime = "", size = "", path = "";
        try (Cursor c = getContentResolver().query(t.uri(),
                new String[]{MediaStore.Audio.Media.SIZE, MediaStore.Audio.Media.MIME_TYPE,
                        MediaStore.Audio.Media.DATA}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                size = String.format(Locale.US, "%.1f MB", c.getLong(0) / 1048576.0).replace('.', ',');
                mime = c.getString(1) == null ? "" : c.getString(1);
                path = c.getString(2) == null ? "" : c.getString(2);
            }
        } catch (Exception ignored) { }
        String msg = "Título: " + t.title + "\nArtista: " + t.artist
                + "\nÁlbum: " + (t.album.isEmpty() ? "—" : t.album)
                + "\nDuración: " + fmt((int) t.duration)
                + (mime.isEmpty() ? "" : "\nFormato: " + mime)
                + (size.isEmpty() ? "" : "\nTamaño: " + size)
                + "\nCarpeta: " + folderLabel(t.folder)
                + (path.isEmpty() ? "" : "\nRuta: " + path);
        new AlertDialog.Builder(this, R.style.MiDialog).setTitle("Información de canción").setMessage(msg)
                .setPositiveButton("Cerrar", null).show();
    }

    /** Cambiar título, artista y álbum: se escribe en el archivo (MP3, FLAC y M4A) y en la base de música. */
    void editTags(final Track t) {
        final EditText et = new EditText(this);
        et.setHint("Título");
        String preT = t.title.equals("Sin título") ? "" : t.title, preA = t.artist.equals("Artista desconocido") ? "" : t.artist;
        int dash = preT.indexOf(" - ");
        if (preA.isEmpty() && dash > 0 && dash < preT.length() - 3) {        // «Artista - Título» en el nombre: se propone separado
            preA = preT.substring(0, dash).trim();
            preT = preT.substring(dash + 3).trim();
        }
        et.setText(preT);
        et.setSingleLine(true);
        final EditText ea = new EditText(this);
        ea.setHint("Artista");
        ea.setText(preA);
        ea.setSingleLine(true);
        final EditText eb = new EditText(this);
        eb.setHint("Álbum");
        eb.setText(t.album);
        eb.setSingleLine(true);
        final EditText eg = new EditText(this);
        eg.setHint("Género (ej. Pop, Rock, Cumbia)");
        eg.setSingleLine(true);
        final String[] g0 = {""};
        new Thread(() -> {                                                   // se lee el género actual del archivo para mostrarlo
            android.media.MediaMetadataRetriever m = new android.media.MediaMetadataRetriever();
            try {
                m.setDataSource(this, t.uri());
                String g = m.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_GENRE);
                if (g != null) g0[0] = g.trim();
            } catch (Exception ignored) {
            } finally {
                try { m.release(); } catch (Exception ignored) { }
            }
            h.post(() -> {
                if (eg.getText().length() == 0 && !g0[0].isEmpty()) eg.setText(g0[0]);
            });
        }).start();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(et);
        box.addView(ea);
        box.addView(eb);
        box.addView(eg);
        final TextView bg = tv("Buscar género en internet", 14, acc, true);
        bg.setPadding(dp(4), dp(10), dp(4), dp(10));
        bg.setOnClickListener(v -> {
            final String qt = et.getText().toString().trim(), qa = ea.getText().toString().trim();
            bg.setText("Buscando…");
            bg.setEnabled(false);
            new Thread(() -> {
                String g = null;
                boolean err = false;
                try {
                    g = Online.genre(qt.isEmpty() ? t.title : qt, qa.isEmpty() ? t.artist : qa);
                } catch (Exception e) {
                    err = true;
                }
                final String gf = g;
                final boolean ef = err;
                h.post(() -> {
                    bg.setText("Buscar género en internet");
                    bg.setEnabled(true);
                    if (gf != null) eg.setText(gf);
                    else Toast.makeText(this, ef ? "No hay conexión" : "No encontré el género de esta canción", Toast.LENGTH_SHORT).show();
                });
            }).start();
        });
        box.addView(bg);
        new AlertDialog.Builder(this, R.style.MiDialog)
                .setTitle("Editar etiquetas")
                .setView(box)
                .setPositiveButton("Guardar", (d, w) -> {
                    String nt = et.getText().toString().trim();
                    String na = ea.getText().toString().trim();
                    String nb = eb.getText().toString().trim();
                    TagWriter.Edits e = new TagWriter.Edits();
                    if (!nt.isEmpty() && !nt.equals(t.title)) e.title = nt;
                    if (!na.isEmpty() && !na.equals(t.artist)) e.artist = na;
                    if (!nb.isEmpty() && !nb.equals(t.album)) e.album = nb;
                    String ng = eg.getText().toString().trim();
                    if (!ng.isEmpty() && !ng.equals(g0[0])) e.genre = ng;
                    if (!e.tags()) {
                        Toast.makeText(this, "No cambió nada", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    pendT = t;
                    pendEd = e;
                    doWrite();
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    void confirmDelete(final Track t) {
        new AlertDialog.Builder(this, R.style.MiDialog)
                .setTitle("Eliminar permanentemente")
                .setMessage("«" + t.title + "» se borrará de tu teléfono y no se puede deshacer.")
                .setPositiveButton("Eliminar", (d, w) -> startDelete(t))
                .setNegativeButton("Cancelar", null)
                .show();
    }

    void startDelete(Track t) {
        delT = t;
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                android.app.PendingIntent pi = MediaStore.createDeleteRequest(getContentResolver(),
                        Collections.singletonList(t.uri()));
                startIntentSenderForResult(pi.getIntentSender(), REQ_DELETE, null, 0, 0, 0);
            } catch (Exception e) {
                delT = null;
                Toast.makeText(this, "No pude pedir permiso para eliminarla", Toast.LENGTH_LONG).show();
            }
            return;
        }
        tryDelete();
    }

    void tryDelete() {
        Track t = delT;
        if (t == null) return;
        try {
            int n = getContentResolver().delete(t.uri(), null, null);
            delT = null;
            if (n > 0) deleted(t);
            else Toast.makeText(this, "No pude eliminarla", Toast.LENGTH_LONG).show();
        } catch (SecurityException e) {
            android.content.IntentSender is = null;
            if (Build.VERSION.SDK_INT >= 29 && e instanceof android.app.RecoverableSecurityException) {
                is = ((android.app.RecoverableSecurityException) e).getUserAction().getActionIntent().getIntentSender();
            }
            try {
                if (is != null) {
                    startIntentSenderForResult(is, REQ_DELETE, null, 0, 0, 0);
                    return;
                }
            } catch (Exception ignored) { }
            if (Build.VERSION.SDK_INT <= 28
                    && !hasPerm(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
                askPerms(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, 4);
                return;
            }
            delT = null;
            Toast.makeText(this, "Android no me dejó eliminarla", Toast.LENGTH_LONG).show();
        }
    }

    void deleted(Track t) {
        if (svc != null) svc.removeFromQueue(t.id);
        for (int i = raw.size() - 1; i >= 0; i--) {
            if (raw.get(i).id == t.id) raw.remove(i);
        }
        for (int i = artTracks.size() - 1; i >= 0; i--) {
            if (artTracks.get(i).id == t.id) artTracks.remove(i);
        }
        applyLibrary();
        if (artistOpen()) {
            if (artTracks.isEmpty()) closeArtist(true);
            else artAdapter.notifyDataSetChanged();
        }
        Toast.makeText(this, "Canción eliminada", Toast.LENGTH_SHORT).show();
    }

    void reloadLyrics() {
        Track c = svc == null ? null : svc.current();
        if (c == null) return;
        lyrFor = -1;
        lyrKeep = true;
        loadLyrics(c);
    }

    /** Horizontal: lado de la portada cuadrada (cabe en la altura de la pantalla junto con título, barras y controles). */
    int landCover() {
        DisplayMetrics d = getResources().getDisplayMetrics();
        int h = Math.min(d.heightPixels, d.widthPixels);
        int byPane = (int) (Math.max(d.heightPixels, d.widthPixels) * 0.52f) - dp(48);
        return Math.max(dp(90), Math.min(Math.min(dp(260), byPane), h - dp(168)));
    }

    /** Horizontal: ancho de la columna izquierda (portada + 24 dp de margen a cada lado). */
    int landPane() {
        DisplayMetrics d = getResources().getDisplayMetrics();
        return (int) (Math.max(d.heightPixels, d.widthPixels) * 0.52f);   // mitad izquierda: portada centrada; mitad derecha: letra
    }

    boolean land() {
        return getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
    }

    /** En horizontal, la letra se ve a la derecha mientras el reproductor esté abierto. */
    void landSync(boolean anim) {
        if (!land() || lyrBox == null || player == null) return;
        boolean want = playerOpen();
        boolean vis = lyrBox.getVisibility() == View.VISIBLE;
        if (landX != null) {
            landX.setVisibility(want ? View.VISIBLE : View.GONE);
            FrameLayout.LayoutParams xp = (FrameLayout.LayoutParams) landX.getLayoutParams();
            if (xp.topMargin != topInset) { xp.topMargin = topInset; landX.setLayoutParams(xp); }
        }
        if (want && !vis) {
            lyrBox.animate().cancel();
            lyrBox.setVisibility(View.VISIBLE);
            if (anim) {
                lyrBox.setTranslationY(root.getHeight() * 0.35f);
                lyrBox.setAlpha(0f);
                lyrBox.animate().translationY(0).alpha(1f).setStartDelay(0).setDuration(420).setInterpolator(EASE_OUT).start();
            } else {
                lyrBox.setTranslationY(0);
                lyrBox.setAlpha(1f);
            }
            fullReady = false;
            if (lyr != null) renderLyrics(true);
            if (Store.flag(this, "awake", true)) getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            startLyrFrames();
        } else if (!want && vis) {
            lyrBox.animate().cancel();
            lyrBox.setVisibility(View.GONE);
            lyrBox.setAlpha(1f);
            lyrBox.setTranslationY(0);
            getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    boolean lyricsOpen() {
        return lyrBox.getVisibility() == View.VISIBLE;
    }

    void openLyrics() {
        if (land()) { landSync(true); return; }
        if (lyr == null) return;
        fullReady = false;
        lyrBox.setVisibility(View.VISIBLE);
        lyrBox.setTranslationY(root.getHeight() * 0.35f);
        lyrBox.setAlpha(0f);
        lyrBox.animate().cancel();
        lyrBox.animate().translationY(0).alpha(1f).setStartDelay(0).setDuration(560)
                .setInterpolator(SPRING_SOFT).start();
        renderLyrics(true);
        if (Store.flag(this, "awake", true)) getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        startLyrFrames();
    }

    void closeLyrics() {
        if (land()) return;                // en horizontal la letra va fija a la derecha mientras el reproductor está abierto
        lyrBox.animate().translationY(root.getHeight() * 0.35f).alpha(0f).setStartDelay(0).setDuration(280)
                .setInterpolator(EASE_IN)
                .withEndAction(() -> {
                    lyrBox.setAlpha(1f);
                    lyrBox.setVisibility(View.GONE);
                    getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                }).start();
    }

    /** Texto de la letra; la línea que suena va en blanco y negrita. */
    CharSequence lyrText(int idx, boolean full) {
        SpannableStringBuilder sb = new SpannableStringBuilder();
        int n = lyr.lines.length;
        int from = 0, to = n;
        if (!full && lyr.times != null) {
            from = Math.max(0, idx - 1);
            to = Math.min(n, from + 6);
        }
        lyrCur = -1;
        for (int i = from; i < to; i++) {
            int st = sb.length();
            sb.append(lyr.lines[i]);
            if (i == idx) {
                sb.setSpan(new ForegroundColorSpan(C_TXT), st, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new StyleSpan(Typeface.BOLD), st, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                lyrCur = st;
            }
            if (i < to - 1) sb.append('\n');
        }
        return sb;
    }

    void renderLyrics(boolean force) {
        if (lyr == null || svc == null) return;
        int idx = lyr.times == null ? -1 : lyr.indexAt(svc.pos() + lyrOff);
        if (!force && idx == lyrIdx) return;
        lyrIdx = idx;
        int base = lyr.times == null ? 0xF2FFFFFF : 0x66FFFFFF;
        boolean soft = !force && lyr.times != null && lyrBody.getText().length() > 0;
        lyrBody.setTextColor(base);
        String curLine = lyr.lines.length == 0 ? "" : lyr.lines[Math.max(0, Math.min(idx < 0 ? 0 : idx, lyr.lines.length - 1))];
        mSp = new LineSpan[0];
        if (lyr.times != null && idx >= 0 && !curLine.isEmpty() && (Store.flag(this, "karaoke", true) || Store.flag(this, "letters", false))) {
            android.text.SpannableString ss = new android.text.SpannableString(curLine);
            java.util.regex.Matcher mt = java.util.regex.Pattern.compile("\\S+").matcher(curLine);
            ArrayList<LineSpan> sps = new ArrayList<>();
            ArrayList<int[]> info = new ArrayList<>();
            ArrayList<float[]> ab = new ArrayList<>();
            int wc = 0;
            while (mt.find()) {
                int n = mt.end() - mt.start();
                for (int j = 0; j < n; j++) {
                    LineSpan sp = new LineSpan(LYR_DIM);
                    ss.setSpan(sp, mt.start() + j, mt.start() + j + 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    sps.add(sp);
                    info.add(new int[]{wc, j, n});
                }
                ab.add(new float[]{mt.start() / (float) curLine.length(), mt.end() / (float) curLine.length()});
                wc++;
            }
            mSp = sps.toArray(new LineSpan[0]);
            mWd = new int[mSp.length];
            mWi = new int[mSp.length];
            mWn = new int[mSp.length];
            for (int k = 0; k < mSp.length; k++) {
                mWd[k] = info.get(k)[0];
                mWi[k] = info.get(k)[1];
                mWn[k] = info.get(k)[2];
            }
            mNw = wc;
            mA = new float[wc];
            mB = new float[wc];
            for (int k = 0; k < wc; k++) {
                mA[k] = ab.get(k)[0];
                mB[k] = ab.get(k)[1];
            }
            lyrBody.setText(ss);
        } else {
            lyrBody.setText(curLine);
        }
        if (soft) {   // la tarjeta del reproductor: la letra sube suavecito al cambiar de línea
            lyrBody.animate().cancel();
            lyrBody.setAlpha(0.35f);
            lyrBody.setTranslationY(dp(8));
            lyrBody.animate().alpha(1f).translationY(0f).setStartDelay(0).setDuration(320)
                    .setInterpolator(new DecelerateInterpolator()).start();
        }
        if (lyricsOpen()) renderFull(idx);
    }

    /* ---------- Línea de letra del reproductor: también palabra por palabra ---------- */

    LineSpan[] mSp = new LineSpan[0];
    float[] mA = new float[0], mB = new float[0];
    int[] mWd = new int[0], mWi = new int[0], mWn = new int[0];
    int mNw;
    boolean mRun;

    final Runnable miniFrame = new Runnable() {
        @Override
        public void run() {
            if (!playerOpen() || lyricsOpen() || lyr == null || svc == null) {
                mRun = false;
                return;
            }
            miniKaraoke();
            if (svc.isPlaying()) lyrBody.postOnAnimation(this);
            else lyrBody.postDelayed(this, 150);
        }
    };

    void startMini() {
        if (mRun || mSp.length == 0) return;
        mRun = true;
        lyrBody.postOnAnimation(miniFrame);
    }

    void miniKaraoke() {
        int i = lyrIdx;
        if (lyr == null || lyr.times == null || svc == null || mSp.length == 0 || i < 0 || i >= lyr.times.length) return;
        long now = svc.pos() + lyrOff;
        float[] fw = new float[mNw];
        if (realOk(i, now) && lyr.ws[i].length == mNw) {
            for (int k = 0; k < mNw; k++) {
                fw[k] = Math.max(0f, Math.min(1f, (now - lyr.ws[i][k]) / (float) Math.max(90L, lyr.we[i][k] - lyr.ws[i][k])));
            }
        } else {
            long t0 = lyr.times[i];
            long span = i + 1 < lyr.times.length ? lyr.times[i + 1] - t0 : 4000;
            float dur = Math.max(600f, Math.min(span * 0.85f, 7000f));
            float p = (now - t0) / dur;
            for (int k = 0; k < mNw; k++) {
                fw[k] = Math.max(0f, Math.min(1f, (p - mA[k]) / Math.max(0.0001f, mB[k] - mA[k])));
            }
        }
        paintChars(mSp, mWd, mWi, mWn, fw, Store.flag(this, "letters", false), 0f, null);
        lyrBody.invalidate();
    }

    /* ---------- Letra grande estilo Apple Music ---------- */

    /** Una línea de la letra: sus palabras se encienden de una en una (relleno tipo karaoke). */
    static final class LyrLine extends TextView {
        LineSpan[] sp = new LineSpan[0];
        float[] a = new float[0], b = new float[0];   // en qué parte de la línea empieza y termina cada palabra
        int[] wd = new int[0], wi = new int[0], wn = new int[0];   // por letra: palabra, posición en la palabra, largo de la palabra
        int nw;
        float blur = 0f;
        int[] cs;          // posición de cada letra en el texto

        LyrLine(Context c) {
            super(c);
        }

        /** El texto se pinta siempre en píxeles enteros (también con translate fraccionario), y por eso subía a saltos.
            Solución: dibujar en el píxel de abajo y en el de arriba mezclados según la parte fraccionaria, que da movimiento suave. */
        static int mode = 4;          // 0 = sin mezcla (solo prueba), 1 = capas (lento), 2 = opacidad por letra, 4 = copias en imagen (la más ligera)
        static long drawNs;           // tiempo total dentro de onDraw (para las pruebas de rendimiento)

        void drawShifted(android.graphics.Canvas cv, float rise, android.graphics.RectF clip) {
            float fl = (float) Math.floor(rise), fr = rise - fl;
            if (mode == 0) { drawOnce(cv, Math.round(rise), clip); return; }
            if (fr < 0.04f) { drawOnce(cv, fl, clip); return; }
            if (fr > 0.96f) { drawOnce(cv, fl + 1f, clip); return; }
            if (mode == 1) {
                int save = cv.saveLayerAlpha(-8f, -8f, getWidth() + 8f, getHeight() + 8f, (int) (255 * (1f - fr)));
                drawOnce(cv, fl, clip);
                cv.restoreToCount(save);
                save = cv.saveLayerAlpha(-8f, -8f, getWidth() + 8f, getHeight() + 8f, (int) (255 * fr));
                drawOnce(cv, fl + 1f, clip);
                cv.restoreToCount(save);
                return;
            }
            for (LineSpan s : sp) s.mul = 1f - fr;
            drawOnce(cv, fl, clip);
            for (LineSpan s : sp) s.mul = fr;
            drawOnce(cv, fl + 1f, clip);
            for (LineSpan s : sp) s.mul = 1f;
        }

        void drawOnce(android.graphics.Canvas cv, float rise, android.graphics.RectF clip) {
            cv.save();
            cv.translate(0, -rise);
            if (clip != null) cv.clipRect(clip);
            super.onDraw(cv);
            cv.restore();
        }

        /** La subida de cada letra se dibuja con desplazamiento fraccionario (baselineShift solo da saltos de 1 px). */
        @Override
        protected void onDraw(android.graphics.Canvas cv) {
            long t0 = System.nanoTime();
            drawLine(cv);
            drawNs += System.nanoTime() - t0;
        }

        /* Dos copias de la línea como imagen (tenue y brillante), como BitChord: por cuadro solo se pegan imágenes (recortadas y movidas),
           en vez de volver a dibujar letra por letra, que en un celular lento era lo que hacía ir a pocos fps. */
        android.graphics.Bitmap bmDim, bmOn;
        final android.graphics.Paint bp = new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG);

        void dropCache() {
            if (bmDim != null) { bmDim.recycle(); bmDim = null; }
            if (bmOn != null) { bmOn.recycle(); bmOn = null; }
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            dropCache();
        }

        void ensureCache() {
            if (mode != 4 || bmDim != null || getLayout() == null || getWidth() <= 0 || getHeight() <= 0 || sp.length == 0 || cs == null) return;
            try {
                int[] col = new int[sp.length];
                float[] ri = new float[sp.length];
                for (int i = 0; i < sp.length; i++) { col[i] = sp[i].color; ri[i] = sp[i].rise; sp[i].rise = 0f; sp[i].mul = 1f; }
                android.graphics.Bitmap d = android.graphics.Bitmap.createBitmap(getWidth(), getHeight(), android.graphics.Bitmap.Config.ARGB_8888);
                android.graphics.Bitmap o = android.graphics.Bitmap.createBitmap(getWidth(), getHeight(), android.graphics.Bitmap.Config.ARGB_8888);
                for (LineSpan x : sp) x.color = LYR_DIM;
                super.onDraw(new android.graphics.Canvas(d));
                for (LineSpan x : sp) x.color = LYR_ON;
                super.onDraw(new android.graphics.Canvas(o));
                for (int i = 0; i < sp.length; i++) { sp[i].color = col[i]; sp[i].rise = ri[i]; }
                bmDim = d;
                bmOn = o;
            } catch (Throwable t) {
                dropCache();
            }
        }

        final android.graphics.Paint sweep = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        int edgeLine = -2;      // -2 = nada cantado, -3 = todo cantado, si no, la línea visual donde está el borde
        float edgeX;

        /** Dónde está el borde del barrido: dentro de la palabra (o letra) que se está cantando, a ritmo constante. */
        void computeEdge(android.text.Layout lay) {
            int n = sp.length, len = getText().length();
            int i = 0;
            while (i < n && sp[i].lin >= 0.999f) i++;
            if (i >= n) { edgeLine = -3; return; }
            if (i == 0 && sp[0].lin <= 0.001f) { edgeLine = -2; return; }
            if (sp[i].lin > 0.001f) {
                int j = i;
                while (j + 1 < n && Math.abs(sp[j + 1].lin - sp[i].lin) < 0.0005f) j++;     // palabra entera (o una letra)
                int line = lay.getLineForOffset(cs[i]);
                float x0 = lay.getPrimaryHorizontal(cs[i]);
                float x1 = endX(lay, j, len);
                edgeLine = line;
                edgeX = x0 + (x1 - x0) * sp[i].lin;
            } else {
                edgeLine = lay.getLineForOffset(cs[i - 1]);                                   // entre palabras: el borde espera al final de la última cantada
                edgeX = endX(lay, i - 1, len);
            }
        }

        float endX(android.text.Layout lay, int c, int len) {
            int off = cs[c] + 1, line = lay.getLineForOffset(cs[c]);
            if (off >= len || lay.getLineForOffset(off) != line) return lay.getLineRight(line);
            return lay.getPrimaryHorizontal(off);
        }

        float fOf(int c) {
            int al = (sp[c].color >>> 24) & 0xFF;
            return Math.max(0f, Math.min(1f, (al - 0x66) / (float) (0xFF - 0x66)));
        }

        void drawCached(android.graphics.Canvas cv, android.text.Layout lay) {
            float px = 0f, pt = 0f;      // las imágenes ya incluyen el relleno: se miden en coordenadas de la vista
            float pl = getCompoundPaddingLeft(), ptop = getExtendedPaddingTop();
            computeEdge(lay);
            int c = 0;
            while (c < sp.length) {
                int line = lay.getLineForOffset(cs[c]);
                float r = sp[c].rise;
                int e = c + 1;
                while (e < sp.length && lay.getLineForOffset(cs[e]) == line && Math.abs(sp[e].rise - r) < 0.05f) e++;
                float rx0 = (c == 0 || lay.getLineForOffset(cs[c - 1]) != line) ? -100000f : pl + lay.getPrimaryHorizontal(cs[c]);
                float rx1 = (e >= sp.length || lay.getLineForOffset(cs[e]) != line) ? 100000f : pl + lay.getPrimaryHorizontal(cs[e]);
                float top = ptop + lay.getLineTop(line), bot = ptop + lay.getLineBottom(line);
                cv.save();
                cv.translate(0, -r);                       // las imágenes se mueven con desplazamiento fraccionario sin saltos
                cv.clipRect(rx0, top, rx1, bot);
                cv.drawBitmap(bmDim, 0, 0, bp);
                if (edgeLine == -3 || line < edgeLine) {
                    cv.drawBitmap(bmOn, 0, 0, bp);                       // ya cantada: brillante entera
                } else if (line == edgeLine) {
                    // la línea que se está cantando: el borde brillante avanza a ritmo constante; el difuminado va DETRÁS del borde, nunca ilumina lo que aún no suena
                    float feather = 12f * getResources().getDisplayMetrics().density;
                    android.graphics.Shader g = new android.graphics.LinearGradient(pl + edgeX - feather, 0, pl + edgeX, 0, 0xFFFFFFFF, 0x00FFFFFF, android.graphics.Shader.TileMode.CLAMP);
                    android.graphics.BitmapShader bsh = new android.graphics.BitmapShader(bmOn, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP);
                    sweep.setShader(new android.graphics.ComposeShader(bsh, g, android.graphics.PorterDuff.Mode.DST_IN));
                    cv.drawRect(rx0, top, rx1, bot, sweep);
                }
                bp.setAlpha(255);
                cv.restore();
                c = e;
            }
        }

        void drawLine(android.graphics.Canvas cv) {
            android.text.Layout lay = getLayout();
            if (mode == 4 && bmDim != null && lay != null && cs != null && cs.length == sp.length && sp.length > 0) { drawCached(cv, lay); return; }
            if (mode == 3) { super.onDraw(cv); return; }     // solo prueba: una pasada normal, sin subida
            if (lay == null || sp.length == 0 || cs == null || cs.length != sp.length) { super.onDraw(cv); return; }
            float r0 = sp[0].rise;
            boolean same = true;
            for (LineSpan s : sp) if (Math.abs(s.rise - r0) > 0.01f) { same = false; break; }
            if (same) {
                drawShifted(cv, r0, null);
                return;
            }
            float px = getCompoundPaddingLeft(), pt = getExtendedPaddingTop();
            int c = 0;
            while (c < sp.length) {
                int line = lay.getLineForOffset(cs[c]);
                float r = sp[c].rise;
                int e = c + 1;
                while (e < sp.length && lay.getLineForOffset(cs[e]) == line && Math.abs(sp[e].rise - r) < 0.05f) e++;
                float x0 = (c == 0 || lay.getLineForOffset(cs[c - 1]) != line) ? -100000f : lay.getPrimaryHorizontal(cs[c]);
                float x1 = (e >= sp.length || lay.getLineForOffset(cs[e]) != line) ? 100000f : lay.getPrimaryHorizontal(cs[e]);
                drawShifted(cv, r, new android.graphics.RectF(px + x0, pt + lay.getLineTop(line), px + x1, pt + lay.getLineBottom(line)));
                c = e;
            }
        }
    }

    /** Tres puntos que se llenan durante un silencio largo antes de una línea (como BitChord). */
    static final class Dots extends View {
        float p;          // 0..1 cuánto del silencio pasó; <0 = oculto
        final android.graphics.Paint pt = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        float span = 1f;   // duración del silencio en ms

        Dots(Context c) {
            super(c);
        }

        /** Cuánto está abierta la fila: crece en 400 ms y se cierra en 350 ms; sin silencio no ocupa nada (como BitChord). */
        float open() {
            if (p < 0f) return 0f;
            return Math.max(0f, Math.min(1f, Math.min(p * span / 400f, (1f - p) * span / 350f)));
        }

        @Override
        protected void onMeasure(int w, int h) {
            float d = getResources().getDisplayMetrics().density;
            float o = open();
            o = o * o * (3f - 2f * o);
            setMeasuredDimension(MeasureSpec.getSize(w), Math.round(o * 56f * d));
        }

        @Override
        protected void onDraw(android.graphics.Canvas cv) {
            if (p < 0f) return;
            float d = getResources().getDisplayMetrics().density;
            float swell = Math.min(1f, Math.min(p * span / 400f, (1f - p) * span / 350f));   // entra y sale con el silencio, como en BitChord
            swell = Math.max(0f, swell);
            float sc = 0.76f + 0.24f * swell;
            float r = 6.5f * d, stride = 18f * d, x0 = 30f * d + r, cy = getHeight() / 2f;
            cv.save();
            cv.scale(sc, sc, 30f * d, cy);
            for (int k = 0; k < 3; k++) {
                float lit = Math.max(0f, Math.min(1f, p * 3f - k));       // cada punto tiene su tercio del silencio y se llena en orden
                float al = (0.25f + 0.75f * lit) * swell;
                pt.setColor(((int) (255 * al) << 24) | 0xFFFFFF);
                cv.drawCircle(x0 + k * stride, cy, r, pt);
            }
            cv.restore();
        }
    }

    static boolean isNoteMark(String t) {
        boolean any = false;
        for (int k = 0; k < t.length(); k++) {
            char c = t.charAt(k);
            if (c == '\u266A' || c == '\u266B' || c == '\u266C' || c == '\u2669') any = true;
            else if (!Character.isWhitespace(c) && c != '\uFE0F' && c != '\uFE0E') return false;
        }
        return any;
    }

    Dots[] dots = new Dots[0];
    long[] dotFrom = new long[0], dotTo = new long[0];

    void updateDots(long now) {
        for (int i = 0; i < dots.length; i++) {
            Dots d = dots[i];
            if (d == null) continue;
            float np = now < dotFrom[i] || now >= dotTo[i] ? -1f : (now - dotFrom[i]) / (float) Math.max(1, dotTo[i] - dotFrom[i]);
            if (np != d.p) {
                int h0 = d.getMeasuredHeight();
                d.p = np;
                d.invalidate();
                float o = d.open();
                o = o * o * (3f - 2f * o);
                if (Math.round(o * 56f * getResources().getDisplayMetrics().density) != h0) d.requestLayout();
            }
        }
    }

    LyrLine[] lines = new LyrLine[0];
    float[] fromA, fromS, fromB, toA, toS, toB;
    ValueAnimator lyrTrans;

    /* Reloj de la letra (como el LyricClock de BitChord): corre solo en cada cuadro y las mediciones del reproductor
       lo corrigen poco a poco; el reproductor da la posición a saltos y así se evita que la letra avance a saltos. */
    LyricClock clock = new LyricClock(0);
    long lyrNowMs;
    boolean clkRunning;

    long lyrTick() {
        double now = System.nanoTime() / 1e6;
        int p = svc.pos();
        long disc = svc.jumps;
        if (!svc.isPlaying()) {                         // quieto: se muestra tal cual
            clock.hold(p, now, disc);
            clkRunning = false;
            return (long) clock.displayedMs;
        }
        if (!clkRunning) { clock.restart(); clkRunning = true; }
        return clock.frame(now, p, Double.NaN, disc);
    }

    final Runnable lyrFrame = new Runnable() {
        @Override
        public void run() {
            if (!lyricsOpen() || svc == null) return;
            if (lyr == null) { if (land()) lyrBox.postDelayed(this, 250); return; }   // en horizontal la letra puede llegar después
            long nowL = lyrTick() + lyrOff;
            lyrNowMs = nowL;
            int idx = lyr.times == null ? -1 : lyr.indexAt(nowL);
            if (lyr.times != null && dots.length == lyr.times.length) {      // silencio largo: el foco pasa a los 3 puntos, no se queda en la línea anterior
                int j = idx + 1;
                if (j >= 0 && j < dots.length && dots[j] != null && nowL >= dotFrom[j] && nowL < dotTo[j]) idx = j;
            }
            renderFull(idx);
            if (lyr.times != null) { karaoke(); updateDots(nowL); }
            if (svc.isPlaying()) lyrBox.postOnAnimation(this);
            else lyrBox.postDelayed(this, 120);
        }
    };

    void startLyrFrames() {
        lyrBox.removeCallbacks(lyrFrame);
        lyrBox.postOnAnimation(lyrFrame);
    }

    void refreshLyrHeart() {
        Track c = svc == null ? null : svc.current();
        boolean f = c != null && Store.isFav(this, c.id);
        lyrHeart.setImageResource(f ? R.drawable.ic_heart : R.drawable.ic_heart_o);
        lyrHeart.setColorFilter(f ? acc : C_TXT);
    }

    void fillHeader() {
        Track t = svc == null ? null : svc.current();
        lyrTitle.setText(t == null ? "Letra" : t.title);
        lyrSub.setText(t == null ? "" : t.artist);
        if (t != null) Art.bind(this, lyrCover, t, 160);
        refreshLyrHeart();
    }

    /** Estado de cada línea según su distancia a la que suena: brillo, tamaño y desenfoque. */
    void lineTargets(int idx, float[] al, float[] sc, float[] bl) {
        boolean sync = lyr.times != null;
        boolean blurOk = Build.VERSION.SDK_INT >= 31 && Store.flag(this, "blur", true);
        for (int i = 0; i < lines.length; i++) {
            if (!sync || i == idx) {
                al[i] = 1f;
                sc[i] = 1f;
                bl[i] = 0f;
                continue;
            }
            int d = idx < 0 ? i + 1 : Math.abs(i - idx);
            al[i] = d == 1 ? 0.74f : d == 2 ? 0.6f : d == 3 ? 0.48f : d == 4 ? 0.4f : 0.34f;   // valores de BitChord
            sc[i] = 0.98f;
            bl[i] = !blurOk ? 0f : (d == 1 ? dp(2.5f) : (d == 2 ? dp(4f) : dp(5.5f)));
        }
    }

    void applyLine(int i, float al, float sc, float bl) {
        LyrLine v = lines[i];
        v.setAlpha(al);
        v.setScaleX(sc);
        v.setScaleY(sc);
        if (Build.VERSION.SDK_INT >= 31 && Math.abs(bl - v.blur) > 0.35f) {
            v.blur = bl;
            v.setRenderEffect(bl < 0.5f ? null
                    : android.graphics.RenderEffect.createBlurEffect(bl, bl, android.graphics.Shader.TileMode.DECAL));
        }
    }

    void buildLines() {
        lyrLines.removeAllViews();
        int n = lyr.lines.length;
        lines = new LyrLine[n];
        int H = getResources().getDisplayMetrics().heightPixels;
        View top = new View(this);
        lyrLines.addView(top, new LinearLayout.LayoutParams(MATCH, (int) (H * (land() ? 0.3f : 0.16f))));
        boolean sync = lyr.times != null;
        java.util.regex.Pattern word = java.util.regex.Pattern.compile("\\S+");
        dots = new Dots[n];
        dotFrom = new long[n];
        dotTo = new long[n];
        for (int i = 0; i < n; i++) {
            if (sync && !lyr.lines[i].trim().isEmpty()) {
                // Como BitChord: solo hay puntos donde la línea anterior dice exactamente cuándo terminó de cantarse (tiempos por palabra)
                long prevEnd = -1;
                if (i == 0) prevEnd = 0;
                else if (lyr.we != null && i - 1 < lyr.we.length && lyr.we[i - 1] != null && lyr.we[i - 1].length > 0)
                    prevEnd = lyr.we[i - 1][lyr.we[i - 1].length - 1];
                if (prevEnd >= 0 && (i == 0 || prevEnd > lyr.times[i - 1]) && lyr.times[i] - prevEnd >= 4000) {
                    Dots dv = new Dots(this);
                    dv.p = -1f;
                    dv.span = lyr.times[i] - prevEnd;
                    dots[i] = dv;
                    dotFrom[i] = prevEnd;
                    dotTo[i] = lyr.times[i];
                    lyrLines.addView(dv, new LinearLayout.LayoutParams(MATCH, WRAP));
                }
            } else if (sync && isNoteMark(lyr.lines[i])) {      // una línea que es solo ♪ es un silencio: se cuenta con puntos
                Dots dv = new Dots(this);
                dv.p = -1f;
                dotFrom[i] = lyr.times[i];
                dotTo[i] = i + 1 < n ? lyr.times[i + 1] : lyr.times[i] + 8000;
                dv.span = dotTo[i] - dotFrom[i];
                dots[i] = dv;
                lyrLines.addView(dv, new LinearLayout.LayoutParams(MATCH, WRAP));
            }
            LyrLine v = new LyrLine(this);
            v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 28 * lyrScale());
            v.setTypeface(Fonts.boldFace() != null ? Fonts.boldFace() : Typeface.DEFAULT_BOLD);
            v.setTextColor(C_TXT);
            v.setLineSpacing(dp(1), 1f);
            v.setGravity(Gravity.START);
            v.setPadding(dp(24), dp(11), dp(24), dp(11));
            v.addOnLayoutChangeListener((vw, l, t, r, b, ol, ot, orr, ob) -> {
                vw.setPivotX(dp(24));
                vw.setPivotY((b - t) / 2f);
            });
            String text = lyr.lines[i];
            if (sync && isNoteMark(text)) text = "";
            SpannableStringBuilder sb = new SpannableStringBuilder(text);
            java.util.ArrayList<int[]> rg = new java.util.ArrayList<>();
            java.util.regex.Matcher m = word.matcher(text);
            float total = 0;
            while (m.find()) {
                rg.add(new int[]{m.start(), m.end()});
                total += m.end() - m.start();
            }
            int nch = 0;
            for (int[] r : rg) nch += r[1] - r[0];
            LineSpan[] sp = new LineSpan[nch];
            int[] cwd = new int[nch], cwi = new int[nch], cwn = new int[nch], ccs = new int[nch];
            float[] fa = new float[rg.size()], fb = new float[rg.size()];
            float cum = 0;
            int ci = 0;
            for (int k = 0; k < rg.size(); k++) {
                int wl = rg.get(k)[1] - rg.get(k)[0];
                for (int j = 0; j < wl; j++) {
                    sp[ci] = new LineSpan(LYR_ON);
                    sb.setSpan(sp[ci], rg.get(k)[0] + j, rg.get(k)[0] + j + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    ccs[ci] = rg.get(k)[0] + j;
                    cwd[ci] = k;
                    cwi[ci] = j;
                    cwn[ci] = wl;
                    ci++;
                }
                fa[k] = cum / total;
                cum += wl;
                fb[k] = cum / total;
            }
            v.sp = sp;
            v.cs = ccs;
            v.wd = cwd;
            v.wi = cwi;
            v.wn = cwn;
            v.nw = rg.size();
            v.a = fa;
            v.b = fb;
            v.setText(sb);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH, WRAP);
            if (text.trim().isEmpty()) lp.height = dp(sync ? 30 : 16);
            lyrLines.addView(v, lp);
            lines[i] = v;
        }
        View bottom = new View(this);
        lyrLines.addView(bottom, new LinearLayout.LayoutParams(MATCH, (int) (H * 0.7f)));
        Track ct = svc == null ? null : svc.current();
        if (ct != null && Store.fromLrcRed(this, ct.id)) {
            TextView cr = tv("Letra y tiempos: lrc.red", 12, 0x80FFFFFF, false);
            cr.setPadding(dp(24), dp(8), dp(24), dp(8));
            cr.setOnClickListener(v -> startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://lrc.red"))));
            lyrLines.addView(cr, lyrLines.getChildCount() - 1, new LinearLayout.LayoutParams(WRAP, WRAP));
        }
        fullFor = lyr;
    }

    int scrollFor(int idx) {
        if (idx < 0 || idx >= lines.length) return 0;
        return Math.max(0, lines[idx].getTop() - (int) (lyrScroll.getHeight() * (land() ? 0.3f : 0.1f)));
    }

    /** Cambio de línea: todo se mueve junto y suave (brillo, tamaño, desenfoque y desplazamiento). */
    void renderFull(final int idx) {
        boolean sync = lyr.times != null;
        if (!fullReady || fullFor != lyr) {                // primera vez: se dibuja ya en su sitio
            if (lyrTrans != null) lyrTrans.cancel();
            buildLines();
            fillHeader();
            fullIdx = idx;
            fullReady = true;
            int n = lines.length;
            float[] al = new float[n], sc = new float[n], bl = new float[n];
            lineTargets(idx, al, sc, bl);
            for (int i = 0; i < n; i++) applyLine(i, al[i], sc[i], bl[i]);
            if (sync && idx >= 0 && idx < n) {
                for (LineSpan s : lines[idx].sp) { s.color = LYR_DIM; s.lin = 0f; s.rise = 0f; s.glow = 0f; }
                lyrLines.post(() -> lyrScroll.scrollTo(0, scrollFor(idx)));
            } else {
                lyrScroll.scrollTo(0, 0);
            }
            return;
        }
        if (!sync || idx == fullIdx) return;
        final int n = lines.length, old = fullIdx;
        fullIdx = idx;
        if (lyrTrans != null) lyrTrans.cancel();
        if (old >= 0 && old < n) for (LineSpan s : lines[old].sp) { s.color = LYR_ON; s.lin = 1f; s.glow = 0f; s.rise = dp(2); }   // la que acaba queda completa
        if (idx >= 0 && idx < n) for (LineSpan s : lines[idx].sp) { s.color = LYR_DIM; s.lin = 0f; s.rise = 0f; s.glow = 0f; }  // la nueva empieza apagada
        fromA = new float[n]; fromS = new float[n]; fromB = new float[n];
        toA = new float[n]; toS = new float[n]; toB = new float[n];
        for (int i = 0; i < n; i++) {
            fromA[i] = lines[i].getAlpha();
            fromS[i] = lines[i].getScaleX();
            fromB[i] = lines[i].blur;
        }
        lineTargets(idx, toA, toS, toB);
        final int s0 = lyrScroll.getScrollY(), s1 = scrollFor(idx);
        lyrTrans = ValueAnimator.ofFloat(0f, 1f);
        final int ref = idx < 0 ? 0 : idx;
        final float total = 760f, step = 55f;               // las filas se abren en abanico: cada una sale un poco después que la anterior
        lyrTrans.setDuration((long) total);
        lyrTrans.setInterpolator(new android.view.animation.LinearInterpolator());
        final DecelerateInterpolator dec = new DecelerateInterpolator(1.6f);
        lyrTrans.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            for (int i = 0; i < n; i++) {
                if (fromA[i] == toA[i] && fromS[i] == toS[i] && fromB[i] == toB[i]) continue;
                float delay = i > ref ? Math.min(i - ref, 4) * step : 0f;
                float f = dec.getInterpolation(Math.max(0f, Math.min(1f, (t * total - delay) / (total - 4 * step))));
                applyLine(i, fromA[i] + (toA[i] - fromA[i]) * f, fromS[i] + (toS[i] - fromS[i]) * f,
                        fromB[i] + (toB[i] - fromB[i]) * f);
            }
            lyrScroll.scrollTo(0, (int) (s0 + (s1 - s0) * dec.getInterpolation(Math.min(1f, t * 1.15f))));
        });
        lyrTrans.start();
    }

    /** Enciende las palabras de la línea actual poco a poco, según el tiempo que le toca. */
    void karaoke() {
        if (lyr == null || lyr.times == null || svc == null) return;
        int i = fullIdx;
        if (i < 0 || i >= lines.length) return;
        if (!(Store.flag(this, "karaoke", true) || Store.flag(this, "letters", false))) {
            for (LineSpan sp : lines[i].sp) { sp.color = LYR_ON; sp.lin = 1f; }
            lines[i].invalidate();
            return;
        }
        LyrLine rv = lines[i];
        rv.ensureCache();
        for (int q = 0; q < lines.length; q++) if ((q < i - 2 || q > i + 1) && lines[q].bmDim != null) lines[q].dropCache();
        long now = lyrNowMs;
        float[] fw = new float[rv.nw];
        float[] held = new float[rv.nw];
        if (realOk(i, now) && lyr.ws[i].length == rv.nw) {   // tiempos reales de lrc.red
            for (int k = 0; k < rv.nw; k++) {
                held[k] = lyr.we[i][k] - lyr.ws[i][k];
                fw[k] = Math.max(0f, Math.min(1f, (now - lyr.ws[i][k]) / (float) Math.max(90L, lyr.we[i][k] - lyr.ws[i][k])));
            }
        } else {
            long t0 = lyr.times[i];
            long span = i + 1 < lyr.times.length ? lyr.times[i + 1] - t0 : 4000;
            float dur = Math.max(600f, Math.min(span * 0.85f, 7000f));
            float p = (now - t0) / dur;
            for (int k = 0; k < rv.nw; k++) {
                held[k] = 0f;   // sin tiempos reales no se sabe cuál nota es larga: sin brillo
                fw[k] = Math.max(0f, Math.min(1f, (p - rv.a[k]) / Math.max(0.0001f, rv.b[k] - rv.a[k])));
            }
        }
        paintChars(rv.sp, rv.wd, rv.wi, rv.wn, fw, Store.flag(this, "letters", false), Store.flag(this, "rise", true) ? dp(1) : 0f, held);
        rv.invalidate();
    }

    /** Lista de proveedores de letras con ▲ ▼ para cambiar la prioridad. */
    void providerOrder() {
        final ArrayList<String> o = Prov.order(this);
        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(12), dp(4), dp(12), 0);
        final Runnable[] draw = new Runnable[1];
        draw[0] = () -> {
            box.removeAllViews();
            for (int i = 0; i < o.size(); i++) {
                final int k = i;
                LinearLayout r = new LinearLayout(this);
                r.setGravity(Gravity.CENTER_VERTICAL);
                r.addView(tv((i + 1) + ".", 15, C_MUT, false), new LinearLayout.LayoutParams(dp(28), WRAP));
                r.addView(tv(Prov.nameOf(o.get(i)), 16, C_TXT, false), new LinearLayout.LayoutParams(0, WRAP, 1f));
                ImageButton up = ib(R.drawable.ic_up, i == 0 ? 0x33FFFFFF : C_TXT);
                up.setOnClickListener(v -> { if (k > 0) { java.util.Collections.swap(o, k, k - 1); draw[0].run(); } });
                ImageButton dn = ib(R.drawable.ic_down, i == o.size() - 1 ? 0x33FFFFFF : C_TXT);
                dn.setOnClickListener(v -> { if (k < o.size() - 1) { java.util.Collections.swap(o, k, k + 1); draw[0].run(); } });
                r.addView(up, new LinearLayout.LayoutParams(dp(44), dp(44)));
                r.addView(dn, new LinearLayout.LayoutParams(dp(44), dp(44)));
                box.addView(r, new LinearLayout.LayoutParams(MATCH, WRAP));
            }
        };
        draw[0].run();
        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        new AlertDialog.Builder(this, R.style.MiDialog)
                .setTitle("Orden de los proveedores")
                .setView(sv)
                .setPositiveButton("Guardar", (d, w) -> {
                    getSharedPreferences("mimusica", MODE_PRIVATE).edit().putString("provorder", android.text.TextUtils.join(",", o)).apply();
                    Prov.cur = new ArrayList<>(o);
                    reopenSettings();
                })
                .setNeutralButton("Restablecer", (d, w) -> {
                    getSharedPreferences("mimusica", MODE_PRIVATE).edit().remove("provorder").apply();
                    Prov.cur = Prov.order(this);
                    reopenSettings();
                })
                .setNegativeButton("Cancelar", (d, w) -> reopenSettings())
                .setOnCancelListener(d -> reopenSettings())
                .show();
    }

    interface Flag { void on(boolean checked); }

    float lyrScale() {
        int z = Store.num(this, "lyrsz", 1);
        return z == 0 ? 0.85f : z == 2 ? 1.15f : 1f;
    }

    View switchRow(String label, String hint, boolean on, final Flag change) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(20), dp(8), dp(20), dp(8));
        LinearLayout tx = new LinearLayout(this);
        tx.setOrientation(LinearLayout.VERTICAL);
        tx.addView(tv(label, 16, 0xFFE8E8EC, false));
        if (hint != null) tx.addView(tv(hint, 12, C_MUT, false));
        r.addView(tx, new LinearLayout.LayoutParams(0, WRAP, 1f));
        final android.widget.Switch sw = new android.widget.Switch(this);
        sw.setChecked(on);
        sw.setOnCheckedChangeListener((b, c) -> change.on(c));
        r.addView(sw);
        r.setOnClickListener(v -> sw.toggle());
        press(r);
        return r;
    }

    View valueRow(String label, String value, final Runnable click) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(20), dp(12), dp(20), dp(12));
        LinearLayout tx = new LinearLayout(this);
        tx.setOrientation(LinearLayout.VERTICAL);
        tx.addView(tv(label, 16, 0xFFE8E8EC, false));
        tx.addView(tv(value, 13, C_MUT, false));
        r.addView(tx, new LinearLayout.LayoutParams(0, WRAP, 1f));
        r.setOnClickListener(v -> click.run());
        press(r);
        return r;
    }

    View sectionTitle(String s) {
        TextView t = tv(s, 12, acc, true);
        t.setPadding(dp(32), dp(20), dp(20), dp(8));
        return t;
    }

    /** Tarjeta con esquinas redondas que agrupa los ajustes de una categoría. */
    LinearLayout settingsCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable g = new GradientDrawable();
        g.setColor(0xFF1F2024);
        g.setCornerRadius(dp(18));
        g.setStroke(dp(1), 0x14FFFFFF);
        card.setBackground(g);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH, WRAP);
        lp.leftMargin = dp(16);
        lp.rightMargin = dp(16);
        card.setLayoutParams(lp);
        return card;
    }

    View thinLine() {
        View v = new View(this);
        v.setBackgroundColor(0x12FFFFFF);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH, dp(1));
        lp.leftMargin = dp(20);
        v.setLayoutParams(lp);
        return v;
    }

    /** Añade filas a una tarjeta, con una línea fina entre ellas. */
    void fill(LinearLayout card, View... rows) {
        for (int i = 0; i < rows.length; i++) {
            if (i > 0) card.addView(thinLine());
            card.addView(rows[i]);
        }
    }

    void reopenSettings() {
        h.post(this::showSettings);
    }

    void choice(String title, String[] names, int cur, final Flag2 pick) {
        new AlertDialog.Builder(this, R.style.MiDialog)
                .setTitle(title)
                .setSingleChoiceItems(names, cur, (dg, w) -> {
                    pick.on(w);
                    dg.dismiss();
                    reopenSettings();
                })
                .setOnCancelListener(dg -> reopenSettings())
                .show();
    }

    interface Flag2 { void on(int which); }

    /** Estadísticas de uso en pantalla completa. */
    void showStats() {
        final android.app.Dialog d = new android.app.Dialog(this, android.R.style.Theme_DeviceDefault_NoActionBar);
        if (d.getWindow() != null) d.getWindow().setWindowAnimations(R.style.PageAnim);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(0xFF0E0F12);
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(8), dp(34), dp(16), dp(6));
        ImageButton back = ib(R.drawable.ic_down, C_TXT);
        back.setRotation(90f);
        back.setOnClickListener(v -> {
            d.dismiss();
            reopenSettings();
        });
        bar.addView(back, new LinearLayout.LayoutParams(dp(44), dp(44)));
        TextView title = tv("Estadísticas", 24, C_TXT, true);
        title.setPadding(dp(8), 0, 0, 0);
        bar.addView(title);
        page.addView(bar);

        TextView clr = tv("Borrar", 14, C_MUT, false);
        clr.setPadding(dp(14), dp(10), dp(8), dp(10));
        clr.setOnClickListener(v -> new AlertDialog.Builder(this, R.style.MiDialog)
                .setTitle("¿Borrar las estadísticas?")
                .setMessage("Se pierde el historial de escucha. Tus canciones y letras no se tocan.")
                .setPositiveButton("Borrar", (dg, w) -> {
                    Stats.clear(this);
                    d.dismiss();
                    showStats();
                })
                .setNegativeButton("Cancelar", null)
                .show());
        bar.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        bar.addView(clr);
        StatsUi ui = new StatsUi(this, acc, all, albums.size(), artists.size());
        page.addView(ui.view(), new LinearLayout.LayoutParams(MATCH, 0, 1f));
        d.setContentView(page);
        d.show();
    }

    View statRow(String label, String value) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(20), dp(12), dp(20), dp(12));
        LinearLayout tx = new LinearLayout(this);
        tx.setOrientation(LinearLayout.VERTICAL);
        TextView a = tv(label, 16, 0xFFE8E8EC, false);
        a.setSingleLine(true);
        a.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tx.addView(a);
        TextView b = tv(value, 13, C_MUT, false);
        b.setSingleLine(true);
        b.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tx.addView(b);
        r.addView(tx, new LinearLayout.LayoutParams(0, WRAP, 1f));
        return r;
    }

    /** Ajustes de la app, en pantalla completa y por categorías. */
    void showSettings() {
        final android.app.Dialog d = new android.app.Dialog(this, android.R.style.Theme_DeviceDefault_NoActionBar);
        if (d.getWindow() != null) d.getWindow().setWindowAnimations(R.style.PageAnim);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(0xFF0E0F12);

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(8), dp(34), dp(16), dp(6));
        ImageButton back = ib(R.drawable.ic_down, C_TXT);
        back.setRotation(90f);
        back.setOnClickListener(v -> d.dismiss());
        bar.addView(back, new LinearLayout.LayoutParams(dp(44), dp(44)));
        TextView title = tv("Ajustes", 24, C_TXT, true);
        title.setPadding(dp(8), 0, 0, 0);
        bar.addView(title);
        page.addView(bar);

        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, dp(4), 0, dp(40));

        // ---- Estadísticas
        list.addView(sectionTitle("ESTADÍSTICAS"));
        LinearLayout cs = settingsCard();
        fill(cs, valueRow("Estadísticas de uso", "Tu tiempo de escucha y lo más escuchado (solo dentro de la app)", () -> {
            d.dismiss();
            showStats();
        }),
        valueRow("Guardar estadísticas en un archivo", "Para no perderlas al desinstalar la app", () -> {
            Intent it = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            it.addCategory(Intent.CATEGORY_OPENABLE);
            it.setType("text/plain");
            it.putExtra(Intent.EXTRA_TITLE, "mimusica-estadisticas.txt");
            try { startActivityForResult(it, REQ_STATS_OUT); }
            catch (Exception e) { Toast.makeText(this, "No hay un explorador de archivos disponible", Toast.LENGTH_LONG).show(); }
        }),
        valueRow("Importar estadísticas", "Reemplaza las actuales por las de un archivo guardado", () -> {
            Intent it = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            it.addCategory(Intent.CATEGORY_OPENABLE);
            it.setType("*/*");
            try { startActivityForResult(it, REQ_STATS_IN); }
            catch (Exception e) { Toast.makeText(this, "No hay un explorador de archivos disponible", Toast.LENGTH_LONG).show(); }
        }));
        list.addView(cs);

        // ---- Sonido
        list.addView(sectionTitle("SONIDO"));
        LinearLayout c1 = settingsCard();
        int left = svc == null ? 0 : svc.sleepLeft();
        fill(c1,
                switchRow("Normalizar volumen", "Que todas las canciones suenen parecido",
                        Normalizer.enabled(this), c -> {
                            if (svc != null) svc.setNormalize(c);
                            else Normalizer.setEnabled(this, c);
                        }),
                valueRow("Temporizador para dormir", left > 0 ? "Se apaga en " + left + " min" : "Apagado", () -> {
                    d.dismiss();
                    sleepDialog();
                }));
        list.addView(c1);

        // ---- Reproducción
        list.addView(sectionTitle("REPRODUCCIÓN"));
        LinearLayout c2 = settingsCard();
        fill(c2,
                switchRow("Pausar al desconectar audífonos", "También con Bluetooth",
                        Store.flag(this, "hp", true), c -> Store.setFlag(this, "hp", c)),
                switchRow("Pausar al bajar el volumen a 0", "Y seguir al volver a subirlo",
                        Store.flag(this, "volp", true), c -> Store.setFlag(this, "volp", c)));
        list.addView(c2);

        // ---- Letra
        list.addView(sectionTitle("LETRA"));
        LinearLayout c3 = settingsCard();
        final String[] sizes = {"Pequeña", "Normal", "Grande"};
        fill(c3,
                switchRow("Iluminar palabra por palabra", "Si lo apagas, la línea que suena se ve completa",
                        Store.flag(this, "karaoke", true), c -> {
                            Store.setFlag(this, "karaoke", c);
                            if (lyr != null) renderLyrics(true);
                        }),
                switchRow("Iluminar letra por letra", "El relleno avanza letra por letra dentro de cada palabra (funciona aunque palabra por palabra esté apagado)",
                        Store.flag(this, "letters", false), c -> {
                            Store.setFlag(this, "letters", c);
                            if (lyr != null) renderLyrics(true);
                        }),
                valueRow("Orden de los proveedores de letras", "Como BitChord: se miran en este orden y gana el primero con palabra por palabra",
                        () -> providerOrder()),
                switchRow("Letras que suben", "La palabra que suena sube un poco cuando le toca. Apagado: la letra queda quieta",
                        Store.flag(this, "rise", true), c -> {
                            Store.setFlag(this, "rise", c);
                            if (lyr != null) renderLyrics(true);
                        }),
                switchRow("Desenfoque", "Apágalo si tu teléfono va lento",
                        Store.flag(this, "blur", true), c -> {
                            Store.setFlag(this, "blur", c);
                            fullReady = false;
                        }),
                switchRow("Mantener la pantalla encendida", "Mientras ves la letra",
                        Store.flag(this, "awake", true), c -> {
                            Store.setFlag(this, "awake", c);
                            if (lyricsOpen()) {
                                if (c) getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                                else getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                            }
                        }),
                valueRow("Tamaño de la letra", sizes[Store.num(this, "lyrsz", 1)], () -> {
                    d.dismiss();
                    choice("Tamaño de la letra", sizes, Store.num(this, "lyrsz", 1), w -> {
                        Store.setNum(this, "lyrsz", w);
                        fullReady = false;
                    });
                }));
        list.addView(c3);

        // ---- Biblioteca
        list.addView(sectionTitle("BIBLIOTECA"));
        LinearLayout c4 = settingsCard();
        final int[] mins = {0, 10, 20, 30, 60};
        final String[] minNames = {"Mostrar todos", "Menos de 10 s", "Menos de 20 s", "Menos de 30 s", "Menos de 1 minuto"};
        int mi = 2;
        for (int i = 0; i < mins.length; i++) if (mins[i] == Store.num(this, "mindur", 20)) mi = i;
        final int fmi = mi;
        fill(c4,
                valueRow("Carpetas de música", "Elige qué carpetas cuentan", () -> {
                    d.dismiss();
                    pickFolders();
                }),
                valueRow("Ocultar audios cortos", fmi == 0 ? "Mostrar todos" : "Ocultar " + minNames[fmi].toLowerCase(), () -> {
                    d.dismiss();
                    choice("Ocultar audios cortos", minNames, fmi, w -> {
                        Store.setNum(this, "mindur", mins[w]);
                        load();
                    });
                }),
                valueRow("Actualizar biblioteca", "Buscar canciones nuevas", () -> {
                    d.dismiss();
                    ask();
                }));
        list.addView(c4);

        // ---- Apariencia
        list.addView(sectionTitle("APARIENCIA"));
        LinearLayout c5 = settingsCard();
        fill(c5,
                valueRow("Fuente", Fonts.name(this), () -> {
                    d.dismiss();
                    fontDialog();
                }),
                switchRow("Fondo de manchas de color", "En vez de la malla de la portada, usa 4 manchas de color que se mueven suave",
                        Store.flag(this, "bggrad", false), c -> {
                            Store.setFlag(this, "bggrad", c);
                            if (meshBd != null) meshBd.setStyle(c ? com.caleb.mimusica.nowplaying.BackdropKt.STYLE_GRADIENT : com.caleb.mimusica.nowplaying.BackdropKt.STYLE_MESH);
                        }),
                switchRow("Color según la portada", "El fondo y el acento cambian con cada canción",
                        Store.flag(this, "tintart", true), c -> {
                            Store.setFlag(this, "tintart", c);
                            themeFor = -1;
                            Track cur = svc == null ? null : svc.current();
                            if (!c) applyTheme(0);
                            else if (cur != null) Art.color(this, cur, col -> applyTheme(col));
                        }));
        list.addView(c5);

        // ---- General
        list.addView(sectionTitle("GENERAL"));
        LinearLayout c6 = settingsCard();
        String ver = "1.0";
        try {
            ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {
        }
        fill(c6,
                valueRow("Restablecer ajustes", "Vuelve todo a como venía (no borra tus canciones ni letras)", () -> {
                    d.dismiss();
                    new AlertDialog.Builder(this, R.style.MiDialog)
                            .setTitle("¿Restablecer los ajustes?")
                            .setPositiveButton("Restablecer", (dg, w) -> {
                                Store.resetSettings(this);
                                Normalizer.setEnabled(this, true);
                                Fonts.reset(this);
                                recreate();
                            })
                            .setNegativeButton("Cancelar", (dg, w) -> reopenSettings())
                            .setOnCancelListener(dg -> reopenSettings())
                            .show();
                }),
                valueRow("Mi Música", "Versión " + ver + " · reproductor sin internet", () -> { }));
        list.addView(c6);

        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(list);
        page.addView(sv, new LinearLayout.LayoutParams(MATCH, 0, 1f));
        d.setContentView(page);
        if (d.getWindow() != null) {
            d.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0xFF0E0F12));
            d.getWindow().setLayout(MATCH, MATCH);
            d.getWindow().setStatusBarColor(0xFF0E0F12);
        }
        d.show();
    }

    void sleepDialog() {
        final int[] mins = {0, 15, 30, 45, 60, 90};
        String[] names = {"Apagado", "15 minutos", "30 minutos", "45 minutos", "1 hora", "1 hora 30 min"};
        new AlertDialog.Builder(this, R.style.MiDialog)
                .setTitle("Temporizador para dormir")
                .setItems(names, (dg, w) -> {
                    if (svc != null) svc.setSleep(mins[w]);
                    Toast.makeText(this, mins[w] == 0 ? "Temporizador apagado"
                            : "La música se pausará en " + names[w], Toast.LENGTH_SHORT).show();
                    reopenSettings();
                })
                .setOnCancelListener(dg -> reopenSettings())
                .show();
    }

    /** Lista de fuentes: la predeterminada siempre primera; luego las que importaste; al final, importar otra. */
    void fontDialog() {
        final android.app.Dialog d = soft(new android.app.Dialog(this));
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        d.setOnCancelListener(dg -> reopenSettings());
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF202124);
        bg.setCornerRadius(dp(20));
        bg.setStroke(dp(1), 0x22FFFFFF);
        panel.setBackground(bg);
        panel.setPadding(0, dp(8), 0, dp(10));
        TextView title = tv("Fuente", 20, C_TXT, true);
        title.setPadding(dp(20), dp(10), dp(20), dp(2));
        panel.addView(title);
        TextView hint = tv("Elige una o importa la tuya (TTF, OTF, TTC o WOFF). Mantén presionada una para borrarla.", 12, C_MUT, false);
        hint.setPadding(dp(20), 0, dp(20), dp(6));
        panel.addView(hint);

        String act = Fonts.active(this);
        panel.addView(fontRow("Predeterminada del sistema", null, null, act == null, d));
        for (String f : Fonts.saved(this)) panel.addView(fontRow(Fonts.label(f), f, Fonts.sample(this, f), f.equals(act), d));
        panel.addView(menuDivider());
        panel.addView(menuItem(R.drawable.ic_add_font, "Importar fuente de mis archivos", d, () -> {
            Intent it = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            it.addCategory(Intent.CATEGORY_OPENABLE);
            it.setType("*/*");
            try {
                startActivityForResult(it, REQ_FONT);
            } catch (Exception e) {
                Toast.makeText(this, "No hay un explorador de archivos disponible", Toast.LENGTH_LONG).show();
            }
        }));
        ScrollView sv = new ScrollView(this);
        sv.addView(panel);
        d.setContentView(sv);
        if (d.getWindow() != null) {
            d.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
            d.getWindow().setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.92f), WRAP);
        }
        d.show();
    }

    View fontRow(String label, final String file, Typeface face, boolean on, final android.app.Dialog d) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(20), 0, dp(20), 0);
        TextView tx = one(tv(label, 17, 0xFFE8E8EC, false));
        if (face != null) tx.setTypeface(face);
        r.addView(tx, new LinearLayout.LayoutParams(0, WRAP, 1f));
        if (on) {
            TextView ck = tv("✓", 18, acc, true);
            r.addView(ck);
        }
        r.setOnClickListener(v -> {
            d.dismiss();
            if (on) return;
            Fonts.select(this, file);
            recreate();
        });
        if (file != null) {
            r.setOnLongClickListener(v -> {
                d.dismiss();
                new AlertDialog.Builder(this, R.style.MiDialog)
                        .setTitle("¿Borrar \"" + label + "\"?")
                        .setPositiveButton("Borrar", (dg, w) -> {
                            boolean was = on;
                            Fonts.delete(this, file);
                            if (was) recreate();
                            else fontDialog();
                        })
                        .setNegativeButton("Cancelar", null).show();
                return true;
            });
        }
        press(r);
        r.setLayoutParams(new LinearLayout.LayoutParams(MATCH, dp(52)));
        return r;
    }

    void importFont(final Uri uri) {
        Toast.makeText(this, "Importando fuente…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            final String err = Fonts.importFont(this, uri);
            h.post(() -> {
                if (err != null) {
                    Toast.makeText(this, err, Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(this, "Fuente aplicada ✓", Toast.LENGTH_SHORT).show();
                    recreate();
                }
            });
        }).start();
    }

    /* ====================== Carátulas y fotos de artista (internet) ====================== */

    interface PickCb { void pick(Covers.Cand c); }

    final java.util.concurrent.ExecutorService thumbEx = java.util.concurrent.Executors.newFixedThreadPool(3);

    /** Cuadrícula de opciones con miniaturas; al tocar una se llama a cb. */
    void showPicker(String title, ArrayList<Covers.Cand> cs, boolean circle, final Runnable restore, final Runnable gallery, final PickCb cb) {
        final android.app.Dialog d = soft(new android.app.Dialog(this));
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF202124);
        bg.setCornerRadius(dp(20));
        bg.setStroke(dp(1), 0x22FFFFFF);
        panel.setBackground(bg);
        panel.setPadding(dp(12), dp(14), dp(12), dp(12));
        TextView tt = tv(title, 19, C_TXT, true);
        tt.setPadding(dp(8), 0, dp(8), dp(2));
        panel.addView(tt);
        TextView sub = tv(cs.isEmpty() ? "No encontré nada en internet. Puedes elegir una imagen de tu galería." : "Toca la que quieras usar, o elige una de tu galería", 12, C_MUT, false);
        sub.setPadding(dp(8), 0, dp(8), dp(8));
        panel.addView(sub);
        int cell = (int) ((getResources().getDisplayMetrics().widthPixels * 0.92f - dp(24)) / 3) - dp(8);
        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        LinearLayout row = null;
        for (int i = 0; i < cs.size(); i++) {
            if (i % 3 == 0) {
                row = new LinearLayout(this);
                grid.addView(row, new LinearLayout.LayoutParams(MATCH, WRAP));
            }
            final Covers.Cand c = cs.get(i);
            LinearLayout it = new LinearLayout(this);
            it.setOrientation(LinearLayout.VERTICAL);
            it.setPadding(dp(4), dp(4), dp(4), dp(8));
            final ImageView iv = new ImageView(this);
            if (circle) makeCircle(iv);
            else round(iv, dp(10));
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            GradientDrawable ph = new GradientDrawable();
            ph.setColor(0xFF2E3036);
            iv.setBackground(ph);
            it.addView(iv, new LinearLayout.LayoutParams(cell, cell));
            TextView lb = tv(c.label, 11, C_MUT, false);
            lb.setMaxLines(2);
            lb.setEllipsize(TextUtils.TruncateAt.END);
            lb.setGravity(circle ? Gravity.CENTER : Gravity.START);
            it.addView(lb, new LinearLayout.LayoutParams(cell, WRAP));
            it.setOnClickListener(v -> {
                d.dismiss();
                cb.pick(c);
            });
            press(it);
            row.addView(it, new LinearLayout.LayoutParams(0, WRAP, 1f));
            thumbEx.execute(() -> {
                final Bitmap b = c.thumb.startsWith("local:") ? localArt(c.thumb, 300) : Covers.thumb(c.thumb);
                if (b != null) h.post(() -> iv.setImageBitmap(b));
            });
        }
        if (row != null) {
            int left = 3 - cs.size() % 3;
            if (left < 3) for (int k = 0; k < left; k++) row.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        }
        ScrollView sv = new ScrollView(this);
        sv.addView(grid);
        panel.addView(sv, new LinearLayout.LayoutParams(MATCH, 0, 1f));
        TextView gl = pill("Elegir de mi galería", v -> {
            d.dismiss();
            gallery.run();
        });
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(WRAP, dp(38));
        glp.topMargin = dp(8);
        glp.gravity = Gravity.CENTER_HORIZONTAL;
        panel.addView(gl, glp);
        if (restore != null) {
            TextView rs = pill("Volver a la original", v -> {
                d.dismiss();
                restore.run();
            });
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(WRAP, dp(38));
            rp.topMargin = dp(8);
            rp.gravity = Gravity.CENTER_HORIZONTAL;
            panel.addView(rs, rp);
        }
        d.setContentView(panel);
        if (d.getWindow() != null) {
            d.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
            d.getWindow().setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.92f),
                    (int) (getResources().getDisplayMetrics().heightPixels * 0.78f));
            d.getWindow().setDimAmount(0.6f);
        }
        d.show();
    }

    /** Después de cambiar una imagen: vuelve a dibujar todo lo que la usa. */
    void artChanged() {
        Art.refreshAll();
        musicAdapter.notifyDataSetChanged();
        searchAdapter.notifyDataSetChanged();
        libAdapter.notifyDataSetChanged();
        rebuildPlaylists();
        if (plOpen()) loadPlaylist();
        albumAdapter.notifyDataSetChanged();
        artistAdapter.notifyDataSetChanged();
        if (artistOpen() && !artTracks.isEmpty()) {
            Art.bindArtist(this, artPic, artSrc, artTracks.get(0), 400);
            artAdapter.notifyDataSetChanged();
        }
        rebuildHome();
        themeFor = -1;
        refresh();
        if (svc != null) svc.artChanged();
    }

    /** Muestra qué hay realmente dentro del archivo y qué lee Android (para ver por qué se ve una portada u otra). */
    void coverDiag(final Track t) {
        Toast.makeText(this, "Analizando el archivo…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            StringBuilder sb = new StringBuilder();
            sb.append(t.title).append(" — ").append(t.artist).append("\n");
            try (Cursor c = getContentResolver().query(t.uri(), new String[]{MediaStore.Audio.Media.DATA, MediaStore.Audio.Media.MIME_TYPE,
                    MediaStore.Audio.Media.DATE_MODIFIED, MediaStore.Audio.Media.SIZE}, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    sb.append("ruta: ").append(c.getString(0)).append("\nmime: ").append(c.getString(1))
                            .append("\nmodificado: ").append(new java.util.Date(c.getLong(2) * 1000L)).append("\nMediaStore tamaño: ").append(c.getLong(3)).append(" B\n");
                }
            } catch (Exception e) {
                sb.append("(no pude leer MediaStore: ").append(e).append(")\n");
            }
            sb.append("\n— Dentro del archivo —\n");
            java.io.File tmp = new java.io.File(getCacheDir(), "diag.tmp");
            try (java.io.InputStream in = getContentResolver().openInputStream(t.uri()); java.io.OutputStream o = new java.io.FileOutputStream(tmp)) {
                byte[] buf = new byte[65536];
                int n;
                while (in != null && (n = in.read(buf)) > 0) o.write(buf, 0, n);
                sb.append(TagCore.inspect(tmp));
                byte[] mine = TagCore.coverOf(tmp);
                sb.append("portada que lee la app (lector propio): ").append(mine == null ? "ninguna" : mine.length + " B " + TagCore.mimeOf(mine)).append("\n");
            } catch (Exception e) {
                sb.append("no pude leer el archivo: ").append(e).append("\n");
            } finally {
                tmp.delete();
            }
            byte[] sys = Art.embedded(this, t);
            sb.append("portada que lee Android (MediaMetadataRetriever): ").append(sys == null ? "ninguna" : sys.length + " B " + TagCore.mimeOf(sys)).append("\n");
            if (Build.VERSION.SDK_INT >= 29) {
                try {
                    Bitmap th = getContentResolver().loadThumbnail(t.uri(), new android.util.Size(512, 512), null);
                    sb.append("miniatura de Android (caché del sistema): ").append(th == null ? "ninguna" : th.getWidth() + "x" + th.getHeight()).append("\n");
                } catch (Exception e) {
                    sb.append("miniatura de Android: no hay\n");
                }
            }
            String[] priv = new java.io.File(getFilesDir(), "covers").list();
            sb.append("\n— En la app —\ncarátulas guardadas en la app: ").append(priv == null ? 0 : priv.length).append(" (ya no se usan)\n");
            sb.append("último guardado: ").append(lastWrite).append("\n");
            final String txt = sb.toString();
            h.post(() -> {
                TextView tv = new TextView(this);
                tv.setText(txt);
                tv.setTextSize(12);
                tv.setTypeface(android.graphics.Typeface.MONOSPACE);
                tv.setTextIsSelectable(true);
                tv.setPadding(dp(18), dp(10), dp(18), dp(4));
                ScrollView sv = new ScrollView(this);
                sv.addView(tv);
                new AlertDialog.Builder(this, R.style.MiDialog).setTitle("Diagnóstico de carátula").setView(sv).setPositiveButton("Cerrar", null).show();
            });
        }).start();
    }

    String lastWrite = "(todavía no has guardado nada en esta sesión)";

    void coverSearch(final Track t) {
        Toast.makeText(this, "Buscando carátulas…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            final ArrayList<Covers.Cand> cs = Covers.coverCandidates(Online.cleanTitle(t.title), Online.cleanArtist(t.artist), t.album);
            final boolean has = Art.embedded(this, t) != null;
            h.post(() -> {
                final java.io.File f = Art.coverTmp(this);          // temporal: la carátula se guarda dentro del archivo de música
                showPicker("Elige la carátula", cs, false, has ? () -> removeCover(t) : null,
                        () -> { imgTrack = t; pickImage(f); }, c -> saveImage(c, f, null, t));
            });
        }).start();
    }

    void artistSearch() {
        if (artSrc == null || artSrc.isEmpty()) return;
        final String name = artSrc;
        Toast.makeText(this, "Buscando fotos de " + name + "…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            final ArrayList<Covers.Cand> net = Covers.artistCandidates(Online.cleanArtist(name));
            h.post(() -> {
                // primero las carátulas de sus propias canciones (sin internet), luego las de internet
                final ArrayList<Covers.Cand> cs = new ArrayList<>();
                java.util.HashSet<Long> seenAl = new java.util.HashSet<>();
                for (Track tr : artTracks) {
                    long k = tr.albumId > 0 ? tr.albumId : -tr.id;
                    if (!seenAl.add(k) || cs.size() >= 12) continue;
                    Covers.Cand lc = new Covers.Cand();
                    lc.thumb = "local:" + tr.id;
                    lc.full = lc.thumb;
                    lc.label = (tr.album == null || tr.album.isEmpty() ? tr.title : tr.album) + " · tu canción";
                    cs.add(lc);
                }
                cs.addAll(net);
                final java.io.File f = Art.artistFile(this, name);
                showPicker("Foto de " + name, cs, true, f.exists() ? () -> {
                    f.delete();
                    artChanged();
                } : null, () -> pickImage(f), c -> saveImage(c, f, "Foto cambiada ✓"));
            });
        }).start();
    }

    /** Carátula de una de las canciones de la biblioteca (para usarla como foto del artista). */
    Bitmap localArt(String ref, int px) {
        try {
            long id = Long.parseLong(ref.substring(6));
            for (Track t : all) {
                if (t.id == id) return Art.decodeSync(this, t, px);
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    String saveLocal(String ref, java.io.File dst) {
        Bitmap b = localArt(ref, 1000);
        if (b == null) return "No pude leer esa carátula.";
        try (java.io.FileOutputStream fo = new java.io.FileOutputStream(dst)) {
            b.compress(Bitmap.CompressFormat.JPEG, 92, fo);
            return null;
        } catch (Exception e) {
            return "No se pudo guardar la imagen.";
        }
    }

    java.io.File imgDest;

    /** Abre la galería para elegir una imagen propia. */
    void pickImage(java.io.File dst) {
        imgDest = dst;
        Intent it = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        it.addCategory(Intent.CATEGORY_OPENABLE);
        it.setType("image/*");
        try {
            startActivityForResult(it, REQ_IMG);
        } catch (Exception e) {
            Toast.makeText(this, "No hay un explorador de archivos disponible", Toast.LENGTH_LONG).show();
        }
    }

    /** Escribe la carátula elegida dentro del archivo de música (MP3, FLAC y M4A). */
    /** Quita la carátula incrustada del archivo de música. */
    void removeCover(Track t) {
        TagWriter.Edits e = new TagWriter.Edits();
        e.cover = new byte[0];
        pendT = t;
        pendEd = e;
        doWrite();
    }

    void embedCover(Track t, java.io.File img) {
        if (t == null || img == null || !img.exists()) return;
        try {
            byte[] b = new byte[(int) img.length()];
            try (java.io.FileInputStream in = new java.io.FileInputStream(img)) {
                int n = 0;
                while (n < b.length) {
                    int r = in.read(b, n, b.length - n);
                    if (r < 0) break;
                    n += r;
                }
            }
            img.delete();                                    // ya está en memoria: no queda ninguna copia fuera del archivo de música
            TagWriter.Edits e = new TagWriter.Edits();
            e.cover = b;
            pendT = t;
            pendEd = e;
            doWrite();
        } catch (Exception ignored) { }
    }

    Track imgTrack;

    void saveImage(final Covers.Cand c, final java.io.File dst, final String ok) {
        saveImage(c, dst, ok, null);
    }

    void saveImage(final Covers.Cand c, final java.io.File dst, final String ok, final Track embedFor) {
        Toast.makeText(this, "Guardando…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            final String err = c.full.startsWith("local:") ? saveLocal(c.full, dst) : Covers.save(c.full, dst);
            h.post(() -> {
                if (err != null) {
                    Toast.makeText(this, err, Toast.LENGTH_LONG).show();
                } else if (embedFor != null) {
                    embedCover(embedFor, dst);                       // se escribe dentro del archivo; la pantalla se actualiza al terminar
                } else {
                    Toast.makeText(this, ok, Toast.LENGTH_SHORT).show();
                    artChanged();
                }
            });
        }).start();
    }

    /** Menú de la letra: corregir, editar y ajustar la sincronía. */
    void showLyricsMenu() {
        final android.app.Dialog d = soft(new android.app.Dialog(this));
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF202124);
        bg.setCornerRadius(dp(20));
        bg.setStroke(dp(1), 0x22FFFFFF);
        panel.setBackground(bg);
        panel.setPadding(0, dp(10), 0, dp(10));
        panel.addView(menuItem(R.drawable.ic_refresh, "Corregir letra (internet)", d, this::fetchOnline));
        panel.addView(menuItem(R.drawable.ic_edit, "Editar letra", d, this::editLyrics));
        if (lyr != null && lyr.times != null) {
            panel.addView(menuDivider());
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(20), dp(6), dp(20), dp(6));
            final TextView lab = tv(offsetText(), 13, C_MUT, false);
            lab.setGravity(Gravity.CENTER);
            row.addView(pill("−0,5 s", v -> {
                nudgeLyrics(-500);
                lab.setText(offsetText());
            }), new LinearLayout.LayoutParams(WRAP, dp(38)));
            lab.setOnClickListener(v -> {
                nudgeLyrics(Integer.MIN_VALUE);
                lab.setText(offsetText());
            });
            row.addView(lab, new LinearLayout.LayoutParams(0, WRAP, 1f));
            row.addView(pill("+0,5 s", v -> {
                nudgeLyrics(500);
                lab.setText(offsetText());
            }), new LinearLayout.LayoutParams(WRAP, dp(38)));
            panel.addView(row);
        }
        d.setContentView(panel);
        android.view.Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
            w.setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.86f), WRAP);
            w.setDimAmount(0.6f);
        }
        d.show();
        panel.setAlpha(0f);
        panel.setScaleX(0.94f);
        panel.setScaleY(0.94f);
        panel.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(0).setDuration(200)
                .setInterpolator(new DecelerateInterpolator()).start();
    }

    /** Busca la letra dentro del archivo de la canción (en segundo plano). */
    void loadLyrics(final Track t) {
        if (t.id == lyrFor) return;
        lyrFor = t.id;
        lyr = null;
        lyrIdx = -2;
        lyrRaw = null;
        lyrOff = Store.lyrOffset(this, t.id);
        lyricsCard.setVisibility(View.GONE);
        if (lyricsOpen() && !lyrKeep) closeLyrics();
        lyrKeep = false;
        lyrEx.execute(() -> {
            Lyrics.Doc d = null;
            String txt = Store.lyrText(this, t.id); // si la corregiste tú, manda la tuya
            String fileWords = null;
            if (txt == null) {
                try (java.io.InputStream in = getContentResolver().openInputStream(t.uri())) {
                    if (in != null) txt = Lyrics.read(in);
                } catch (Exception ignored) { }
                fileWords = Lyrics.extractWords(txt);   // tiempos palabra por palabra guardados dentro del archivo
                txt = Lyrics.stripWords(txt);
            }
            if (txt != null) d = Lyrics.parse(txt);
            String wd = Store.words(this, t.id);
            if (d != null) d.attachWords(wd != null ? wd : fileWords);
            final Lyrics.Doc fd = d;
            final String ft = txt;
            h.post(() -> {
                if (lyrFor != t.id) return;
                lyr = fd;
                lyrRaw = ft;
                if (fd == null) {
                    if (lyricsOpen()) closeLyrics();
                    lyrBody.setTextColor(0x99FFFFFF);
                    lyrBody.setText("No hay letra en el archivo.\nToca aquí para buscarla en internet.");
                    lyricsCard.setVisibility(View.VISIBLE);
                    return;
                }
                lyricsCard.setVisibility(View.VISIBLE);
                renderLyrics(true);
            });
        });
    }

    /* ====================== Carpetas ====================== */

    static String folderOf(String path) {
        int i = path == null ? -1 : path.lastIndexOf('/');
        return i > 0 ? path.substring(0, i) : "";
    }

    static String folderLabel(String dir) {
        String s = dir.replaceFirst("^/storage/emulated/\\d+/?", "");
        if (s.equals(dir)) s = dir.replaceFirst("^/storage/([^/]+)/?", "SD · ");
        return s.isEmpty() ? "Almacenamiento interno (raíz)" : s;
    }

    void pickFolders() {
        if (folderCount.isEmpty()) return;
        final ArrayList<String> paths = new ArrayList<>(folderCount.keySet());
        Collections.sort(paths, (a, b) -> folderLabel(a).compareToIgnoreCase(folderLabel(b)));
        HashMap<String, Boolean> on = Store.folderStates(this, paths);
        String[] labels = new String[paths.size()];
        final boolean[] checked = new boolean[paths.size()];
        for (int i = 0; i < paths.size(); i++) {
            labels[i] = folderLabel(paths.get(i)) + "  (" + folderCount.get(paths.get(i)) + ")";
            checked[i] = on.get(paths.get(i));
        }
        new AlertDialog.Builder(this, R.style.MiDialog)
                .setTitle("¿Qué carpetas son tu música?")
                .setMultiChoiceItems(labels, checked, (d, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton("Aplicar", (d, w) -> {
                    Store.setFolders(this, paths, checked);
                    applyLibrary();
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    /* ====================== Navegación ====================== */

    void showPage(int p) {
        closeArtist(false);
        int old = page;
        page = p;
        pageHome.setVisibility(p == 0 ? View.VISIBLE : View.GONE);
        pageSearch.setVisibility(p == 1 ? View.VISIBLE : View.GONE);
        pageLib.setVisibility(p == 2 ? View.VISIBLE : View.GONE);
        if (p != old) {
            fadeIn(p == 0 ? pageHome : (p == 1 ? pageSearch : pageLib), 0);
            pop(navIcon[p]);
        }
        for (int i = 0; i < 3; i++) {
            int col = i == p ? C_TXT : C_MUT;
            navIcon[i].setColorFilter(col);
            navLbl[i].setTextColor(col);
        }
        final InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (p == 1) {
            q.requestFocus();
            h.postDelayed(() -> {
                if (imm != null) imm.showSoftInput(q, 0);
            }, 120);
        } else if (imm != null) {
            imm.hideSoftInputFromWindow(q.getWindowToken(), 0);
        }
        if (p == 2) loadFavs();
        if (p == 0 && tab == 0) rebuildHome();
    }

    void styleChip(TextView t, boolean on) {
        t.setBackground(on ? rect(0xFFFFFFFF, dp(20)) : glass(dp(20)));
        t.setTextColor(on ? 0xFF000000 : C_TXT);
    }

    void showTab(int i) {
        closeArtist(false);
        closePlaylist(false);
        int old = tab;
        tab = i;
        for (int k = 0; k < 4; k++) styleChip(chips[k], k == i);
        homeScroll.setVisibility(i == 0 ? View.VISIBLE : View.GONE);
        musicList.setVisibility(i == 1 ? View.VISIBLE : View.GONE);
        albumGrid.setVisibility(i == 2 ? View.VISIBLE : View.GONE);
        artistGrid.setVisibility(i == 3 ? View.VISIBLE : View.GONE);
        if (i != old && i != 0) fadeIn(i == 1 ? musicList : (i == 2 ? albumGrid : artistGrid), 0);
        if (i == 0) rebuildHome(i != old);
    }

    boolean reopenPlayer;
    TextView outTxt;
    ImageButton outBtn;

    /** Nombre de la salida de audio activa (audífonos Bluetooth, cable, USB…) o «Este teléfono». */
    String outName() {
        if (svc != null && svc.phoneForced()) return "Este teléfono";
        try {
            android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
            for (android.media.AudioDeviceInfo d : am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)) {
                int ty = d.getType();
                if (ty == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || ty == android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET
                        || ty == android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES || ty == android.media.AudioDeviceInfo.TYPE_USB_HEADSET
                        || ty == android.media.AudioDeviceInfo.TYPE_USB_DEVICE || ty == android.media.AudioDeviceInfo.TYPE_HEARING_AID
                        || (android.os.Build.VERSION.SDK_INT >= 31 && ty == android.media.AudioDeviceInfo.TYPE_BLE_HEADSET)) {
                    CharSequence n = d.getProductName();
                    if (n != null && n.toString().trim().length() > 0) return n.toString();
                    return "Audífonos";
                }
            }
        } catch (Throwable ignored) { }
        return "Este teléfono";
    }

    void updateOut() {
        String n = outName();
        if (outTxt != null) outTxt.setText(n);
        if (outBtn != null) outBtn.setImageResource(n.equals("Este teléfono") ? R.drawable.ic_out_phone : R.drawable.ic_out_buds);
    }

    /** Salidas externas conectadas (audífonos, cable, USB). */
    java.util.ArrayList<android.media.AudioDeviceInfo> outDevices() {
        java.util.ArrayList<android.media.AudioDeviceInfo> l = new java.util.ArrayList<>();
        try {
            android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
            for (android.media.AudioDeviceInfo d : am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)) {
                int ty = d.getType();
                if (ty == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || ty == android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET
                        || ty == android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES || ty == android.media.AudioDeviceInfo.TYPE_USB_HEADSET
                        || ty == android.media.AudioDeviceInfo.TYPE_HEARING_AID
                        || (android.os.Build.VERSION.SDK_INT >= 31 && ty == android.media.AudioDeviceInfo.TYPE_BLE_HEADSET)) l.add(d);
            }
        } catch (Throwable ignored) { }
        return l;
    }

    View outRow(int icon, String title, String sub, boolean on, View.OnClickListener ck) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(10), dp(16), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(on ? 0xFF3A3D44 : 0xFF2B2D33);
        bg.setCornerRadius(dp(16));
        row.setBackground(bg);
        ImageView ic = new ImageView(this);
        ic.setImageResource(icon);
        ic.setColorFilter(0xFFFFFFFF);
        ic.setPadding(dp(10), dp(10), dp(10), dp(10));
        GradientDrawable cb = new GradientDrawable();
        cb.setShape(GradientDrawable.OVAL);
        cb.setColor(0xFF4A4D55);
        ic.setBackground(cb);
        row.addView(ic, new LinearLayout.LayoutParams(dp(44), dp(44)));
        LinearLayout tx = new LinearLayout(this);
        tx.setOrientation(LinearLayout.VERTICAL);
        tx.addView(one(tv(title, 16, 0xFFFFFFFF, false)));
        if (sub != null) tx.addView(one(tv(sub, 12, 0x99FFFFFF, false)));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, WRAP, 1f);
        tp.leftMargin = dp(14);
        row.addView(tx, tp);
        if (on) {
            ImageView ck2 = new ImageView(this);
            ck2.setImageResource(R.drawable.ic_check);
            ck2.setColorFilter(0xFFFFFFFF);
            row.addView(ck2, new LinearLayout.LayoutParams(dp(24), dp(24)));
        }
        if (ck != null) { row.setOnClickListener(ck); press(row); }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH, WRAP);
        lp.topMargin = dp(8);
        row.setLayoutParams(lp);
        return row;
    }

    /** Hoja «Salida de audio»: teléfono, audífonos conectados, Cast y volumen. */
    void showOutput() {
        final android.app.Dialog d = soft(new android.app.Dialog(this));
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF202124);
        bg.setCornerRadius(dp(22));
        bg.setStroke(dp(1), 0x22FFFFFF);
        panel.setBackground(meshBd != null ? meshBd.glass(dp(22), dp(1), 90) : bg);   // vidrio esmerilado sobre el fondo de Now Playing
        panel.setPadding(dp(16), dp(16), dp(16), dp(16));
        if (meshBd != null && android.os.Build.VERSION.SDK_INT >= 31 && d.getWindow() != null) {   // Android 12+: además se desenfoca de verdad lo que queda detrás de la ventana
            try {
                d.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
                d.getWindow().getAttributes().setBlurBehindRadius(28);
            } catch (Throwable ignored) { }
        }
        panel.addView(tv("Salida de audio", 18, 0xFFFFFFFF, true));

        final java.util.ArrayList<android.media.AudioDeviceInfo> devs = outDevices();
        final boolean forced = svc != null && svc.phoneForced();
        panel.addView(outRow(R.drawable.ic_phone, "Este teléfono", null, devs.isEmpty() || forced, v -> {
            android.media.AudioDeviceInfo sp = null;
            try {
                android.media.AudioManager am2 = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
                for (android.media.AudioDeviceInfo x : am2.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)) {
                    if (x.getType() == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) sp = x;
                }
            } catch (Throwable ignored) { }
            if (svc != null) svc.setOutput(sp);
            if (android.os.Build.VERSION.SDK_INT < 28) Toast.makeText(this, "Esta versión de Android no deja elegir la salida desde la app", Toast.LENGTH_LONG).show();
            d.dismiss();
            h.postDelayed(this::updateOut, 300);
        }));
        for (final android.media.AudioDeviceInfo x : devs) {
            CharSequence nm = x.getProductName();
            String name = nm == null || nm.toString().trim().isEmpty() ? "Audífonos" : nm.toString();
            panel.addView(outRow(R.drawable.ic_out_buds, name, forced ? null : "Sonando aquí", !forced, v -> {
                if (svc != null) svc.setOutput(null);
                d.dismiss();
                h.postDelayed(this::updateOut, 300);
            }));
            break;
        }
        panel.addView(outRow(R.drawable.ic_cast, "Transmitir", "Chromecast y altavoces Google Cast", false, v -> {
            d.dismiss();
            try {
                startActivity(new Intent("com.android.settings.panel.action.MEDIA_OUTPUT"));
            } catch (Throwable e1) {
                try {
                    startActivity(new Intent(android.provider.Settings.ACTION_CAST_SETTINGS));
                } catch (Throwable e2) {
                    Toast.makeText(this, "No pude abrir las opciones de transmisión", Toast.LENGTH_SHORT).show();
                }
            }
        }));

        LinearLayout vr = new LinearLayout(this);
        vr.setGravity(Gravity.CENTER_VERTICAL);
        vr.setPadding(dp(16), dp(6), dp(16), dp(6));
        GradientDrawable vb = new GradientDrawable();
        vb.setColor(0xFF2B2D33);
        vb.setCornerRadius(dp(16));
        vr.setBackground(vb);
        ImageView vi = new ImageView(this);
        vi.setImageResource(R.drawable.ic_vol_high);
        vi.setColorFilter(0x99FFFFFF);
        vr.addView(vi, new LinearLayout.LayoutParams(dp(22), dp(22)));
        final android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
        SeekBar vs = new SeekBar(this);
        vs.setMax(am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC));
        vs.setProgress(am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC));
        vs.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int p, boolean user) {
                if (user) am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, p, 0);
            }
            @Override public void onStartTrackingTouch(SeekBar b) { }
            @Override public void onStopTrackingTouch(SeekBar b) { syncVolume(); }
        });
        LinearLayout.LayoutParams vsp = new LinearLayout.LayoutParams(0, dp(40), 1f);
        vsp.leftMargin = dp(10);
        vr.addView(vs, vsp);
        LinearLayout.LayoutParams vrp = new LinearLayout.LayoutParams(MATCH, WRAP);
        vrp.topMargin = dp(8);
        panel.addView(vr, vrp);

        d.setContentView(panel);
        android.view.Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
            w.setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.92f), WRAP);
            w.setGravity(Gravity.BOTTOM);
            w.setDimAmount(0.55f);
        }
        d.show();
        panel.setTranslationY(dp(60));
        panel.setAlpha(0f);
        panel.animate().translationY(0).alpha(1f).setDuration(220).setInterpolator(new DecelerateInterpolator()).start();
    }

    Object outCb;   // AudioDeviceCallback (solo existe desde Android 6)

    @android.annotation.TargetApi(23)
    android.media.AudioDeviceCallback makeOutCb() {
        return new android.media.AudioDeviceCallback() {
            @Override public void onAudioDevicesAdded(android.media.AudioDeviceInfo[] a) { updateOut(); }
            @Override public void onAudioDevicesRemoved(android.media.AudioDeviceInfo[] a) { updateOut(); }
        };
    }
    TextView landX;

    /** Al girar el teléfono la pantalla se reconstruye: se recuerda si el reproductor estaba abierto. */
    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        try { out.putBoolean("po", player != null && playerOpen()); } catch (Throwable ignored) { }
    }

    boolean playerOpen() {
        return player.getVisibility() == View.VISIBLE;
    }

    void openPlayer() {
        if (svc == null || svc.current() == null) return;
        player.animate().cancel();
        player.setVisibility(View.VISIBLE);
        landSync(true);
        if (meshBd != null) navTint(meshBd.preview(0));
        syncVolume();
        player.setTranslationY(root.getHeight() * 0.35f);
        player.setAlpha(0f);
        player.setScaleX(0.94f);
        player.setScaleY(0.94f);
        player.animate().translationY(0).alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(0).setDuration(560)
                .setInterpolator(SPRING_SOFT).start();
        refresh();
    }

    void closePlayer() {
        player.animate().translationY(root.getHeight() * 0.35f).alpha(0f).scaleX(0.96f).scaleY(0.96f).setStartDelay(0).setDuration(280)
                .setInterpolator(EASE_IN)
                .withEndAction(() -> {
                    player.setVisibility(View.GONE);
                    player.setAlpha(1f);
                    player.setScaleX(1f);
                    player.setScaleY(1f);
                    landSync(false);
                    setNavColor(C_BG);
                }).start();
    }

    @Override
    public void onBackPressed() {
        if (lyricsOpen() && !land()) closeLyrics();
        else if (playerOpen()) closePlayer();
        else if (plOpen()) closePlaylist(true);
        else if (artistOpen()) closeArtist(true);
        else if (page != 0) showPage(0);
        else if (tab != 0) showTab(0);
        else moveTaskToBack(true);
    }

    /* ====================== Inicio ====================== */

    View sectionHeader(String title, final Runnable seeAll) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(16), dp(18), dp(16), dp(10));
        r.addView(tv(title, 19, C_TXT, true), new LinearLayout.LayoutParams(0, WRAP, 1f));
        TextView all2 = tv("Ver todo", 12, C_MUT, false);
        all2.setPadding(dp(8), dp(4), 0, dp(4));
        all2.setOnClickListener(v -> seeAll.run());
        r.addView(all2);
        return r;
    }

    HorizontalScrollView hscroll() {
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout r = new LinearLayout(this);
        r.setPadding(dp(16), 0, dp(4), 0);
        hs.addView(r);
        return hs;
    }

    void addItem(HorizontalScrollView hs, View item, int w) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, WRAP);
        p.rightMargin = dp(12);
        ((LinearLayout) hs.getChildAt(0)).addView(item, p);
    }

    View card(Track art, String t1, String t2, View.OnClickListener ck) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        ImageView iv = new ImageView(this);
        round(iv, dp(14));
        Art.bind(this, iv, art, 320);
        c.addView(iv, new LinearLayout.LayoutParams(dp(110), dp(110)));
        TextView a = one(tv(t1, 13, C_TXT, true));
        TextView b = one(tv(t2, 11, C_MUT, false));
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(MATCH, WRAP);
        ap.topMargin = dp(6);
        c.addView(a, ap);
        c.addView(b, new LinearLayout.LayoutParams(MATCH, WRAP));
        c.setOnClickListener(ck);
        press(c);
        return c;
    }

    View artistCard(final Group g) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setGravity(Gravity.CENTER_HORIZONTAL);
        ImageView iv = new ImageView(this);
        makeCircle(iv);
        Art.bindArtist(this, iv, g.name, g.tracks.get(0), 320);
        c.addView(iv, new LinearLayout.LayoutParams(dp(80), dp(80)));
        TextView a = one(tv(g.name, 12, C_TXT, false));
        a.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(MATCH, WRAP);
        ap.topMargin = dp(8);
        c.addView(a, ap);
        c.setOnClickListener(v -> openArtist(g));
        press(c);
        return c;
    }

    /* ====================== Perfil de artista ====================== */

    void buildArtist() {
        artFade = new Fade(tint, C_BG, 0.55f);
        artBox = new LinearLayout(this);
        artBox.setOrientation(LinearLayout.VERTICAL);
        artBox.setBackground(artFade);
        artBox.setClickable(true); // no deja pasar toques a la pantalla de atrás
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(8), dp(8), dp(8), 0);
        ImageButton back = ib(R.drawable.ic_down, C_TXT);
        back.setRotation(90f);
        back.setOnClickListener(v -> closeArtist(true));
        top.addView(back, new LinearLayout.LayoutParams(dp(44), dp(44)));
        artBox.addView(top);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);
        head.setGravity(Gravity.CENTER_HORIZONTAL);
        head.setPadding(dp(16), dp(4), dp(16), dp(12));
        artPic = new ImageView(this);
        makeCircle(artPic);
        head.addView(artPic, new LinearLayout.LayoutParams(dp(150), dp(150)));
        artName = tv("", 26, C_TXT, true);
        artName.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(MATCH, WRAP);
        np.topMargin = dp(14);
        head.addView(artName, np);
        artCount = tv("", 13, C_MUT, false);
        artCount.setGravity(Gravity.CENTER);
        head.addView(artCount, new LinearLayout.LayoutParams(MATCH, WRAP));
        TextView photoBtn = pill("Buscar foto del artista", v -> artistSearch());
        LinearLayout.LayoutParams pbp = new LinearLayout.LayoutParams(WRAP, dp(36));
        pbp.topMargin = dp(10);
        head.addView(photoBtn, pbp);
        LinearLayout btns = new LinearLayout(this);
        btns.setGravity(Gravity.CENTER);
        artPlay = tv("Reproducir", 14, 0xFF000000, true);
        artPlay.setGravity(Gravity.CENTER);
        artPlay.setOnClickListener(v -> playArtist(false));
        press(artPlay);
        artShuf = tv("Aleatorio", 14, C_TXT, true);
        artShuf.setGravity(Gravity.CENTER);
        artShuf.setBackground(glass(dp(24)));
        artShuf.setOnClickListener(v -> playArtist(true));
        press(artShuf);
        LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(dp(140), dp(46));
        b1.rightMargin = dp(6);
        LinearLayout.LayoutParams b2 = new LinearLayout.LayoutParams(dp(140), dp(46));
        b2.leftMargin = dp(6);
        btns.addView(artPlay, b1);
        btns.addView(artShuf, b2);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(MATCH, WRAP);
        bp.topMargin = dp(16);
        head.addView(btns, bp);

        artAdapter = new TrackAdapter(artTracks);
        artList = new ListView(this);
        artList.setDivider(null);
        artList.setSelector(android.R.color.transparent);
        artList.setVerticalScrollBarEnabled(false);
        artList.addHeaderView(head, null, false);
        artList.setAdapter(artAdapter);
        artList.setOnItemClickListener((p, v, pos, id) -> {
            int i = pos - artList.getHeaderViewsCount();
            if (i >= 0 && i < artTracks.size()) playList(artTracks, i, artSrc);
        });
        artList.setOnItemLongClickListener((p, v, pos, id) -> {
            int i = pos - artList.getHeaderViewsCount();
            if (i >= 0 && i < artTracks.size()) showTrackMenu(artTracks.get(i));
            return true;
        });
        artBox.addView(artList, new LinearLayout.LayoutParams(MATCH, 0, 1f));
        artBox.setVisibility(View.GONE);
    }

    boolean artistOpen() {
        return artBox != null && artBox.getVisibility() == View.VISIBLE;
    }

    void openArtist(Group g) {
        artTracks.clear();
        artTracks.addAll(g.tracks);
        Collections.sort(artTracks, (x, y) -> {
            int d = x.album.compareToIgnoreCase(y.album);
            if (d != 0) return d;
            if (x.trackNo != y.trackNo) return Integer.compare(x.trackNo, y.trackNo);
            return x.title.compareToIgnoreCase(y.title);
        });
        artSrc = g.name;
        artName.setText(g.name);
        int n = artTracks.size();
        artCount.setText(n + (n == 1 ? " canción" : " canciones"));
        Art.bindArtist(this, artPic, g.name, artTracks.get(0), 400);
        artFade.setTop(tint);
        GradientDrawable pb = new GradientDrawable();
        pb.setColor(acc);
        pb.setCornerRadius(dp(24));
        artPlay.setBackground(pb);
        artAdapter.notifyDataSetChanged();
        artList.setSelection(0);
        artBox.animate().cancel();
        artBox.setVisibility(View.VISIBLE);
        fadeIn(artBox, 0);
    }

    void closeArtist(boolean anim) {
        if (!artistOpen()) return;
        artBox.animate().cancel();
        if (!anim) {
            artBox.setVisibility(View.GONE);
            return;
        }
        artBox.animate().alpha(0f).translationY(dp(16)).setStartDelay(0).setDuration(200)
                .setInterpolator(new AccelerateInterpolator())
                .withEndAction(() -> artBox.setVisibility(View.GONE)).start();
    }

    void playArtist(boolean shuffleIt) {
        if (artTracks.isEmpty() || svc == null) return;
        if (shuffleIt) {
            svc.shuffle = true;
            playList(artTracks, artRnd.nextInt(artTracks.size()), artSrc);
        } else {
            svc.shuffle = false;
            playList(artTracks, 0, artSrc);
        }
    }

    View emptyView() {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.VERTICAL);
        b.setGravity(Gravity.CENTER_HORIZONTAL);
        b.setPadding(dp(24), dp(48), dp(24), dp(24));
        TextView t = tv(emptyText, 15, C_MUT, false);
        t.setGravity(Gravity.CENTER);
        b.addView(t);
        TextView bt = tv("Buscar música otra vez", 14, 0xFF000000, true);
        bt.setPadding(dp(20), dp(10), dp(20), dp(10));
        bt.setBackground(rect(acc, dp(22)));
        bt.setOnClickListener(v -> ask());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(WRAP, WRAP);
        lp.topMargin = dp(18);
        b.addView(bt, lp);
        return b;
    }

    void rebuildHome() {
        rebuildHome(false);
    }

    void rebuildHome(boolean anim) {
        if (homeBox == null) return;
        greetTv.setText(greeting());
        homeBox.removeAllViews();
        if (all.isEmpty()) {
            homeBox.addView(emptyView());
            return;
        }

        ArrayList<Track> rec = new ArrayList<>();
        for (Long rid : Store.recents(this)) {
            Track t = byId.get(rid);
            if (t != null) rec.add(t);
            if (rec.size() >= 12) break;
        }
        final String recTitle = rec.isEmpty() ? "Para empezar" : "Escuchado recientemente";
        if (rec.isEmpty()) {
            ArrayList<Track> sh = new ArrayList<>(all);
            Collections.shuffle(sh, new Random(dayKey()));
            rec.addAll(sh.subList(0, Math.min(12, sh.size())));
        }
        final ArrayList<Track> recF = rec;
        homeBox.addView(sectionHeader(recTitle, () -> showTab(1)));
        HorizontalScrollView hs1 = hscroll();
        for (int i = 0; i < recF.size(); i++) {
            final int pos = i;
            Track t = recF.get(i);
            addItem(hs1, card(t, t.title, t.artist, v -> playList(recF, pos, recTitle)), dp(110));
        }
        homeBox.addView(hs1);

        if (!artists.isEmpty()) {
            homeBox.addView(sectionHeader("Artistas que te gustan", () -> showTab(3)));
            HorizontalScrollView hs2 = hscroll();
            for (int i = 0; i < Math.min(10, artists.size()); i++) {
                addItem(hs2, artistCard(artists.get(i)), dp(88));
            }
            homeBox.addView(hs2);
        }

        if (!albums.isEmpty()) {
            ArrayList<Group> rc = new ArrayList<>(albums);
            Collections.shuffle(rc, new Random(dayKey()));
            homeBox.addView(sectionHeader("Álbumes recomendados", () -> showTab(2)));
            HorizontalScrollView hs3 = hscroll();
            for (int i = 0; i < Math.min(10, rc.size()); i++) {
                final Group g = rc.get(i);
                addItem(hs3, card(g.tracks.get(0), g.name, g.sub, v -> playGroup(g)), dp(110));
            }
            homeBox.addView(hs3);
        }
        if (anim) {
            for (int k = 0; k < homeBox.getChildCount(); k++) fadeIn(homeBox.getChildAt(k), 45L * k);
        }
    }

    /* ====================== Búsqueda y favoritas ====================== */

    void filterSearch() {
        String s = q.getText().toString().trim().toLowerCase(Locale.ROOT);
        searchRes.clear();
        for (Track t : all) {
            if (s.isEmpty() || t.title.toLowerCase(Locale.ROOT).contains(s)
                    || t.artist.toLowerCase(Locale.ROOT).contains(s)
                    || t.album.toLowerCase(Locale.ROOT).contains(s)) {
                searchRes.add(t);
            }
        }
        searchAdapter.notifyDataSetChanged();
    }

    void loadFavs() {
        java.util.Set<String> ids = Store.favs(this);
        favs.clear();
        for (Track t : all) {
            if (ids.contains(String.valueOf(t.id))) favs.add(t);
        }
        libAdapter.notifyDataSetChanged();
        libInfo.setText(favs.size() + (favs.size() == 1 ? " canción favorita" : " canciones favoritas"));
        libEmpty.setVisibility(favs.isEmpty() ? View.VISIBLE : View.GONE);
        rebuildPlaylists();
    }

    /* ====================== Playlists ====================== */

    LinearLayout plBox, plRows;
    ListView plListV;
    TrackAdapter plAdapter;
    final ArrayList<Track> plTracks = new ArrayList<>();
    ImageView plPic;
    TextView plName, plCount, plPlay, plShuf;
    Fade plFade;
    long plCurId = -1, menuPlId = -1;

    /** Foto de la playlist: la que elegiste o, si no hay, la portada de su primera canción. */
    void bindPlCover(ImageView iv, Playlists.P p, int px) {
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        java.io.File f = Playlists.coverFile(this, p.id);
        if (f.exists()) {
            try {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(f.getPath(), o);
                int s = 1;
                while (o.outWidth / (s * 2) >= px && o.outHeight / (s * 2) >= px) s *= 2;
                o.inJustDecodeBounds = false;
                o.inSampleSize = s;
                Bitmap b = BitmapFactory.decodeFile(f.getPath(), o);
                if (b != null) {
                    iv.setTag(null);
                    iv.setImageBitmap(b);
                    return;
                }
            } catch (Exception ignored) { }
        }
        for (long id : p.ids) {
            Track t = byId.get(id);
            if (t != null) {
                Art.bind(this, iv, t, px);
                return;
            }
        }
        iv.setTag(null);
        iv.setImageResource(R.drawable.ic_note_ph);
    }

    void rebuildPlaylists() {
        if (plRows == null) return;
        plRows.removeAllViews();
        for (final Playlists.P p : Playlists.all(this)) {
            LinearLayout r = new LinearLayout(this);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(dp(16), dp(6), dp(16), dp(6));
            ImageView iv = new ImageView(this);
            round(iv, dp(8));
            iv.setBackgroundColor(C_CARD);
            bindPlCover(iv, p, 128);
            r.addView(iv, new LinearLayout.LayoutParams(dp(54), dp(54)));
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.addView(one(tv(p.name, 15, C_TXT, true)));
            int n = 0;
            for (long id : p.ids) if (byId.containsKey(id)) n++;
            col.addView(one(tv("Playlist · " + n + (n == 1 ? " canción" : " canciones"), 12, C_MUT, false)));
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, WRAP, 1f);
            cp.leftMargin = dp(12);
            r.addView(col, cp);
            r.setOnClickListener(v -> openPlaylist(p.id));
            r.setOnLongClickListener(v -> { playlistMenu(p.id); return true; });
            press(r);
            plRows.addView(r, new LinearLayout.LayoutParams(MATCH, WRAP));
        }
    }

    /** Pide un nombre y crea la playlist. Si viene una canción, la agrega; si no, abre la playlist nueva. */
    void newPlaylist(final Track add) {
        final EditText e = new EditText(this);
        e.setHint("Nombre de la playlist");
        e.setSingleLine(true);
        e.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        FrameLayout box = new FrameLayout(this);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(e, new FrameLayout.LayoutParams(MATCH, WRAP));
        new AlertDialog.Builder(this, R.style.MiDialog)
                .setTitle("Nueva playlist")
                .setView(box)
                .setPositiveButton("Crear", (d, w) -> {
                    String n = e.getText().toString().trim();
                    if (n.isEmpty()) n = "Mi playlist";
                    Playlists.P p = Playlists.create(this, n);
                    rebuildPlaylists();
                    if (add != null) {
                        Playlists.add(this, p.id, java.util.Collections.singletonList(add.id));
                        rebuildPlaylists();
                        Toast.makeText(this, "Agregada a «" + n + "»", Toast.LENGTH_SHORT).show();
                    } else {
                        openPlaylist(p.id);
                    }
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    /** Lista de playlists para elegir a cuál agregar esta canción. */
    void addToPlaylist(final Track t) {
        final ArrayList<Playlists.P> l = Playlists.all(this);
        String[] names = new String[l.size() + 1];
        names[0] = "＋ Nueva playlist";
        for (int i = 0; i < l.size(); i++) names[i + 1] = l.get(i).name;
        new AlertDialog.Builder(this, R.style.MiDialog)
                .setTitle("Agregar a playlist")
                .setItems(names, (d, i) -> {
                    if (i == 0) {
                        newPlaylist(t);
                        return;
                    }
                    Playlists.P p = l.get(i - 1);
                    int n = Playlists.add(this, p.id, java.util.Collections.singletonList(t.id));
                    Toast.makeText(this, n == 0 ? "Ya estaba en «" + p.name + "»" : "Agregada a «" + p.name + "»",
                            Toast.LENGTH_SHORT).show();
                    rebuildPlaylists();
                    if (plOpen() && plCurId == p.id) loadPlaylist();
                })
                .show();
    }

    /** Elegir varias canciones de tu música con buscador y agregarlas. */
    void addSongs(final long plId) {
        final Playlists.P p = Playlists.get(this, plId);
        if (p == null) return;
        final java.util.HashSet<Long> sel = new java.util.HashSet<>();
        final ArrayList<Track> shown = new ArrayList<>();
        final EditText e = new EditText(this);
        e.setHint("Buscar canción o artista");
        e.setSingleLine(true);
        final ListView lv = new ListView(this);
        final BaseAdapter ad = new BaseAdapter() {
            @Override public int getCount() { return shown.size(); }
            @Override public Object getItem(int i) { return shown.get(i); }
            @Override public long getItemId(int i) { return i; }
            @Override
            public View getView(int i, View v, ViewGroup parent) {
                android.widget.CheckedTextView c = v instanceof android.widget.CheckedTextView
                        ? (android.widget.CheckedTextView) v : new android.widget.CheckedTextView(MainActivity.this);
                Track t = shown.get(i);
                c.setText(t.title + " · " + t.artist);
                c.setSingleLine(true);
                c.setEllipsize(android.text.TextUtils.TruncateAt.END);
                c.setTextColor(C_TXT);
                c.setTextSize(15);
                c.setPadding(dp(16), dp(12), dp(16), dp(12));
                c.setCheckMarkDrawable(android.R.drawable.checkbox_off_background);
                c.setChecked(sel.contains(t.id) || p.ids.contains(t.id));
                c.setAlpha(p.ids.contains(t.id) ? 0.45f : 1f);
                c.setCheckMarkDrawable(c.isChecked() ? R.drawable.ic_check : 0);
                return c;
            }
        };
        final Runnable fill = () -> {
            String s = e.getText().toString().trim().toLowerCase(Locale.ROOT);
            shown.clear();
            for (Track t : all) {
                if (s.isEmpty() || t.title.toLowerCase(Locale.ROOT).contains(s)
                        || t.artist.toLowerCase(Locale.ROOT).contains(s)) shown.add(t);
            }
        };
        fill.run();
        lv.setAdapter(ad);
        lv.setOnItemClickListener((pp, v, i, id) -> {
            Track t = shown.get(i);
            if (p.ids.contains(t.id)) return;
            if (!sel.remove(t.id)) sel.add(t.id);
            ad.notifyDataSetChanged();
        });
        e.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable x) { fill.run(); ad.notifyDataSetChanged(); }
        });
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(8), dp(16), 0);
        box.addView(e, new LinearLayout.LayoutParams(MATCH, WRAP));
        box.addView(lv, new LinearLayout.LayoutParams(MATCH, (int) (getResources().getDisplayMetrics().heightPixels * 0.5f)));
        new AlertDialog.Builder(this, R.style.MiDialog)
                .setTitle("Agregar canciones")
                .setView(box)
                .setPositiveButton("Agregar", (d, w) -> {
                    int n = Playlists.add(this, plId, new ArrayList<>(sel));
                    if (n > 0) Toast.makeText(this, n + (n == 1 ? " canción agregada" : " canciones agregadas"), Toast.LENGTH_SHORT).show();
                    rebuildPlaylists();
                    if (plOpen() && plCurId == plId) loadPlaylist();
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    void renamePlaylist(final long id) {
        final Playlists.P p = Playlists.get(this, id);
        if (p == null) return;
        final EditText e = new EditText(this);
        e.setText(p.name);
        e.setSingleLine(true);
        e.setSelection(p.name.length());
        FrameLayout box = new FrameLayout(this);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(e, new FrameLayout.LayoutParams(MATCH, WRAP));
        new AlertDialog.Builder(this, R.style.MiDialog)
                .setTitle("Cambiar nombre")
                .setView(box)
                .setPositiveButton("Guardar", (d, w) -> {
                    String n = e.getText().toString().trim();
                    if (n.isEmpty()) return;
                    p.name = n;
                    Playlists.update(this, p);
                    rebuildPlaylists();
                    if (plOpen() && plCurId == id) loadPlaylist();
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    void deletePlaylist(final long id) {
        final Playlists.P p = Playlists.get(this, id);
        if (p == null) return;
        new AlertDialog.Builder(this, R.style.MiDialog)
                .setTitle("Eliminar playlist")
                .setMessage("«" + p.name + "» se borrará. Tus canciones NO se borran.")
                .setPositiveButton("Eliminar", (d, w) -> {
                    Playlists.delete(this, id);
                    closePlaylist(false);
                    rebuildPlaylists();
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    /** Menú de la playlist: añadir canciones, cambiar foto, renombrar, eliminar. */
    void playlistMenu(final long id) {
        final android.app.Dialog d = soft(new android.app.Dialog(this));
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF202124);
        bg.setCornerRadius(dp(20));
        bg.setStroke(dp(1), 0x22FFFFFF);
        panel.setBackground(bg);
        panel.setPadding(0, dp(10), 0, dp(10));
        panel.addView(menuItem(R.drawable.ic_plus, "Agregar canciones", d, () -> addSongs(id)));
        panel.addView(menuItem(R.drawable.ic_edit, "Cambiar nombre", d, () -> renamePlaylist(id)));
        panel.addView(menuItem(R.drawable.ic_folder, "Cambiar foto", d, () -> pickImage(Playlists.coverFile(this, id))));
        if (Playlists.coverFile(this, id).exists()) {
            panel.addView(menuItem(R.drawable.ic_remove, "Quitar foto", d, () -> {
                Playlists.coverFile(this, id).delete();
                rebuildPlaylists();
                if (plOpen()) loadPlaylist();
            }));
        }
        panel.addView(menuDivider());
        panel.addView(menuItem(R.drawable.ic_trash, "Eliminar playlist", d, () -> deletePlaylist(id)));
        d.setContentView(panel);
        android.view.Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
            w.setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.9f), WRAP);
            w.setDimAmount(0.6f);
        }
        d.show();
    }

    void buildPlaylist() {
        plFade = new Fade(tint, C_BG, 0.55f);
        plBox = new LinearLayout(this);
        plBox.setOrientation(LinearLayout.VERTICAL);
        plBox.setBackground(plFade);
        plBox.setClickable(true);
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(8), dp(8), dp(8), 0);
        ImageButton back = ib(R.drawable.ic_down, C_TXT);
        back.setRotation(90f);
        back.setOnClickListener(v -> closePlaylist(true));
        top.addView(back, new LinearLayout.LayoutParams(dp(44), dp(44)));
        top.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        ImageButton add = ib(R.drawable.ic_plus, C_TXT);
        add.setOnClickListener(v -> addSongs(plCurId));
        top.addView(add, new LinearLayout.LayoutParams(dp(44), dp(44)));
        ImageButton more = ib(R.drawable.ic_more, C_TXT);
        more.setOnClickListener(v -> playlistMenu(plCurId));
        top.addView(more, new LinearLayout.LayoutParams(dp(44), dp(44)));
        plBox.addView(top);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);
        head.setGravity(Gravity.CENTER_HORIZONTAL);
        head.setPadding(dp(16), dp(4), dp(16), dp(12));
        plPic = new ImageView(this);
        round(plPic, dp(16));
        plPic.setBackgroundColor(C_CARD);
        plPic.setOnClickListener(v -> pickImage(Playlists.coverFile(this, plCurId)));
        head.addView(plPic, new LinearLayout.LayoutParams(dp(170), dp(170)));
        plName = tv("", 26, C_TXT, true);
        plName.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(MATCH, WRAP);
        np.topMargin = dp(14);
        head.addView(plName, np);
        plCount = tv("", 13, C_MUT, false);
        plCount.setGravity(Gravity.CENTER);
        head.addView(plCount, new LinearLayout.LayoutParams(MATCH, WRAP));
        LinearLayout btns = new LinearLayout(this);
        btns.setGravity(Gravity.CENTER);
        plPlay = tv("Reproducir", 14, 0xFF000000, true);
        plPlay.setGravity(Gravity.CENTER);
        plPlay.setOnClickListener(v -> playPlaylist(false));
        press(plPlay);
        plShuf = tv("Aleatorio", 14, C_TXT, true);
        plShuf.setGravity(Gravity.CENTER);
        plShuf.setBackground(glass(dp(24)));
        plShuf.setOnClickListener(v -> playPlaylist(true));
        press(plShuf);
        LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(dp(140), dp(46));
        b1.rightMargin = dp(6);
        LinearLayout.LayoutParams b2 = new LinearLayout.LayoutParams(dp(140), dp(46));
        b2.leftMargin = dp(6);
        btns.addView(plPlay, b1);
        btns.addView(plShuf, b2);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(MATCH, WRAP);
        bp.topMargin = dp(16);
        head.addView(btns, bp);

        plAdapter = new TrackAdapter(plTracks);
        plListV = new ListView(this);
        plListV.setDivider(null);
        plListV.setSelector(android.R.color.transparent);
        plListV.setVerticalScrollBarEnabled(false);
        plListV.addHeaderView(head, null, false);
        plListV.setAdapter(plAdapter);
        plListV.setOnItemClickListener((p, v, pos, id) -> {
            int i = pos - plListV.getHeaderViewsCount();
            if (i >= 0 && i < plTracks.size()) playList(plTracks, i, plName.getText().toString());
        });
        plListV.setOnItemLongClickListener((p, v, pos, id) -> {
            int i = pos - plListV.getHeaderViewsCount();
            if (i >= 0 && i < plTracks.size()) {
                menuPlId = plCurId;
                showTrackMenu(plTracks.get(i));
            }
            return true;
        });
        plBox.addView(plListV, new LinearLayout.LayoutParams(MATCH, 0, 1f));
        plBox.setVisibility(View.GONE);
    }

    boolean plOpen() {
        return plBox != null && plBox.getVisibility() == View.VISIBLE;
    }

    void loadPlaylist() {
        Playlists.P p = Playlists.get(this, plCurId);
        if (p == null) {
            closePlaylist(false);
            return;
        }
        plTracks.clear();
        for (long id : p.ids) {
            Track t = byId.get(id);
            if (t != null) plTracks.add(t);
        }
        plName.setText(p.name);
        int n = plTracks.size();
        plCount.setText(n == 0 ? "Vacía · toca + para agregar canciones" : n + (n == 1 ? " canción" : " canciones"));
        bindPlCover(plPic, p, 400);
        plAdapter.notifyDataSetChanged();
    }

    void openPlaylist(long id) {
        plCurId = id;
        plFade.setTop(tint);
        GradientDrawable pb = new GradientDrawable();
        pb.setColor(acc);
        pb.setCornerRadius(dp(24));
        plPlay.setBackground(pb);
        loadPlaylist();
        plListV.setSelection(0);
        plBox.animate().cancel();
        plBox.setVisibility(View.VISIBLE);
        fadeIn(plBox, 0);
    }

    void closePlaylist(boolean anim) {
        if (!plOpen()) return;
        plBox.animate().cancel();
        if (!anim) {
            plBox.setVisibility(View.GONE);
            return;
        }
        plBox.animate().alpha(0f).translationY(dp(16)).setStartDelay(0).setDuration(200)
                .setInterpolator(new AccelerateInterpolator())
                .withEndAction(() -> plBox.setVisibility(View.GONE)).start();
    }

    void playPlaylist(boolean shuffleIt) {
        if (plTracks.isEmpty() || svc == null) return;
        svc.shuffle = shuffleIt;
        playList(plTracks, shuffleIt ? artRnd.nextInt(plTracks.size()) : 0, plName.getText().toString());
    }

    /* ====================== Reproducción ====================== */

    @Override
    public void onServiceConnected(ComponentName n, IBinder b) {
        svc = ((PlayerService.LocalBinder) b).get();
        svc.onChange = this::refresh;
        tryRestore();
        refresh();
        if (reopenPlayer) { reopenPlayer = false; openPlayer(); }
    }

    /** Al abrir la app, deja la última canción en el minuto y segundo donde se quedó (en pausa). */
    void tryRestore() {
        if (restoreTried || svc == null || all.isEmpty()) return;
        restoreTried = true;
        if (svc.current() != null) return;
        long last = Store.lastId(this);
        if (last < 0) return;
        ArrayList<Track> q = new ArrayList<>();
        int idx = -1;
        for (Long id : Store.queueIds(this)) {
            Track t = byId.get(id);
            if (t == null) continue;
            if (t.id == last) idx = q.size();
            q.add(t);
        }
        if (idx < 0) {
            Track t = byId.get(last);
            if (t == null) return;
            q.clear();
            q.add(t);
            idx = 0;
        }
        svc.restore(q, idx, Store.lastPos(this), Store.lastSrc(this),
                Store.lastShuffle(this), Store.lastRepeat(this));
    }

    @Override
    public void onServiceDisconnected(ComponentName n) {
        svc = null;
    }

    void startSvc() {
        Intent i = new Intent(this, PlayerService.class).setAction(PlayerService.A_INIT);
        try {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
            else startService(i);
        } catch (Exception ignored) { }
    }

    void playList(ArrayList<Track> list, int pos, String src) {
        if (svc == null || list.isEmpty()) return;
        startSvc();
        svc.playQueue(new ArrayList<>(list), pos, src);
    }

    void playGroup(Group g) {
        playList(g.tracks, 0, g.name);
    }

    void toggle() {
        if (svc == null) return;
        if (svc.current() == null) {
            playList(all, 0, "Mi música");
            return;
        }
        if (!svc.isPlaying()) startSvc();
        svc.toggle();
    }

    /* ====================== Permisos y biblioteca ====================== */

    /** Android 5.x (API 22) no tiene permisos en ejecución: ahí se conceden al instalar. */
    boolean hasPerm(String p) {
        if (Build.VERSION.SDK_INT >= 23) return checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED;
        return checkPermission(p, android.os.Process.myPid(), android.os.Process.myUid()) == PackageManager.PERMISSION_GRANTED;
    }

    void askPerms(String[] p, int code) {
        if (Build.VERSION.SDK_INT >= 23) { requestPermissions(p, code); return; }
        final int[] r = new int[p.length];
        for (int i = 0; i < p.length; i++) r[i] = hasPerm(p[i]) ? PackageManager.PERMISSION_GRANTED : PackageManager.PERMISSION_DENIED;
        final String[] pp = p;
        final int c = code;
        h.post(() -> onRequestPermissionsResult(c, pp, r));
    }

    String audioPerm() {
        return Build.VERSION.SDK_INT >= 33
                ? Manifest.permission.READ_MEDIA_AUDIO
                : Manifest.permission.READ_EXTERNAL_STORAGE;
    }

    void ask() {
        if (hasPerm(audioPerm())) {
            load();
            if (Build.VERSION.SDK_INT >= 33
                    && !hasPerm(Manifest.permission.POST_NOTIFICATIONS)) {
                askPerms(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 2);
            }
            return;
        }
        if (Build.VERSION.SDK_INT >= 33) {
            askPerms(new String[]{audioPerm(), Manifest.permission.POST_NOTIFICATIONS}, 1);
        } else {
            askPerms(new String[]{audioPerm()}, 1);
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        if (Build.VERSION.SDK_INT >= 23) super.onRequestPermissionsResult(code, perms, res);
        if (code == 2) return;
        if (code == 3) {
            if (res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) doWrite();
            else pendT = null;
            return;
        }
        if (code == 4) {
            if (res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) tryDelete();
            else delT = null;
            return;
        }
        if (hasPerm(audioPerm())) {
            load();
        } else {
            emptyText = "Necesito permiso para leer tu música.";
            rebuildHome();
        }
    }

    void load() {
        new Thread(() -> {
            ArrayList<Track> r = new ArrayList<>();
            String sel = "(" + MediaStore.Audio.Media.IS_MUSIC + "!=0 OR "
                    + MediaStore.Audio.Media.MIME_TYPE + " LIKE 'audio/mpeg') AND "
                    + MediaStore.Audio.Media.DURATION + ">=" + (Store.num(this, "mindur", 20) * 1000);
            try (Cursor c = getContentResolver().query(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    new String[]{MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE,
                            MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.ALBUM,
                            MediaStore.Audio.Media.ALBUM_ID, MediaStore.Audio.Media.DURATION,
                            MediaStore.Audio.Media.TRACK, MediaStore.Audio.Media.DATA},
                    sel, null, MediaStore.Audio.Media.TITLE + " COLLATE NOCASE ASC")) {
                if (c != null) {
                    while (c.moveToNext()) {
                        String ar = c.getString(2);
                        if (ar == null || ar.equals("<unknown>")) ar = "Artista desconocido";
                        String al = c.getString(3);
                        if (al == null || al.equals("<unknown>")) al = "";
                        r.add(new Track(c.getLong(0), c.getString(1), ar, al,
                                c.getLong(4), c.getLong(5), c.getInt(6), folderOf(c.getString(7))));
                    }
                }
            } catch (Exception ignored) { }
            h.post(() -> {
                raw.clear();
                raw.addAll(r);
                applyLibrary();
            });
        }).start();
    }

    void applyLibrary() {
        folderCount.clear();
        for (Track t : raw) {
            Integer n = folderCount.get(t.folder);
            folderCount.put(t.folder, n == null ? 1 : n + 1);
        }
        HashMap<String, Boolean> on = Store.folderStates(this, folderCount.keySet());
        all.clear();
        for (Track t : raw) {
            if (on.get(t.folder)) all.add(t);
        }
        byId.clear();
        for (Track t : all) byId.put(t.id, t);

        LinkedHashMap<String, Group> am = new LinkedHashMap<>();
        LinkedHashMap<String, Group> rm = new LinkedHashMap<>();
        for (Track t : all) {
            String ak = t.albumId > 0 ? "a" + t.albumId : "n" + t.album;
            Group g = am.get(ak);
            if (g == null) {
                g = new Group(t.album.isEmpty() ? "Álbum desconocido" : t.album, t.artist);
                am.put(ak, g);
            }
            g.tracks.add(t);
            Group a = rm.get(t.artist);
            if (a == null) {
                a = new Group(t.artist, "");
                rm.put(t.artist, a);
            }
            a.tracks.add(t);
        }
        albums.clear();
        albums.addAll(am.values());
        Collections.sort(albums, (x, y) -> x.name.compareToIgnoreCase(y.name));
        for (Group g : albums) {
            Collections.sort(g.tracks, (x, y) -> x.trackNo != y.trackNo
                    ? Integer.compare(x.trackNo, y.trackNo)
                    : x.title.compareToIgnoreCase(y.title));
        }
        artists.clear();
        artists.addAll(rm.values());
        final HashMap<String, Integer> pc = new HashMap<>();
        for (Group a : artists) pc.put(a.name, Store.plays(this, a.name));
        Collections.sort(artists, (x, y) -> {
            int d = pc.get(y.name) - pc.get(x.name);
            if (d != 0) return d;
            d = y.tracks.size() - x.tracks.size();
            return d != 0 ? d : x.name.compareToIgnoreCase(y.name);
        });

        emptyText = all.isEmpty()
                ? (raw.isEmpty() ? "No encontré música en tu teléfono."
                : "No hay canciones en las carpetas activas.\nToca el icono de carpeta (arriba) para elegir cuáles usar.")
                : "";
        musicAdapter.notifyDataSetChanged();
        albumAdapter.notifyDataSetChanged();
        artistAdapter.notifyDataSetChanged();
        filterSearch();
        loadFavs();
        rebuildHome(true);
        tryRestore();
        if (svc != null) svc.refreshTracks(byId);
        refresh();
    }

    /* ====================== Estado en pantalla ====================== */

    void refreshHeart(Track t) {
        boolean f = Store.isFav(this, t.id);
        pHeart.setImageResource(f ? R.drawable.ic_heart : R.drawable.ic_heart_o);
        pHeart.setColorFilter(f ? acc : 0xCCFFFFFF);
    }

    void refresh() {
        if (svc == null) return;
        Track t = svc.current();
        boolean pl = svc.isPlaying();
        landArtScale(pl);
        boolean miniWas = mini.getVisibility() == View.VISIBLE;
        mini.setVisibility(t == null ? View.GONE : View.VISIBLE);
        if (t != null && !miniWas) fadeIn(mini, 0);
        if (t != null) {
            miniTitle.setText(t.title);
            miniSub.setText(t.artist);
            Art.bind(this, miniArt, t, 128);
            pTitle.setText(t.title);
            pArtist.setText(land() && t.album != null && !t.album.trim().isEmpty() && !t.album.startsWith("<")
                    ? t.artist + " — " + t.album : t.artist);
            pSource.setText("Reproduciendo desde " + svc.source);
            Art.bind(this, pArt, t, 1000);
            if (t.id != themeFor) {
                themeFor = t.id;
                final Track tt = t;
                fadeIn(pTitle, 0);
                fadeIn(pArtist, 60);
                fadeIn(miniTitle, 0);
                fadeIn(miniSub, 40);
                final float artBase = land() ? landArtTarget : 1f;
                pArt.setScaleX(0.92f * artBase);
                pArt.setScaleY(0.92f * artBase);
                pArt.animate().scaleX(artBase).scaleY(artBase).setStartDelay(0).setDuration(340)
                        .setInterpolator(new DecelerateInterpolator()).start();
                Art.color(this, tt, col -> {
                    if (themeFor == tt.id) applyTheme(col);
                });
            }
            refreshHeart(t);
            loadLyrics(t);
            Track n = svc.nextTrack();
            nextCard.setVisibility(n == null || land() ? View.GONE : View.VISIBLE);
            if (n != null) {
                nTitle.setText(n.title);
                nArtist.setText(n.artist);
                Art.bind(this, nArt, n, 128);
            }
        } else if (playerOpen()) {
            closePlayer();
        }
        int icon = pl ? R.drawable.ic_pause : R.drawable.ic_play;
        miniPlay.setImageResource(icon);
        pPlay.setImageResource(icon);
        if (pl != lastPl) {
            lastPl = pl;
            pop(miniPlay);
        }
        pShuf.setColorFilter(svc.shuffle ? acc : C_MUT);
        pRep.setImageResource(svc.repeat == 2 ? R.drawable.ic_repeat_one : R.drawable.ic_repeat);
        pRep.setColorFilter(svc.repeat > 0 ? acc : C_MUT);
        musicAdapter.notifyDataSetChanged();
        searchAdapter.notifyDataSetChanged();
        libAdapter.notifyDataSetChanged();
        artAdapter.notifyDataSetChanged();
        tick();
    }

    void setW(View v, float w) {
        LinearLayout.LayoutParams l = (LinearLayout.LayoutParams) v.getLayoutParams();
        if (l.weight != w) {
            l.weight = w;
            v.setLayoutParams(l);
        }
    }

    void tick() {
        if (svc == null) return;
        updateLocate();
        if (lyr != null && (playerOpen() || lyricsOpen())) renderLyrics(false);
        if (lyr != null && playerOpen() && !lyricsOpen()) startMini();
        int d = svc.dur(), p = svc.pos();
        if (mini.getVisibility() == View.VISIBLE) {
            float f = d > 0 ? Math.min(1f, (float) p / d) : 0f;
            miniFill.animate().scaleX(f).setStartDelay(0).setDuration(300).setInterpolator(lin).start();
        }
        if (!dragging && playerOpen()) {
            pSeek.setMax(Math.max(d, 1));
            if (Build.VERSION.SDK_INT >= 24) pSeek.setProgress(p, true);
            else pSeek.setProgress(p);
            pCur.setText(fmt(p));
            pDur.setText("-" + fmt(Math.max(0, d - p)));
            syncVolume();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (Build.VERSION.SDK_INT >= 23) {
            try {
                if (outCb == null) outCb = makeOutCb();
                ((android.media.AudioManager) getSystemService(AUDIO_SERVICE)).registerAudioDeviceCallback((android.media.AudioDeviceCallback) outCb, h);
            } catch (Throwable ignored) { }
        }
        updateOut();
        refresh();
        if (page == 0 && tab == 0 && !all.isEmpty()) rebuildHome();
        h.post(ticker);
    }

    @Override
    protected void onPause() {
        if (svc != null) svc.savePos();
        h.removeCallbacks(ticker);
        if (Build.VERSION.SDK_INT >= 23 && outCb != null) {
            try {
                ((android.media.AudioManager) getSystemService(AUDIO_SERVICE)).unregisterAudioDeviceCallback((android.media.AudioDeviceCallback) outCb);
            } catch (Throwable ignored) { }
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (svc != null) svc.onChange = null;
        try {
            unbindService(this);
        } catch (Exception ignored) { }
        super.onDestroy();
    }
}
