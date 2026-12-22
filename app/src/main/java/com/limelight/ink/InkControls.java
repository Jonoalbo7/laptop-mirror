package com.limelight.ink;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import com.limelight.R;

import java.util.ArrayList;
import java.util.Collections;

/**
 * The floating bubble and everything that grows out of it.
 *
 * Tap: annotate on / off. Hold: tools fan out; slide onto one and let go, or let go and tap.
 * Hold a pen or highlighter (or tap the one in use): thickness and opacity.
 */
@SuppressLint("ViewConstructor")
final class InkControls extends View {
    private static final int CLEAR = 7, SHOT = 8, ITEMS = 9;
    private static final int GLASS = 0xFA1B1D22, HAIRLINE = 0x2EFFFFFF, DARK_ICON = 0xFF23262D;
    private static final long HOLD_MS = 260, ITEM_HOLD_MS = 320, SLIDE_DWELL_MS = 520, DIM_AFTER_MS = 2500;
    // Fan positions in degrees from straight up, with a wider gap between the three groups
    private static final float[] ANGLES = {0, 20.5f, 41, 69.5f, 90, 110.5f, 139, 159.5f, 180};

    private final InkOverlay overlay;
    private final SharedPreferences prefs;
    private final float dp, bubbleR, itemR, fanR, slop;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();
    private final Drawable[] icons = new Drawable[ITEMS];

    private final ArrayList<Spring> springs = new ArrayList<>();
    private final Spring bx = spring(420, 0.82f), by = spring(420, 0.82f);
    private final Spring press = spring(900, 0.6f), active = spring(500, 1f), dim = spring(120, 1f);
    private final Spring panel = spring(520, 0.8f), toast = spring(320, 1f), flash = spring(160, 1f);
    private final Spring scrim = spring(300, 1f);
    private final Spring[] grow = new Spring[ITEMS], lift = new Spring[ITEMS], ringOn = new Spring[ITEMS];
    private long lastFrame;

    private boolean right = true, placed;
    private boolean menuOpen;
    private int panelTool = -1, shownPanelTool;
    private int hover = -1, labelItem;
    private final Spring label = spring(400, 1f);
    private String toastText = "";
    private int bubbleColor = GLASS;

    // The gesture in progress
    private enum Grip { NONE, BUBBLE, DRAG, SLIDE, ITEM, PANEL, DISMISS }
    private Grip grip = Grip.NONE;
    private int gripPointer, gripItem, gripRow;
    private float downX, downY, grabDx, grabDy, curX, curY;

    InkControls(Context context, InkOverlay overlay, SharedPreferences prefs) {
        super(context);
        this.overlay = overlay;
        this.prefs = prefs;
        dp = getResources().getDisplayMetrics().density;
        bubbleR = 26 * dp;
        itemR = 23 * dp;
        fanR = 150 * dp;
        slop = 9 * dp;
        for (int i = 0; i < ITEMS; i++) {
            grow[i] = spring(460, 0.7f);
            lift[i] = spring(800, 0.7f);
            ringOn[i] = spring(600, 0.9f);
            int icon = i < InkTool.COUNT ? overlay.tools[i].icon : i == CLEAR ? R.drawable.ink_trash : R.drawable.ink_camera;
            icons[i] = context.getDrawable(icon).mutate();
        }
        text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        line.setStyle(Paint.Style.STROKE);
        right = prefs.getBoolean("bubbleRight", true);
        dim.jump(1);
        setContentDescription("Annotate");
        scheduleDim();
    }

    // ---- state changes from the overlay ---------------------------------------------------------

    void refresh() {
        boolean on = overlay.isAnnotating();
        active.to(on ? 1 : 0);
        for (int i = 0; i < InkTool.COUNT; i++) {
            ringOn[i].to(on && overlay.tool().index == i ? 1 : 0);
        }
        wake();
    }

    void showToast(String message, long ms) {
        toastText = message;
        toast.to(1);
        removeCallbacks(hideToast);
        postDelayed(hideToast, ms);
        wake();
    }

    private final Runnable hideToast = this::onHideToast;

    private void onHideToast() {
        toast.to(0);
        wake();
    }

    void flash() {
        flash.jump(1);
        flash.to(0);
        wake();
    }

    boolean closeMenu() {
        boolean was = menuOpen;
        menuOpen = false;
        panelTool = -1;
        panel.to(0);
        setHover(-1);
        scrim.to(0);
        removeCallbacks(growItems);
        for (Spring s : grow) {
            s.to(0);
        }
        scheduleDim();
        wake();
        return was;
    }

    private void openMenu() {
        menuOpen = true;
        menuSince = SystemClock.uptimeMillis();
        scrim.to(overlay.isAnnotating() ? 0 : 1);
        growItems.run();
        undim();
    }

    private long menuSince;
    private final Runnable growItems = new Runnable() {
        @Override
        public void run() {
            long age = SystemClock.uptimeMillis() - menuSince;
            boolean waiting = false;
            for (int i = 0; i < ITEMS; i++) {
                if (age >= Math.abs(i - 4) * 16L) {
                    grow[i].to(1);
                } else {
                    waiting = true;
                }
            }
            if (waiting) {
                postDelayed(this, 8);
            }
            wake();
        }
    };

    private void openPanel(int tool) {
        panelTool = shownPanelTool = tool;
        scrim.to(0); // see the preview against the true picture
        panel.to(1);
        setHover(-1);
        wake();
    }

    private void setHover(int item) {
        if (item == hover) {
            return;
        }
        if (hover >= 0) {
            lift[hover].to(0);
        }
        hover = item;
        removeCallbacks(slideDwell);
        if (item >= 0) {
            lift[item].to(1);
            labelItem = item;
            if (grip == Grip.SLIDE) {
                tick();
                if (item < InkTool.ERASER) {
                    postDelayed(slideDwell, SLIDE_DWELL_MS);
                }
            }
        }
        label.to(item >= 0 ? 1 : 0);
        wake();
    }

    private final Runnable scheduleDimRun = this::onScheduleDimRun;

    private void onScheduleDimRun() {
        if (!menuOpen && grip == Grip.NONE) {
            dim.to(overlay.isAnnotating() ? 0.9f : 0.5f);
            wake();
        }
    }

    private void scheduleDim() {
        removeCallbacks(scheduleDimRun);
        postDelayed(scheduleDimRun, DIM_AFTER_MS);
    }

    private void undim() {
        dim.to(1);
        scheduleDim();
        wake();
    }

    void onDrawingChanged(boolean drawing) {
        removeCallbacks(scheduleDimRun);
        dim.to(drawing ? 0.35f : 0.9f);
        if (drawing) {
            closeMenu();
        }
        wake();
    }

    private void tick() {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
    }

    private void thump() {
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
    }

    // ---- layout ---------------------------------------------------------------------------------

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        // Keep the bubble where it was, as a share of the height
        placed = true;
        settleBubble(prefs.getFloat("bubbleY", 0.5f) * h, true);
    }

    private void settleBubble(float y, boolean jump) {
        float x = right ? getWidth() - bubbleR - 10 * dp : bubbleR + 10 * dp;
        // Leave room for the whole fan above and below
        float room = Math.min(fanR + itemR + 14 * dp, getHeight() / 2f);
        y = InkTool.clamp(y, room, getHeight() - room);
        if (jump) {
            bx.jump(x);
            by.jump(y);
        } else {
            bx.to(x);
            by.to(y);
        }
        updateGestureExclusion(x, y);
        wake();
    }

    // Swipes that start on the bubble, or anywhere while annotating, are ours and not "back"
    void updateGestureExclusion(float x, float y) {
        if (Build.VERSION.SDK_INT >= 29 && placed) {
            Rect r = new Rect(0, 0, getWidth(), getHeight());
            if (!overlay.isAnnotating()) {
                int pad = Math.round(bubbleR + 12 * dp);
                r.set(Math.round(x) - pad, Math.round(y) - pad, Math.round(x) + pad, Math.round(y) + pad);
            }
            setSystemGestureExclusionRects(Collections.singletonList(r));
        }
    }

    void updateGestureExclusion() {
        updateGestureExclusion(bx.target, by.target);
    }

    private float itemX(int i, float g) {
        float d = (float) (Math.sin(Math.toRadians(ANGLES[i])) * fanR * g);
        return bx.value + (right ? -d : d);
    }

    private float itemY(int i, float g) {
        return by.value - (float) Math.cos(Math.toRadians(ANGLES[i])) * fanR * g;
    }

    private void panelRect(RectF out) {
        float w = 284 * dp, h = 190 * dp;
        float gap = fanR + itemR + 16 * dp;
        float left = right ? bx.target - gap - w : bx.target + gap;
        left = InkTool.clamp(left, 8 * dp, Math.max(8 * dp, getWidth() - w - 8 * dp));
        float top = InkTool.clamp(itemY(shownPanelTool, 1) - h / 2, 8 * dp, Math.max(8 * dp, getHeight() - h - 8 * dp));
        out.set(left, top, left + w, top + h);
    }

    private float rowY(int row) {
        return rect.top + (108 + row * 46 + 10) * dp;
    }

    private float trackLeft() {
        return rect.left + 76 * dp;
    }

    private float trackRight() {
        return rect.right - 76 * dp;
    }

    private int itemAt(float x, float y, float reach) {
        int best = -1;
        float bestD = reach;
        for (int i = 0; i < ITEMS; i++) {
            float d = (float) Math.hypot(x - itemX(i, 1), y - itemY(i, 1));
            if (d < bestD) {
                best = i;
                bestD = d;
            }
        }
        return best;
    }

    // While sliding, a direction is enough: anything past the bubble's edge picks the nearest tool
    private int slideItemAt(float x, float y) {
        double d = Math.hypot(x - bx.value, y - by.value);
        return d < fanR * 0.55f || d > fanR * 1.6f ? -1 : itemAt(x, y, itemR * 2.2f);
    }

    // ---- touch ----------------------------------------------------------------------------------

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                return down(e);
            case MotionEvent.ACTION_MOVE:
                catchUp(e);
                int p = e.findPointerIndex(gripPointer);
                if (p >= 0) {
                    move(e.getX(p), e.getY(p));
                }
                return true;
            case MotionEvent.ACTION_POINTER_UP:
                if (e.getPointerId(e.getActionIndex()) == gripPointer) {
                    catchUp(e);
                    up(true);
                }
                return true;
            case MotionEvent.ACTION_UP:
                catchUp(e);
                up(grip != Grip.NONE);
                return true;
            case MotionEvent.ACTION_CANCEL:
                up(false);
                return true;
        }
        return true;
    }

    // If the screen was busy, a hold may end before its timer ran. Go by when the touch really happened.
    private void catchUp(MotionEvent e) {
        long held = e.getEventTime() - e.getDownTime();
        if (grip == Grip.BUBBLE && !menuOpen && held >= HOLD_MS) {
            removeCallbacks(bubbleHold);
            onBubbleHold();
        } else if (grip == Grip.ITEM && hover == gripItem && gripItem < InkTool.ERASER && held >= ITEM_HOLD_MS) {
            removeCallbacks(itemHold);
            onItemHold();
        }
    }

    private boolean down(MotionEvent e) {
        float x = downX = curX = e.getX(), y = downY = curY = e.getY();
        gripPointer = e.getPointerId(0);
        grip = Grip.NONE;

        if (Math.hypot(x - bx.value, y - by.value) < bubbleR + 8 * dp) {
            grip = Grip.BUBBLE;
            grabDx = bx.value - x;
            grabDy = by.value - y;
            press.to(1);
            undim();
            if (!menuOpen) {
                postDelayed(bubbleHold, HOLD_MS);
            }
        } else if (menuOpen) {
            panelRect(rect);
            int item = itemAt(x, y, itemR + 7 * dp);
            if (panelTool >= 0 && rect.contains(x, y)) {
                grip = Grip.PANEL;
                gripRow = y > rowY(0) - 23 * dp ? (y < rowY(0) + 23 * dp ? 0 : 1) : -1;
                slide(x);
            } else if (item >= 0) {
                grip = Grip.ITEM;
                gripItem = item;
                setHover(item);
                if (item < InkTool.ERASER) {
                    postDelayed(itemHold, ITEM_HOLD_MS);
                }
            } else {
                closeMenu();
                if (overlay.isAnnotating()) {
                    return false; // the same touch starts drawing
                }
                grip = Grip.DISMISS;
            }
        } else {
            return false;
        }
        requestUnbufferedDispatch(e);
        wake();
        return true;
    }

    private final Runnable bubbleHold = this::onBubbleHold;

    private void onBubbleHold() {
        thump();
        press.to(0);
        grip = Grip.SLIDE;
        openMenu();
    }

    private final Runnable itemHold = this::onItemHold;

    private void onItemHold() {
        thump();
        int item = gripItem;
        grip = Grip.DISMISS;
        overlay.selectTool(item);
        openPanel(item);
    }

    private final Runnable slideDwell = this::onSlideDwell;

    private void onSlideDwell() {
        if (grip == Grip.SLIDE && hover >= 0) {
            int item = hover;
            thump();
            grip = Grip.DISMISS;
            overlay.selectTool(item);
            openPanel(item);
        }
    }

    private void move(float x, float y) {
        curX = x;
        curY = y;
        boolean moved = Math.hypot(x - downX, y - downY) > slop;
        switch (grip) {
            case BUBBLE:
                if (moved && !menuOpen) {
                    removeCallbacks(bubbleHold);
                    grip = Grip.DRAG;
                }
                break;
            case SLIDE:
                setHover(slideItemAt(x, y));
                break;
            case ITEM:
                if (itemAt(x, y, itemR * 1.8f) != gripItem) {
                    removeCallbacks(itemHold);
                    setHover(-1);
                } else {
                    setHover(gripItem);
                }
                break;
            case PANEL:
                slide(x);
                break;
        }
        if (grip == Grip.DRAG) {
            bx.jump(InkTool.clamp(x + grabDx, bubbleR, getWidth() - bubbleR));
            by.jump(InkTool.clamp(y + grabDy, bubbleR, getHeight() - bubbleR));
        }
        wake();
    }

    private void up(boolean commit) {
        removeCallbacks(bubbleHold);
        removeCallbacks(itemHold);
        removeCallbacks(slideDwell);
        Grip was = grip;
        int target = hover;
        grip = Grip.NONE;
        press.to(0);
        switch (was) {
            case BUBBLE:
                if (commit) {
                    if (menuOpen) {
                        closeMenu();
                    } else {
                        tick();
                        overlay.setAnnotating(!overlay.isAnnotating());
                    }
                }
                break;
            case DRAG:
                right = bx.value > getWidth() / 2f;
                settleBubble(by.value, false);
                prefs.edit().putBoolean("bubbleRight", right).putFloat("bubbleY", by.target / getHeight()).apply();
                break;
            case SLIDE:
            case ITEM:
                setHover(-1);
                if (commit && target >= 0) {
                    choose(target, was == Grip.ITEM);
                }
                break;
            case PANEL:
                overlay.tools[shownPanelTool].save(prefs);
                break;
        }
        scheduleDim();
        wake();
    }

    private void choose(int item, boolean tapped) {
        tick();
        if (item == SHOT) {
            closeMenu();
            overlay.takeScreenshot();
        } else if (item == CLEAR) {
            closeMenu();
            overlay.clearAll();
        } else if (tapped && item < InkTool.ERASER && overlay.isAnnotating() && overlay.tool().index == item
                && panelTool != item) {
            openPanel(item); // tapping the tool in use opens its options
        } else {
            overlay.selectTool(item);
            closeMenu();
        }
    }

    // Moves the slider under the finger
    private void slide(float x) {
        if (gripRow < 0) {
            return;
        }
        InkTool t = overlay.tools[shownPanelTool];
        float f = InkTool.clamp((x - trackLeft()) / (trackRight() - trackLeft()), 0, 1);
        if (gripRow == 0) {
            float v = t.minSize + (t.maxSize - t.minSize) * f;
            v = t.highlighter ? Math.round(v) : Math.round(v * 2) / 2f;
            if (v != t.sizePt) {
                t.sizePt = v;
                if (v == Math.round(v)) {
                    tick();
                }
            }
        } else {
            t.opacity = Math.round((0.1f + 0.9f * f) * 20) / 20f;
        }
        wake();
    }

    // ---- drawing --------------------------------------------------------------------------------

    private void wake() {
        postInvalidateOnAnimation();
    }

    @Override
    protected void onDraw(Canvas c) {
        long now = SystemClock.uptimeMillis();
        float dt = Math.min(now - lastFrame, 32) / 1000f;
        lastFrame = now;
        boolean busy = false;
        for (Spring s : springs) {
            busy |= s.step(dt);
        }
        if (busy) {
            postInvalidateOnAnimation();
        }

        if (scrim.value > 0.01f) {
            c.drawColor(Color.argb(Math.round(40 * scrim.value), 0, 0, 0));
        }
        for (int i = 0; i < ITEMS; i++) {
            if (grow[i].value > 0.01f) {
                drawItem(c, i, grow[i].value);
            }
        }
        if (label.value > 0.01f && panel.target == 0) {
            drawLabel(c);
        }
        if (panel.value > 0.01f) {
            drawPanel(c);
        }
        drawBubble(c);
        if (toast.value > 0.01f) {
            drawToast(c);
        }
        if (flash.value > 0.01f) {
            c.drawColor(Color.argb(Math.round(150 * InkTool.clamp(flash.value, 0, 1)), 255, 255, 255));
        }
    }

    private void disc(Canvas c, float x, float y, float r, int color, float alpha) {
        fill.setShader(null);
        fill.setColor(color);
        fill.setAlpha(Math.round(Color.alpha(color) * alpha));
        fill.setShadowLayer(9 * dp, 0, 3 * dp, Color.argb(Math.round(95 * alpha), 0, 0, 0));
        c.drawCircle(x, y, r, fill);
        fill.clearShadowLayer();
        line.setStrokeWidth(dp);
        line.setColor(HAIRLINE);
        line.setAlpha(Math.round(Color.alpha(HAIRLINE) * alpha));
        c.drawCircle(x, y, r - dp / 2, line);
    }

    private void edge(Canvas c, float x, float y, float r, float alpha) {
        line.setStrokeWidth(dp);
        line.setColor(0xFF000000);
        line.setAlpha(Math.round(56 * alpha));
        c.drawCircle(x, y, r, line);
    }

    private void icon(Canvas c, Drawable d, float x, float y, float size, int color, float alpha) {
        int h = Math.round(size / 2);
        d.setTint(color);
        d.setAlpha(Math.round(255 * alpha));
        c.save();
        c.translate(x, y);
        d.setBounds(-h, -h, h, h);
        d.draw(c);
        c.restore();
    }

    private static int iconColor(InkTool t) {
        return t.highlighter || t.isEraser() ? DARK_ICON : Color.WHITE;
    }

    private void drawBubble(Canvas c) {
        InkTool t = overlay.tool();
        float a = InkTool.clamp(active.value, 0, 1);
        float r = bubbleR * (1 - 0.09f * press.value);
        int target = 0xFF000000 | t.rgb;
        bubbleColor = mix(GLASS, target, a);
        float alpha = InkTool.clamp(dim.value, 0, 1);
        float x = bx.value, y = by.value;
        disc(c, x, y, r, bubbleColor, alpha);
        if (a > 0.01f) {
            line.setStrokeWidth(2.5f * dp);
            line.setColor(Color.WHITE);
            line.setAlpha(Math.round(255 * a * alpha));
            c.drawCircle(x, y, r + 3 * dp * a, line);
            edge(c, x, y, r + 4.7f * dp * a, a * alpha);
        }
        icon(c, icons[t.index], x, y, 24 * dp, mix(Color.WHITE, iconColor(t), a), alpha);
        if (overlay.isAnnotating() && overlay.linkMissing()) {
            // Amber dot: ink is only on the tablet
            float ox = x + (right ? -1 : 1) * r * 0.74f, oy = y - r * 0.74f;
            fill.setColor(0xFF1B1D22);
            c.drawCircle(ox, oy, 7 * dp, fill);
            fill.setColor(0xFFFFB020);
            c.drawCircle(ox, oy, 5 * dp, fill);
        }
    }

    private void drawItem(Canvas c, int i, float g) {
        float alpha = InkTool.clamp(g * 1.4f, 0, 1);
        float x = itemX(i, g), y = itemY(i, g);
        float r = itemR * (0.4f + 0.6f * g) * (1 + 0.16f * lift[i].value);
        boolean tool = i < InkTool.ERASER;
        int color = tool ? 0xFF000000 | overlay.tools[i].rgb : GLASS;
        disc(c, x, y, r, color, alpha);
        float on = ringOn[i].value;
        if (on > 0.01f) {
            line.setStrokeWidth(2.5f * dp);
            line.setColor(Color.WHITE);
            line.setAlpha(Math.round(255 * alpha * InkTool.clamp(on, 0, 1)));
            c.drawCircle(x, y, r + 3.5f * dp * on, line);
            edge(c, x, y, r + 5.2f * dp * on, alpha * InkTool.clamp(on, 0, 1));
        }
        icon(c, icons[i], x, y, r * 0.92f, tool ? iconColor(overlay.tools[i]) : Color.WHITE, alpha);
    }

    private static String itemName(InkOverlay o, int i) {
        return i < InkTool.COUNT ? o.tools[i].name : i == CLEAR ? "Clear all" : "Screenshot";
    }

    private void drawLabel(Canvas c) {
        float a = InkTool.clamp(label.value, 0, 1);
        String s = itemName(overlay, labelItem);
        text.setTextSize(13 * dp);
        text.setTextAlign(Paint.Align.LEFT);
        float w = text.measureText(s) + 22 * dp, h = 28 * dp;
        float gap = itemR * 1.16f + 10 * dp;
        float left = right ? itemX(labelItem, 1) - gap - w : itemX(labelItem, 1) + gap;
        float y = itemY(labelItem, 1);
        rect.set(left, y - h / 2, left + w, y + h / 2);
        card(c, rect, h / 2, a);
        text.setColor(Color.WHITE);
        text.setAlpha(Math.round(255 * a));
        c.drawText(s, left + 11 * dp, y + 4.6f * dp, text);
    }

    private void card(Canvas c, RectF r, float radius, float alpha) {
        fill.setShader(null);
        fill.setColor(GLASS);
        fill.setAlpha(Math.round(Color.alpha(GLASS) * alpha));
        fill.setShadowLayer(14 * dp, 0, 4 * dp, Color.argb(Math.round(90 * alpha), 0, 0, 0));
        c.drawRoundRect(r, radius, radius, fill);
        fill.clearShadowLayer();
        line.setStrokeWidth(dp);
        line.setColor(HAIRLINE);
        line.setAlpha(Math.round(Color.alpha(HAIRLINE) * alpha));
        c.drawRoundRect(r, radius, radius, line);
    }

    private void drawPanel(Canvas c) {
        InkTool t = overlay.tools[shownPanelTool];
        float a = InkTool.clamp(panel.value, 0, 1);
        panelRect(rect);
        int save = c.save();
        if (a < 1) {
            float pad = 24 * dp;
            c.saveLayerAlpha(rect.left - pad, rect.top - pad, rect.right + pad, rect.bottom + pad, Math.round(255 * a));
        }
        float s = 0.86f + 0.14f * panel.value;
        c.scale(s, s, right ? rect.right : rect.left, itemY(shownPanelTool, 1));
        card(c, rect, 22 * dp, 1);

        // Preview: the real thickness and see-through colour over 16-point text
        float pl = rect.left + 14 * dp, pt = rect.top + 14 * dp, pr = rect.right - 14 * dp, pb = pt + 70 * dp;
        fill.setColor(0xFFF8F8F6);
        path.rewind();
        path.addRoundRect(pl, pt, pr, pb, 12 * dp, 12 * dp, Path.Direction.CW);
        c.save();
        c.clipPath(path);
        c.drawPath(path, fill);
        float cy = (pt + pb) / 2;
        text.setColor(0xFF2A2D34);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTextSize(overlay.widthPx(16));
        c.drawText("Sample text", (pl + pr) / 2, cy + overlay.widthPx(16) * 0.34f, text);
        line.setColor(t.argb());
        line.setStrokeWidth(overlay.widthPx(t.sizePt));
        path.rewind();
        if (t.highlighter) {
            line.setStrokeCap(Paint.Cap.BUTT);
            path.moveTo(pl + 34 * dp, cy);
            path.lineTo(pr - 34 * dp, cy);
        } else {
            line.setStrokeCap(Paint.Cap.ROUND);
            float x0 = pl + 26 * dp, x1 = pr - 26 * dp, q = (x1 - x0) / 4;
            path.moveTo(x0, cy + 6 * dp);
            path.cubicTo(x0 + q, cy - 34 * dp, x0 + 1.6f * q, cy + 40 * dp, x0 + 2.4f * q, cy);
            path.cubicTo(x0 + 3 * q, cy - 28 * dp, x0 + 3.4f * q, cy + 20 * dp, x1, cy - 6 * dp);
        }
        c.drawPath(path, line);
        line.setStrokeCap(Paint.Cap.BUTT);
        c.restore();

        slider(c, 0, "Size", (t.sizePt == Math.round(t.sizePt) ? String.valueOf(Math.round(t.sizePt))
                : String.valueOf(t.sizePt)) + " pt", (t.sizePt - t.minSize) / (t.maxSize - t.minSize), t);
        slider(c, 1, "Opacity", Math.round(t.opacity * 100) + "%", (t.opacity - 0.1f) / 0.9f, t);
        c.restoreToCount(save);
    }

    private void slider(Canvas c, int row, String name, String value, float f, InkTool t) {
        float y = rowY(row), l = trackLeft(), r = trackRight();
        text.setTextSize(13 * dp);
        text.setColor(0xFFB9BDC6);
        text.setTextAlign(Paint.Align.LEFT);
        c.drawText(name, rect.left + 18 * dp, y + 4.6f * dp, text);
        text.setColor(Color.WHITE);
        text.setTextAlign(Paint.Align.RIGHT);
        c.drawText(value, rect.right - 18 * dp, y + 4.6f * dp, text);

        int solid = 0xFF000000 | t.rgb;
        fill.setColor(0x30FFFFFF);
        if (row == 0) {
            // A wedge: thin to thick
            path.rewind();
            path.moveTo(l, y - dp);
            path.lineTo(r, y - 5 * dp);
            path.arcTo(r - 5 * dp, y - 5 * dp, r + 5 * dp, y + 5 * dp, -90, 180, false);
            path.lineTo(l, y + dp);
            path.close();
            c.drawPath(path, fill);
            c.save();
            c.clipRect(l, y - 6 * dp, l + (r - l) * f, y + 6 * dp);
            fill.setColor(solid);
            c.drawPath(path, fill);
            c.restore();
        } else {
            fill.setShader(new LinearGradient(l, 0, r, 0, (t.rgb & 0xFFFFFF) | 0x1A000000, solid, Shader.TileMode.CLAMP));
            fill.setAlpha(255);
            c.drawRoundRect(l, y - 4 * dp, r, y + 4 * dp, 4 * dp, 4 * dp, fill);
            fill.setShader(null);
        }
        float x = l + (r - l) * f, kr = (grip == Grip.PANEL && gripRow == row ? 12 : 10) * dp;
        fill.setColor(Color.WHITE);
        fill.setShadowLayer(4 * dp, 0, dp, 0x66000000);
        c.drawCircle(x, y, kr, fill);
        fill.clearShadowLayer();
    }

    private void drawToast(Canvas c) {
        float a = InkTool.clamp(toast.value, 0, 1);
        text.setTextSize(14 * dp);
        text.setTextAlign(Paint.Align.CENTER);
        float w = text.measureText(toastText) + 36 * dp, h = 40 * dp;
        float cx = getWidth() / 2f, top = 22 * dp - (1 - a) * 14 * dp;
        rect.set(cx - w / 2, top, cx + w / 2, top + h);
        card(c, rect, h / 2, a);
        text.setColor(Color.WHITE);
        text.setAlpha(Math.round(255 * a));
        c.drawText(toastText, cx, top + h / 2 + 5 * dp, text);
    }

    private static int mix(int a, int b, float t) {
        return Color.argb(Math.round(Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * t),
                Math.round(Color.red(a) + (Color.red(b) - Color.red(a)) * t),
                Math.round(Color.green(a) + (Color.green(b) - Color.green(a)) * t),
                Math.round(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t));
    }

    private Spring spring(float stiffness, float damping) {
        Spring s = new Spring(stiffness, damping);
        springs.add(s);
        return s;
    }

    /** A damped spring; damping 1 settles without overshoot. */
    private static final class Spring {
        final float stiffness, damping;
        float value, target, velocity;

        Spring(float stiffness, float dampingRatio) {
            this.stiffness = stiffness;
            damping = 2 * dampingRatio * (float) Math.sqrt(stiffness);
        }

        void to(float t) {
            target = t;
        }

        void jump(float v) {
            value = target = v;
            velocity = 0;
        }

        // Returns true while still moving
        boolean step(float dt) {
            if (value == target && velocity == 0) {
                return false;
            }
            for (int i = 0; i < 4; i++) {
                float h = dt / 4;
                velocity += (stiffness * (target - value) - damping * velocity) * h;
                value += velocity * h;
            }
            if (Math.abs(target - value) < 0.002f && Math.abs(velocity) < 0.02f) {
                value = target;
                velocity = 0;
                return false;
            }
            return true;
        }
    }
}
