package dev.nxnative.android;

import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.BatteryManager;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

/**
 * Switch 1 / Pocket Dock pause overlay drawn in the exact 1280x720 design space
 * of nx2android (overlay_layout.h / gfx_vk_present.c):
 * - Transparent 16:9 card with a pink border on the left letting the paused game frame show through
 * - Monospace typography scaled to the display (works identically at 1080p, 1440p, and 4K)
 * - Hold A (or touch) for 1 s on "Volver al inicio" to fill the bar and return to Pocket Dock
 */
final class PocketPauseMenu extends View {
    private static final int P_BG = 0xFF0B0C0F;
    private static final int P_SURF = 0xFF15171C;
    private static final int P_SURF2 = 0xFF23262E;
    private static final int P_ACC = 0xFFFF4F8B;
    private static final int P_TEXT = 0xFFF2F3F5;
    private static final int P_DIM = 0xFFA3A8B3;
    private static final int P_INK = 0xFF14060C;
    private static final int P_HOME = 0xFF1A1015;
    private static final int P_HOMET = 0xFFFFB3CB;
    private static final int P_GREEN = 0xFF7FE0A0;
    private static final int P_YELLOW = 0xFFF0D36A;
    private static final int P_RED = 0xFFFF8A8A;
    private static final int P_CHIP = 0xFF1B1E24;

    private static final long HOLD_HOME_MS = 1000;
    private static final String[] RES_VALS = {"1280x720", "1600x900", "1920x1080", "2560x1440"};
    private static final String[] RES_NAMES = {"720p", "900p", "1080p", "1440p"};
    private static final String[] UPS_SHORT = {"Nearest", "Bilinear", "FSR 1", "Native", "SGSR 1"};

    // Page 0: 0=Continuar, 1=Video, 2=Audio, 3=Volver al inicio (at bottom row=6)
    // Page 1 (Video): 0=< Video, 1=Resolución, 2=Upscaler, 3=Mantener 60 fps, 4=Mostrar FPS
    // Page 2 (Audio): 0=< Audio, 1=Silenciar juego, 2=Salida de audio
    private final GameActivity act;
    private final String gameId;
    private final SidePanel advanced;
    private boolean muted = false;
    private int audioIdx = 0;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint clearPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rf = new RectF();

    private boolean open;
    private int page = 0;
    private int sel = 0;
    private int confirm = KeyEvent.KEYCODE_BUTTON_B, back = KeyEvent.KEYCODE_BUTTON_A;
    private int stickHeld = PadPanel.NONE, heldDir = PadPanel.NONE, repeats;
    private long holdStart = -1;
    private boolean holdingTouch = false;

    private int batTemp = 0, batPct = -1;
    private boolean isDocked = false;

    private final Runnable repeat = this::repeatTick;
    private final Runnable holdTick = this::updateHold;
    Runnable onOpen, onClose;

    PocketPauseMenu(GameActivity a, String gameId, SidePanel advanced) {
        super(a);
        this.act = a;
        this.gameId = gameId;
        this.advanced = advanced;
        setLayerType(LAYER_TYPE_HARDWARE, null);
        clearPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
        Typeface px = Typeface.MONOSPACE;   // Pocket Dock's pause type: Fusion Pixel (the console look of its other games' pause menu; OFL, assets/fonts), monospace without it
        try { px = Typeface.createFromAsset(a.getAssets(), "fonts/fusion-pixel.ttf"); } catch (Exception ignored) { }
        paint.setTypeface(px);
        setClickable(true);
        setFocusable(true);
        setVisibility(GONE);
    }

    private void refreshStatus() {
        Intent bat = act.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (bat != null) {
            batTemp = bat.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10;
            int lvl = bat.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = bat.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            batPct = lvl >= 0 && scale > 0 ? (lvl * 100 / scale) : -1;
        }
        isDocked = act.getWindow().getDecorView().getDisplay() != null && act.getWindow().getDecorView().getDisplay().getDisplayId() != 0;
    }

    private int rowCount() { return page == 0 ? 4 : page == 1 ? 5 : 3; }

    private boolean isShowFps() { return Prefs.overlay(act) && Prefs.overlayItem(act, "fps"); }

    private String audioOutLabel() {
        android.media.AudioManager am = (android.media.AudioManager) act.getSystemService(android.content.Context.AUDIO_SERVICE);
        if (am == null) return "Predeterminado";
        android.media.AudioDeviceInfo[] devs = am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS);
        if (devs == null || devs.length == 0 || audioIdx <= 0 || audioIdx > devs.length) return "Predeterminado";
        CharSequence n = devs[audioIdx - 1].getProductName();
        return n != null && n.length() > 0 ? n.toString() : "Salida " + audioIdx;
    }

    private int visualRow(int idx) {
        if (page == 0 && idx == 3) return 6;   // Volver al inicio sits at bottom (y=600)
        return idx;
    }

    private void rowRect(float W, float H, int vrow, float[] r) {
        float s = Math.min(W / 1280f, H / 720f), ox = (W - 1280f * s) / 2f, oy = (H - 720f * s) / 2f;
        float y = vrow == 0 ? 72f : vrow < 6 ? 144f + (vrow - 1) * 68f : 600f;
        float h = (vrow == 0 || vrow == 6) ? 64f : 60f;
        r[0] = ox + 664f * s; r[1] = oy + y * s; r[2] = 560f * s; r[3] = h * s;
    }

    private float textCy(float cy, float px) {
        paint.setTextSize(px);
        Paint.FontMetrics fm = paint.getFontMetrics();
        return cy - (fm.ascent + fm.descent) * 0.5f;
    }

    private String resLabel() {
        String win = Prefs.gameWindow(act, gameId);
        int idx = java.util.Arrays.asList(RES_VALS).indexOf(win);
        return idx >= 0 ? RES_NAMES[idx] : Prefs.windowName(win, false);
    }

    private String upsLabel() {
        int ups = GameUpscaler.mode(act, gameId);
        return ups >= 0 && ups < UPS_SHORT.length ? UPS_SHORT[ups] : "SGSR 1";
    }

    private boolean isHold60() {
        return Prefs.steps(gameId) ? Prefs.hold60(act, gameId) : Prefs.decouple(act, gameId);
    }

    @Override protected void onDraw(Canvas cv) {
        float W = getWidth(), H = getHeight();
        if (W <= 0 || H <= 0) return;
        float s = Math.min(W / 1280f, H / 720f), ox = (W - 1280f * s) / 2f, oy = (H - 720f * s) / 2f;

        // Full dark background
        cv.drawColor(P_BG);

        // Live game card: pink border + transparent hole showing paused SurfaceView
        float cx0 = ox + 56f * s, cy0 = oy + 92f * s, cw = 560f * s, ch = 315f * s;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(P_ACC);
        rf.set(cx0 - 7f * s, cy0 - 7f * s, cx0 + cw + 7f * s, cy0 + ch + 7f * s);
        cv.drawRoundRect(rf, 25f * s, 25f * s, paint);
        paint.setColor(P_BG);
        rf.set(cx0 - 4f * s, cy0 - 4f * s, cx0 + cw + 4f * s, cy0 + ch + 4f * s);
        cv.drawRoundRect(rf, 22f * s, 22f * s, paint);
        rf.set(cx0, cy0, cx0 + cw, cy0 + ch);
        cv.drawRoundRect(rf, 18f * s, 18f * s, clearPaint);

        // Left labels
        paint.setTextAlign(Paint.Align.LEFT);
        paint.setColor(P_ACC);
        cv.drawText("EN PAUSA", ox + 56f * s, textCy(oy + 58f * s, 15f * s), paint);

        String name = act.getIntent().getStringExtra("title_name");
        if (name == null || name.isEmpty()) name = act.getIntent().getStringExtra("name");
        if (name == null || name.isEmpty()) name = "Mario Kart World";
        name = name.toUpperCase();
        float ns = 26f * s;
        paint.setTextSize(ns);
        while (ns > 10f * s && paint.measureText(name) > 560f * s) { ns -= 1f * s; paint.setTextSize(ns); }
        paint.setColor(P_TEXT);
        cv.drawText(name, ox + 56f * s, textCy(oy + 458f * s, ns), paint);

        // Status chips
        float chx = ox + 56f * s, chy = oy + 492f * s, chh = 32f * s, chs = 14f * s;
        String[] chipText = new String[3];
        int[] chipCol = new int[3];
        int nc = 0;
        if (batTemp > 0) {
            chipText[nc] = batTemp + " °C";
            chipCol[nc++] = batTemp < 50 ? P_GREEN : batTemp < 70 ? P_YELLOW : P_RED;
        }
        if (batPct >= 0) { chipText[nc] = batPct + " %"; chipCol[nc++] = P_TEXT; }
        android.view.Display dd = getDisplay(); if (dd != null) isDocked = dd.getDisplayId() != 0;   // (the screen it is drawn on: the TV's presentation too)
        chipText[nc] = isDocked ? "Modo dock" : "Modo portátil"; chipCol[nc++] = P_TEXT;
        for (int i = 0; i < nc; i++) {
            paint.setTextSize(chs);
            float w = paint.measureText(chipText[i]) + 26f * s;
            paint.setColor(P_CHIP);
            rf.set(chx, chy, chx + w, chy + chh);
            cv.drawRoundRect(rf, 16f * s, 16f * s, paint);
            paint.setColor(chipCol[i]);
            cv.drawText(chipText[i], chx + 13f * s, textCy(chy + chh * 0.5f, chs), paint);
            chx += w + 10f * s;
        }

        // Footer hint
        paint.setColor(P_DIM);
        cv.drawText(page == 0 ? "A elegir   B continuar   Volver al inicio: mantén A" : "A / ◀ ▶ cambiar   B volver",
                ox + 56f * s, textCy(oy + 680f * s, 13f * s), paint);

        // Right rows
        float[] r = new float[4];
        float ts = 19f * s, vs = 14f * s, rad = 14f * s;
        int n = rowCount();
        for (int i = 0; i < n; i++) {
            rowRect(W, H, visualRow(i), r);
            float cy = r[1] + r[3] * 0.5f, x0 = r[0] + 22f * s, x1 = r[0] + r[2] - 22f * s;
            boolean hi = (i == sel);

            if (page == 0 && i == 0) {
                if (hi) {
                    paint.setColor(P_TEXT);
                    rf.set(r[0] - 4f * s, r[1] - 4f * s, r[0] + r[2] + 4f * s, r[1] + r[3] + 4f * s);
                    cv.drawRoundRect(rf, rad + 4f * s, rad + 4f * s, paint);
                }
                paint.setColor(P_ACC);
                rf.set(r[0], r[1], r[0] + r[2], r[1] + r[3]);
                cv.drawRoundRect(rf, rad, rad, paint);
                paint.setColor(P_INK);
                paint.setTextAlign(Paint.Align.LEFT);
                cv.drawText("Continuar", x0, textCy(cy, 20f * s), paint);
                paint.setTextAlign(Paint.Align.RIGHT);
                cv.drawText("B / +", x1, textCy(cy, vs), paint);
                continue;
            }

            if (page == 0 && i == 3) {
                if (hi) {
                    paint.setColor(P_TEXT);
                    rf.set(r[0] - 4f * s, r[1] - 4f * s, r[0] + r[2] + 4f * s, r[1] + r[3] + 4f * s);
                    cv.drawRoundRect(rf, rad + 4f * s, rad + 4f * s, paint);
                }
                paint.setColor(P_ACC);
                rf.set(r[0], r[1], r[0] + r[2], r[1] + r[3]);
                cv.drawRoundRect(rf, rad, rad, paint);
                paint.setColor(P_HOME);
                rf.set(r[0] + 2f * s, r[1] + 2f * s, r[0] + r[2] - 2f * s, r[1] + r[3] - 2f * s);
                cv.drawRoundRect(rf, rad - 2f * s, rad - 2f * s, paint);

                float prog = holdProgress();
                if (prog > 0f) {
                    paint.setColor(P_ACC);
                    rf.set(r[0] + 2f * s, r[1] + 2f * s, r[0] + 2f * s + (r[2] - 4f * s) * prog, r[1] + r[3] - 2f * s);
                    cv.drawRoundRect(rf, rad - 2f * s, rad - 2f * s, paint);
                }

                paint.setColor(prog > 0.5f ? P_INK : P_HOMET);
                paint.setTextAlign(Paint.Align.LEFT);
                cv.drawText("Volver al inicio", x0, textCy(cy, ts), paint);
                paint.setTextAlign(Paint.Align.RIGHT);
                cv.drawText("Mantén A 1 s · cierra el juego", x1, textCy(cy, vs), paint);
                continue;
            }

            // Standard dark card row
            if (page != 0 && i == 0) {
                paint.setColor(hi ? P_SURF2 : P_BG);
                rf.set(r[0], r[1], r[0] + r[2], r[1] + r[3]);
                cv.drawRoundRect(rf, rad, rad, paint);
                paint.setColor(P_TEXT);
                paint.setTextAlign(Paint.Align.LEFT);
                cv.drawText(page == 1 ? "< Video" : "< Audio", x0, textCy(cy, 21f * s), paint);
                paint.setColor(P_DIM);
                paint.setTextAlign(Paint.Align.RIGHT);
                cv.drawText("B volver", x1, textCy(cy, vs), paint);
                continue;
            }

            paint.setColor(hi ? P_SURF2 : P_SURF);
            rf.set(r[0], r[1], r[0] + r[2], r[1] + r[3]);
            cv.drawRoundRect(rf, rad, rad, paint);
            if (hi) {
                paint.setColor(P_ACC);
                rf.set(r[0], r[1] + 10f * s, r[0] + 4f * s, r[1] + r[3] - 10f * s);
                cv.drawRoundRect(rf, 2f * s, 2f * s, paint);
            }

            String lbl = "", val = "";
            int valCol = P_DIM;
            if (page == 0) {
                if (i == 1) { lbl = "Video"; val = upsLabel() + " · " + (isHold60() ? "60 fps" : "Auto") + " · " + resLabel() + (isShowFps() ? " · FPS" : "") + " >"; }
                else if (i == 2) { lbl = "Audio"; val = (muted ? "Silenciado" : audioOutLabel()) + " >"; }
            } else if (page == 1) {
                if (i == 1) { lbl = "Resolución (reinicio)"; val = "◀  " + resLabel() + "  ▶"; valCol = P_TEXT; }
                else if (i == 2) { lbl = "Upscaler"; val = "◀  " + upsLabel() + "  ▶"; valCol = P_TEXT; }
                else if (i == 3) { lbl = "Mantener 60 fps"; val = isHold60() ? "Sí" : "No"; valCol = isHold60() ? P_GREEN : P_DIM; }
                else if (i == 4) { lbl = "Mostrar FPS"; val = isShowFps() ? "Sí" : "No"; valCol = isShowFps() ? P_GREEN : P_DIM; }
            } else {
                if (i == 1) { lbl = "Silenciar juego"; val = muted ? "Sí" : "No"; valCol = muted ? P_YELLOW : P_DIM; }
                else if (i == 2) { lbl = "Salida de audio"; val = "◀  " + audioOutLabel() + "  ▶"; valCol = P_TEXT; }
            }

            paint.setColor(P_TEXT);
            paint.setTextAlign(Paint.Align.LEFT);
            cv.drawText(lbl, x0, textCy(cy, ts), paint);
            paint.setColor(valCol);
            paint.setTextAlign(Paint.Align.RIGHT);
            cv.drawText(val, x1, textCy(cy, vs), paint);
        }
        paint.setTextAlign(Paint.Align.LEFT);
    }

    private float holdProgress() {
        if (holdStart < 0) return 0f;
        float p = (SystemClock.uptimeMillis() - holdStart) / (float) HOLD_HOME_MS;
        return Math.max(0f, Math.min(1f, p));
    }

    private void startHold() {
        if (holdStart >= 0) return;
        holdStart = SystemClock.uptimeMillis();
        removeCallbacks(holdTick);
        post(holdTick);
    }

    private void cancelHold() {
        if (holdStart < 0 && !holdingTouch) return;
        holdStart = -1;
        holdingTouch = false;
        removeCallbacks(holdTick);
        invalidate();
    }

    private void updateHold() {
        if (!open || holdStart < 0) return;
        invalidate();
        if (holdProgress() >= 1f) {
            cancelHold();
            closeWithoutResume();
            act.end();
            return;
        }
        postDelayed(holdTick, 16);
    }

    private void activate(int delta) {
        if (page == 0) {
            if (sel == 0) { close(); }
            else if (sel == 1) { page = 1; sel = 1; invalidate(); }
            else if (sel == 2) { page = 2; sel = 1; invalidate(); }
        } else if (page == 1) {
            if (sel == 0) { page = 0; sel = 1; invalidate(); }
            else if (sel == 1) {
                String cur = Prefs.gameWindow(act, gameId);
                int idx = java.util.Arrays.asList(RES_VALS).indexOf(cur);
                if (idx < 0) idx = 1;
                int next = (idx + (delta < 0 ? -1 : 1) + RES_VALS.length) % RES_VALS.length;
                Prefs.gameWindow(act, gameId, RES_VALS[next]);
                invalidate();
            } else if (sel == 2) {
                int cur = GameUpscaler.mode(act, gameId);
                int next = (cur + (delta < 0 ? -1 : 1) + GameUpscaler.MODES.length) % GameUpscaler.MODES.length;
                GameUpscaler.mode(act, gameId, next);
                invalidate();
            } else if (sel == 3) {
                if (Prefs.steps(gameId)) {
                    boolean on = !Prefs.hold60(act, gameId);
                    Prefs.hold60(act, gameId, on);
                    Native.hold60Set(on);
                } else {
                    boolean on = !Prefs.decouple(act, gameId);
                    Prefs.decouple(act, gameId, on);
                    Native.decoupleSet(on);
                }
                invalidate();
            } else if (sel == 4) {
                boolean on = !isShowFps();
                if (on) Prefs.overlay(act, true);
                Prefs.overlayItem(act, "fps", on);
                invalidate();
            }
        } else {
            if (sel == 0) { page = 0; sel = 2; invalidate(); }
            else if (sel == 1) {
                muted = !muted;
                Native.audioInterrupt(muted);
                invalidate();
            } else if (sel == 2) {
                android.media.AudioManager am = (android.media.AudioManager) act.getSystemService(android.content.Context.AUDIO_SERVICE);
                android.media.AudioDeviceInfo[] devs = am != null ? am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS) : null;
                int count = 1 + (devs != null ? devs.length : 0);
                audioIdx = (audioIdx + (delta < 0 ? -1 : 1) + count) % count;
                int devId = (devs != null && audioIdx > 0 && audioIdx <= devs.length) ? devs[audioIdx - 1].getId() : 0;
                Native.audioSetDevice(devId);
                invalidate();
            }
        }
    }

    void padButtons(int[] cb) { confirm = cb[0]; back = cb[1]; }
    boolean isOpen() { return open; }
    /** The game's frame drawn whole inside the card (onDraw's card: 56, 92, 560 x 315 of 1280 x 720), as nx2android's pause shows it, instead of a cut-out of the full picture */
    private void frameInCard(boolean on) {
        float W = getWidth() > 0 ? getWidth() : act.getWindow().getDecorView().getWidth(), H = getHeight() > 0 ? getHeight() : act.getWindow().getDecorView().getHeight();
        if (W <= 0 || H <= 0) return;
        float s = Math.min(W / 1280f, H / 720f), ox = (W - 1280f * s) / 2f, oy = (H - 720f * s) / 2f;
        act.pauseFrame(on, ox + 56f * s, oy + 92f * s, 560f * s, W, H);
    }
    void padToggle() { if (open) close(); else open(); }

    void open() {
        if (open) return;
        open = true;
        page = 0;
        sel = 0;
        cancelHold();
        frameInCard(true);   // (first: the host applies it at its next frame, so the game pauses a moment later, once that frame is on the screen)
        if (onOpen != null) { Runnable r = onOpen; postDelayed(() -> { if (open) r.run(); }, 220); }
        refreshStatus();
        setAlpha(0f);
        setVisibility(VISIBLE);
        invalidate();
        animate().alpha(1f).setDuration(140).start();
    }

    void close() {
        if (!open) return;
        closeWithoutResume();
        frameInCard(false);
        if (onClose != null) onClose.run();
    }

    private void closeWithoutResume() {
        open = false;
        heldDir = stickHeld = PadPanel.NONE;
        removeCallbacks(repeat);
        cancelHold();
        setVisibility(GONE);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (!open) return false;
        float x = e.getX(), y = e.getY();
        int a = e.getActionMasked();
        float[] r = new float[4];
        int hit = -1;
        for (int i = 0; i < rowCount(); i++) {
            rowRect(getWidth(), getHeight(), visualRow(i), r);
            if (x >= r[0] && x <= r[0] + r[2] && y >= r[1] && y <= r[1] + r[3]) { hit = i; break; }
        }
        if (a == MotionEvent.ACTION_DOWN) {
            if (hit >= 0) {
                sel = hit;
                invalidate();
                if (page == 0 && hit == 3) { holdingTouch = true; startHold(); }
            }
            return true;
        }
        if (a == MotionEvent.ACTION_UP) {
            if (holdingTouch) { cancelHold(); return true; }
            if (hit >= 0 && hit == sel && !(page == 0 && hit == 3)) activate(1);
            return true;
        }
        if (a == MotionEvent.ACTION_CANCEL) { cancelHold(); return true; }
        return true;
    }

    boolean padKey(KeyEvent e) {
        int k = e.getKeyCode();
        if (k == KeyEvent.KEYCODE_BACK) return false;
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN, up = e.getAction() == KeyEvent.ACTION_UP;
        boolean press = down && e.getRepeatCount() == 0;
        int dir = PadPanel.ofKey(k);
        if (dir != PadPanel.NONE) { if (press) press(dir); else if (up) release(dir); return true; }
        if (k == confirm || k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER) {
            if (page == 0 && sel == 3) {
                if (press) startHold();
                else if (up) cancelHold();
                return true;
            }
            if (press) activate(1);
            return true;
        }
        if (!press) return true;
        if (k == back) {
            if (page != 0) { sel = page == 1 ? 1 : 2; page = 0; cancelHold(); invalidate(); }
            else close();
        }
        return true;
    }

    boolean padMotion(MotionEvent e) {
        if (e.getAction() != MotionEvent.ACTION_MOVE) return true;
        int d = PadPanel.stick(e.getAxisValue(MotionEvent.AXIS_HAT_X), e.getAxisValue(MotionEvent.AXIS_HAT_Y), stickHeld);
        if (d == PadPanel.NONE) d = PadPanel.stick(e.getAxisValue(MotionEvent.AXIS_X), e.getAxisValue(MotionEvent.AXIS_Y), stickHeld);
        if (d != stickHeld) {
            if (stickHeld != PadPanel.NONE) release(stickHeld);
            stickHeld = d;
            if (d != PadPanel.NONE) press(d);
        }
        return true;
    }

    private void press(int dir) {
        if (dir == heldDir) return;
        heldDir = dir;
        repeats = 0;
        move(dir);
        removeCallbacks(repeat);
        postDelayed(repeat, PadPanel.repeatDelay(0));
    }

    private void release(int dir) { if (dir == heldDir) { heldDir = PadPanel.NONE; removeCallbacks(repeat); } }

    private void repeatTick() {
        if (!open || heldDir == PadPanel.NONE) return;
        move(heldDir);
        postDelayed(repeat, PadPanel.repeatDelay(++repeats));
    }

    private void move(int dir) {
        cancelHold();
        int n = rowCount();
        if (dir == PadPanel.UP) { sel = (sel - 1 + n) % n; invalidate(); }
        else if (dir == PadPanel.DOWN) { sel = (sel + 1) % n; invalidate(); }
        else if (dir == PadPanel.LEFT) activate(-1);
        else if (dir == PadPanel.RIGHT) activate(1);
    }
}
