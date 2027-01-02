package com.caleb.mimusica;

/**
 * Reloj de la letra, portado de LyricClock.kt de BitChord (misma lógica y mismos valores).
 * Corre solo en cada cuadro y las mediciones del reproductor lo CORRIGEN, no lo fijan:
 *  1. Cada medición se fecha por cuándo se tomó, no por cuándo se vio.
 *  2. Solo un salto anunciado (buscar, siguiente, anterior) puede mover la letra hacia atrás.
 *  3. La última medición, llevada a la velocidad aprendida, es dónde está la canción; la letra se acerca corriendo
 *     hasta 25 % más rápido o 50 % más lento, nunca parada ni hacia atrás.
 * Tiempos en milisegundos del reloj System.nanoTime.
 */
final class LyricClock {
    static final double OUTLIER_MS = 250.0, RATE_SLACK = 0.2, UNSETTLED_RATE_SLACK = 0.75;
    static final int MAX_REJECTIONS = 2, HISTORY = 16;
    static final double MIN_RATE_SPAN_MS = 900.0, RATE_WINDOW_MS = 4000.0, MIN_PAIR_SPAN_MS = 300.0, PAIR_LEARNING = 0.5;
    static final double MIN_RATE = 0.25, MAX_RATE = 4.0;
    static final double CORRECTION_MS = 600.0, MAX_SLEW = 0.25, MAX_SLOW = 0.5;
    static final double GLIDE_FROM_MS = 300.0, GLIDE_MS = 260.0, GLIDE_MAX_MS = 2000.0, LOST_MS = 3000.0;

    double displayedMs;
    private double lastNowMs = Double.NaN;
    private long lastReportMs = Long.MIN_VALUE;
    private double lastSampledAtMs = Double.NaN;
    private double heldAtMs = Double.NEGATIVE_INFINITY;
    private Long heldDiscontinuity = null, lastDiscontinuity = null;
    private boolean jumpPending = false;
    private double anchorAtMs = Double.NaN, anchorMs = 0.0;
    private double rate = 1.0;
    private final double[] historyAt = new double[HISTORY], historyMs = new double[HISTORY];
    private int historySize = 0;
    private boolean rateSettled = false;
    private double suspectAtMs = Double.NaN;
    private long suspectMs = 0L;
    private int rejections = 0;
    private double glideStartMs = Double.NaN, glideOffsetMs = 0.0;
    private boolean correctionGlide = false;

    LyricClock(long startMs) { displayedMs = startMs; }

    void restart() {
        lastNowMs = Double.NaN;
        jumpPending = false;
        glideStartMs = Double.NaN;
        clearSuspect();
    }

    /** La reproducción no avanza: se muestra tal cual (o se queda donde estaba si no hubo salto). */
    void hold(long positionMs, double nowMs, long discontinuity) {
        boolean same = (heldDiscontinuity != null ? heldDiscontinuity : lastDiscontinuity) != null
                && (heldDiscontinuity != null ? heldDiscontinuity : lastDiscontinuity) == discontinuity;
        restart();
        if (!same) displayedMs = positionMs;
        heldAtMs = nowMs;
        heldDiscontinuity = discontinuity;
    }

    long frame(double nowMs, long reportedMs, double sampledAtMs, long discontinuity) {
        boolean firstOfRun = Double.isNaN(lastNowMs);
        if (lastDiscontinuity == null || lastDiscontinuity != discontinuity) {
            if (lastDiscontinuity != null && !firstOfRun) jumpPending = true;
            lastDiscontinuity = discontinuity;
        }
        boolean isNew = reportedMs != lastReportMs || (!Double.isNaN(sampledAtMs) && sampledAtMs != lastSampledAtMs);
        lastReportMs = reportedMs;
        lastSampledAtMs = sampledAtMs;
        if (firstOfRun) {
            lastNowMs = nowMs;
            boolean resuming = heldDiscontinuity != null && heldDiscontinuity == discontinuity;
            heldDiscontinuity = null;
            double takenAt = (Double.isNaN(sampledAtMs) || sampledAtMs <= heldAtMs) ? nowMs : Math.min(sampledAtMs, nowMs);
            anchor(takenAt, reportedMs, false);
            double target = targetAt(nowMs);
            if (!resuming || target >= displayedMs) displayedMs = target;
            return (long) displayedMs;
        }
        double dt = Math.max(0.0, nowMs - lastNowMs);
        lastNowMs = nowMs;
        advance(nowMs, dt);
        if (isNew) {
            double takenAt = Double.isNaN(sampledAtMs) ? nowMs : Math.min(sampledAtMs, nowMs);
            double previousTarget = targetAt(nowMs);
            if (takenAt >= anchorAtMs || jumpPending) take(nowMs, takenAt, reportedMs);
            if (correctionGlide && !Double.isNaN(glideStartMs) && targetAt(nowMs) < previousTarget) glideStartMs = Double.NaN;
        }
        return (long) displayedMs;
    }

    private void take(double nowMs, double takenAt, long reportedMs) {
        if (jumpPending) {
            jumpPending = false;
            clearSuspect();
            anchor(takenAt, reportedMs, false);
            jumpTo(nowMs);
            return;
        }
        double elapsed = takenAt - anchorAtMs;
        if (Math.abs(reportedMs - (anchorMs + elapsed * rate)) <= tolerance(elapsed)) {
            clearSuspect();
            anchor(takenAt, reportedMs, true);
            return;
        }
        double sinceSuspect = takenAt - suspectAtMs;
        boolean agrees = !Double.isNaN(suspectAtMs) && sinceSuspect >= 0
                && Math.abs(reportedMs - (suspectMs + sinceSuspect * rate)) <= tolerance(sinceSuspect);
        rejections++;
        if (agrees) {
            double firstAt = suspectAtMs;
            long first = suspectMs;
            clearSuspect();
            anchor(firstAt, first, false);
            anchor(takenAt, reportedMs, true);
        } else if (rejections > MAX_REJECTIONS) {
            clearSuspect();
            anchor(takenAt, reportedMs, false);
        } else {
            suspectAtMs = takenAt;
            suspectMs = reportedMs;
        }
    }

    private double tolerance(double elapsedMs) {
        return OUTLIER_MS + Math.abs(elapsedMs) * (rateSettled ? RATE_SLACK : UNSETTLED_RATE_SLACK);
    }

    private void anchor(double atMs, long positionMs, boolean continues) {
        anchorAtMs = atMs;
        anchorMs = positionMs;
        if (!continues) historySize = 0;
        if (historySize == HISTORY) {
            System.arraycopy(historyAt, 1, historyAt, 0, HISTORY - 1);
            System.arraycopy(historyMs, 1, historyMs, 0, HISTORY - 1);
            historySize--;
        }
        historyAt[historySize] = atMs;
        historyMs[historySize] = anchorMs;
        historySize++;
        learnRate();
    }

    private void learnRate() {
        int newest = historySize - 1;
        if (newest < 1) return;
        int oldest = 0;
        while (oldest < newest && historyAt[newest] - historyAt[oldest] > RATE_WINDOW_MS) oldest++;
        double span = historyAt[newest] - historyAt[oldest];
        if (span >= MIN_RATE_SPAN_MS) {
            rate = Math.max(MIN_RATE, Math.min(MAX_RATE, (historyMs[newest] - historyMs[oldest]) / span));
            rateSettled = true;
            return;
        }
        double pairSpan = historyAt[newest] - historyAt[newest - 1];
        if (!rateSettled && pairSpan >= MIN_PAIR_SPAN_MS) {
            double measured = Math.max(MIN_RATE, Math.min(MAX_RATE, (historyMs[newest] - historyMs[newest - 1]) / pairSpan));
            rate += (measured - rate) * PAIR_LEARNING;
        }
    }

    private void clearSuspect() {
        suspectAtMs = Double.NaN;
        rejections = 0;
    }

    private void advance(double nowMs, double dt) {
        double target = targetAt(nowMs);
        double step = dt * rate;
        double error = target - (displayedMs + step);
        if (!Double.isNaN(glideStartMs)) {
            double progress = (nowMs - glideStartMs) / GLIDE_MS;
            if (progress >= 1.0) {
                displayedMs = target;
                glideStartMs = Double.NaN;
            } else {
                displayedMs = target + glideOffsetMs * (1.0 - smoothstep(progress));
            }
        } else if (error <= -LOST_MS || error >= LOST_MS) {
            displayedMs = target;
        } else if (error >= GLIDE_FROM_MS) {
            startGlide(nowMs - dt, displayedMs - (target - step), true);
            displayedMs = target + glideOffsetMs * (1.0 - smoothstep(dt / GLIDE_MS));
        } else {
            double closing = error * (dt / (dt + CORRECTION_MS));
            displayedMs += step + Math.max(-MAX_SLOW * step, Math.min(MAX_SLEW * step, closing));
        }
    }

    private void jumpTo(double nowMs) {
        double offset = displayedMs - targetAt(nowMs);
        if (Math.abs(offset) > GLIDE_MAX_MS) {
            displayedMs = targetAt(nowMs);
            glideStartMs = Double.NaN;
        } else {
            startGlide(nowMs, offset, false);
        }
    }

    private void startGlide(double startMs, double offsetMs, boolean correction) {
        glideStartMs = startMs;
        glideOffsetMs = offsetMs;
        correctionGlide = correction;
    }

    private double targetAt(double atMs) { return anchorMs + (atMs - anchorAtMs) * rate; }

    private static double smoothstep(double f) {
        double t = Math.max(0.0, Math.min(1.0, f));
        return t * t * (3.0 - 2.0 * t);
    }
}
