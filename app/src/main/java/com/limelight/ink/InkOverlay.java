package com.limelight.ink;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.view.View;
import android.widget.FrameLayout;

/** Annotation layer over the mirrored laptop: ink underneath, bubble and tools on top. */
@SuppressLint("ViewConstructor")
public final class InkOverlay extends FrameLayout implements InkLink.Listener {
    public interface Host extends InkLink.Keys {
        /** Annotating: the screen draws. Otherwise it controls the laptop as usual. */
        void onAnnotatingChanged(boolean annotating);
    }

    private final Host host;
    private final View streamView;
    private final SharedPreferences prefs;
    private final InkCanvas canvas;
    private final InkControls controls;
    final InkTool[] tools;
    InkLink link;

    private int current = InkTool.DEFAULT;
    private boolean annotating, started, failed, reconnected;
    private long shownSince;                    // when the laptop received all the ink
    private int laptopWidth, laptopHeight = 1080, laptopDpi = 120;
    private final float streamAspect;
    private boolean shotWaiting;
    private long lastRetry;

    public InkOverlay(Context context, View streamView, String laptop, float streamAspect, Host host) {
        super(context);
        this.streamAspect = streamAspect;
        this.host = host;
        this.streamView = streamView;
        prefs = context.getSharedPreferences("ink", Context.MODE_PRIVATE);
        laptopWidth = prefs.getInt("laptopWidth", 0);
        laptopHeight = prefs.getInt("laptopHeight", laptopHeight);
        laptopDpi = prefs.getInt("laptopDpi", laptopDpi);
        tools = InkTool.load(prefs);
        link = new InkLink(laptop, host, this);
        canvas = new InkCanvas(context, this);
        controls = new InkControls(context, this, prefs);
        addView(canvas, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        addView(controls, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        setVisibility(INVISIBLE);
        streamView.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> placeCanvas());
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        placeCanvas();
    }

    private void placeCanvas() {
        float w = streamView.getWidth(), h = streamView.getHeight();
        // Sunshine centres the laptop's screen in the picture, with bars if the shapes differ
        float barsX = 0, barsY = 0;
        if (laptopWidth > 0) {
            float ratio = (float) laptopWidth / laptopHeight / streamAspect;
            if (ratio > 1.01f) {
                barsY = h * (1 - 1 / ratio) / 2;
            } else if (ratio < 0.99f) {
                barsX = w * (1 - ratio) / 2;
            }
        }
        canvas.setStreamRect(streamView.getLeft() - getLeft() + barsX, streamView.getTop() - getTop() + barsY,
                streamView.getRight() - getLeft() - barsX, streamView.getBottom() - getTop() - barsY);
    }

    // ---- lifecycle, called by Game ------------------------------------------------------------

    public void onStreamStarted() {
        started = true;
        setVisibility(VISIBLE);
        // Once the helper has worked, have it ready before the first stroke. Until then don't type
        // F-keys at a laptop that may not have it.
        if (prefs.getBoolean("helperSeen", false)) {
            link.connect();
        }
    }

    public void onStreamStopped() {
        started = false;
        annotating = false;
        link.close(); // the laptop wipes its ink when the link closes
        controls.refresh();
    }

    /** Leaves the tools or annotate mode. Returns false if there was nothing to leave. */
    public boolean onBack() {
        if (controls.closeMenu()) {
            return true;
        }
        if (annotating) {
            setAnnotating(false);
            return true;
        }
        return false;
    }

    // ---- shared with the canvas and controls -------------------------------------------------

    public boolean isAnnotating() {
        return annotating;
    }

    InkTool tool() {
        return tools[current];
    }

    /** On: starts with the default pen. Off: clears the ink and hands the screen back. */
    void setAnnotating(boolean on) {
        if (on == annotating) {
            return;
        }
        annotating = on;
        if (on) {
            current = InkTool.DEFAULT;
            enter();
        } else {
            canvas.clear();
            link.send("M 0\n");
            controls.refresh();
            controls.updateGestureExclusion();
            host.onAnnotatingChanged(false);
        }
    }

    void selectTool(int index) {
        current = index;
        if (!annotating) {
            annotating = true;
            enter();
        } else {
            controls.refresh();
        }
    }

    private void enter() {
        link.send("M 1\n");
        if (!link.isUp()) {
            failed = false;
            link.connect();
        }
        controls.refresh();
        controls.updateGestureExclusion();
        host.onAnnotatingChanged(true);
    }

    void clearAll() {
        canvas.clear();
    }

    void takeScreenshot() {
        if (link.isUp()) {
            requestShot();
        } else {
            shotWaiting = true;
            controls.showToast("Connecting to the laptop…", 6000);
            link.connect();
        }
    }

    private void requestShot() {
        shotWaiting = false;
        link.send("S\n");
        controls.flash();
        controls.showToast("Saving screenshot…", 5000);
    }

    void onDrawingChanged(boolean drawing) {
        controls.onDrawingChanged(drawing);
        // The helper has gone missing mid-lesson: look for it again between strokes
        long now = SystemClock.uptimeMillis();
        if (!drawing && !link.isUp() && now - lastRetry > 8000 && prefs.getBoolean("helperSeen", false)) {
            lastRetry = now;
            link.connect();
        }
    }

    float widthFraction(InkTool t) {
        return t.sizePt * laptopDpi / 72f / laptopHeight;
    }

    /** Points on the laptop as pixels here, so previews are life-size. */
    float widthPx(float pt) {
        return pt * laptopDpi / 72f / laptopHeight * Math.max(1, canvas.streamHeight());
    }

    boolean linkMissing() {
        return failed && !link.isUp();
    }

    /** True once the laptop has all the ink and the mirrored picture has had time to show it. */
    boolean laptopShowsInk() {
        return link.isUp() && shownSince != 0 && SystemClock.uptimeMillis() - shownSince > 450;
    }

    /** How long new ink takes to come back in the mirrored picture. */
    long echoMs() {
        return Math.min(500, 130 + link.rttMs());
    }

    // ---- laptop link (called on its threads) ---------------------------------------------------

    @Override
    public void onLinkUp() {
        post(() -> {
            if (!started) {
                return;
            }
            failed = false;
            reconnected = false;
            prefs.edit().putBoolean("helperSeen", true).apply();
            link.send(annotating ? "M 1\n" : "M 0\n");
            canvas.sendAll();
            shownSince = SystemClock.uptimeMillis();
            canvas.postDelayed(canvas::invalidate, 460);
            controls.refresh();
            if (shotWaiting) {
                requestShot();
            }
        });
    }

    @Override
    public void onLinkDown() {
        post(() -> {
            shownSince = 0;
            canvas.invalidate();
            controls.refresh();
            if (started && !reconnected) {
                reconnected = true; // one quiet retry; after that, the next use tries again
                postDelayed(link::connect, 700);
            }
        });
    }

    @Override
    public void onLinkFailed() {
        post(() -> {
            if (!started) {
                return;
            }
            failed = true;
            controls.refresh();
            if (shotWaiting) {
                shotWaiting = false;
                controls.showToast("No screenshot: the laptop's ink helper isn't running", 3500);
            } else if (annotating) {
                controls.showToast("Ink is only on this tablet: the laptop's ink helper isn't running", 3500);
            }
        });
    }

    @Override
    public void onLaptopScreen(int width, int height, int dpi) {
        post(() -> {
            if (width > 0 && height > 0 && dpi > 0) {
                laptopWidth = width;
                laptopHeight = height;
                laptopDpi = dpi;
                prefs.edit().putInt("laptopWidth", width).putInt("laptopHeight", height).putInt("laptopDpi", dpi).apply();
                placeCanvas();
                controls.invalidate();
            }
        });
    }

    @Override
    public void onScreenshot(boolean ok, String detail) {
        post(() -> controls.showToast(ok ? "Saved to the laptop's desktop and clipboard" : "Screenshot problem: " + detail,
                ok ? 1800 : 4500));
    }
}
