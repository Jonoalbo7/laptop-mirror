package com.limelight.ink;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.Build;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;

/**
 * Takes every touch while annotating and turns it into ink.
 *
 * The laptop draws the lasting ink, which comes back in the mirrored picture. Only the newest part of
 * a line is drawn here, for as long as that round trip takes, so ink sticks to the finger without
 * see-through colours being painted twice. With no laptop helper, everything is drawn here instead.
 */
@SuppressLint("ViewConstructor")
final class InkCanvas extends View {
    private static final float ERASER_RADIUS_DP = 15;

    private final InkOverlay overlay;
    private final float dp;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF stream = new RectF();   // where the mirrored picture sits in this view
    private final ArrayList<InkStroke> strokes = new ArrayList<>();
    private final OneEuro smooth = new OneEuro();
    private final StringBuilder out = new StringBuilder();

    private int nextId = 1;
    private InkStroke live;
    private int pointer = -1;
    private boolean stylus, erasing;
    private float lastX, lastY, rawX, rawY;
    private long lastStylus;
    private float eraseX, eraseY;           // where the eraser was at the last frame
    private final ArrayList<float[]> erasePath = new ArrayList<>();

    InkCanvas(Context context, InkOverlay overlay) {
        super(context);
        this.overlay = overlay;
        dp = getResources().getDisplayMetrics().density;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeJoin(Paint.Join.ROUND);
        ring.setStyle(Paint.Style.STROKE);
        if (Build.VERSION.SDK_INT >= 30) {
            requestUnbufferedDispatch(InputDevice.SOURCE_CLASS_POINTER);
        }
    }

    void setStreamRect(float l, float t, float r, float b) {
        if (r > l && b > t && !(stream.left == l && stream.top == t && stream.right == r && stream.bottom == b)) {
            stream.set(l, t, r, b);
            invalidate();
        }
    }

    float streamHeight() {
        return stream.height();
    }

    boolean isDrawing() {
        return pointer != -1;
    }

    boolean isEmpty() {
        return strokes.isEmpty();
    }

    void clear() {
        endGesture();
        strokes.clear();
        overlay.link.send("C\n");
        invalidate();
    }

    /** Sends the whole picture to a helper that has just connected. */
    void sendAll() {
        out.setLength(0);
        out.append("C\n");
        for (InkStroke s : strokes) {
            s.writeAll(out);
        }
        overlay.link.send(out);
        invalidate();
    }

    void endGesture() {
        if (live != null) {
            finishStroke();
        }
        erasePath.clear();
        if (pointer != -1) {
            pointer = -1;
            erasing = false;
            overlay.onDrawingChanged(false);
        }
        invalidate();
    }

    // ---- input ------------------------------------------------------------------------------

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (!overlay.isAnnotating()) {
            return false;
        }
        int action = e.getActionMasked();
        int idx = e.getActionIndex();
        long now = SystemClock.uptimeMillis();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                requestUnbufferedDispatch(e);
                begin(e, idx, now);
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                if (isPen(e, idx) && !stylus) {
                    // The pen wins over a palm or finger that landed first
                    cancelStroke();
                    begin(e, idx, now);
                }
                break;
            case MotionEvent.ACTION_MOVE:
                int p = pointer == -1 ? -1 : e.findPointerIndex(pointer);
                if (p >= 0) {
                    for (int h = 0; h < e.getHistorySize(); h++) {
                        move(e.getHistoricalX(p, h), e.getHistoricalY(p, h), e.getHistoricalEventTime(h), now);
                    }
                    move(e.getX(p), e.getY(p), e.getEventTime(), now);
                    flush();
                }
                break;
            case MotionEvent.ACTION_POINTER_UP:
            case MotionEvent.ACTION_UP:
                if (e.getPointerId(idx) == pointer) {
                    move(e.getX(idx), e.getY(idx), e.getEventTime(), now);
                    endGesture();
                }
                break;
            case MotionEvent.ACTION_CANCEL:
                cancelStroke();
                break;
        }
        return true;
    }

    // Hover and mouse-wheel events must not reach the laptop's windows either
    @Override
    public boolean onGenericMotionEvent(MotionEvent e) {
        return overlay.isAnnotating();
    }

    @Override
    public boolean onHoverEvent(MotionEvent e) {
        return overlay.isAnnotating();
    }

    private static boolean isPen(MotionEvent e, int idx) {
        int t = e.getToolType(idx);
        return t == MotionEvent.TOOL_TYPE_STYLUS || t == MotionEvent.TOOL_TYPE_ERASER;
    }

    private void begin(MotionEvent e, int idx, long now) {
        stylus = isPen(e, idx);
        if (stylus) {
            lastStylus = now;
        } else if (now - lastStylus < 600) {
            return; // the hand resting next to the pen
        }
        InkTool tool = overlay.tool();
        pointer = e.getPointerId(idx);
        erasing = tool.isEraser() || e.getToolType(idx) == MotionEvent.TOOL_TYPE_ERASER;
        float x = e.getX(idx), y = e.getY(idx);
        lastX = rawX = eraseX = x;
        lastY = rawY = eraseY = y;
        overlay.onDrawingChanged(true);
        if (erasing) {
            erasePath.add(new float[]{x, y, x, y});
        } else {
            smooth.reset(x, y, e.getEventTime());
            live = new InkStroke(nextId++, tool.argb(), overlay.widthFraction(tool), tool.highlighter);
            live.add(toU(x), toV(y), now);
            strokes.add(live);
            out.setLength(0);
            live.writeAll(out);
            overlay.link.send(out);
        }
        invalidate();
    }

    private void move(float x, float y, long eventTime, long now) {
        if (stylus) {
            lastStylus = now;
        }
        rawX = x;
        rawY = y;
        if (erasing) {
            if (Math.hypot(x - eraseX, y - eraseY) >= 1) {
                erasePath.add(new float[]{eraseX, eraseY, x, y});
                eraseX = x;
                eraseY = y;
            }
        } else if (live != null) {
            smooth.add(x, y, eventTime);
            float sx = smooth.x, sy = smooth.y;
            if (Math.hypot(sx - lastX, sy - lastY) >= 1.5f) {
                live.add(toU(sx), toV(sy), now);
                lastX = sx;
                lastY = sy;
            }
        }
        invalidate();
    }

    private void flush() {
        if (live != null && live.sent < live.count) {
            out.setLength(0);
            out.append("P ").append(live.id);
            live.writePoints(out, live.sent);
            overlay.link.send(out);
        }
    }

    private void finishStroke() {
        // The filter trails slightly; finish exactly where the finger lifted
        if (Math.hypot(rawX - lastX, rawY - lastY) >= 1) {
            live.add(toU(rawX), toV(rawY), SystemClock.uptimeMillis());
        }
        flush();
        live.done = true;
        live = null;
    }

    private void cancelStroke() {
        if (live != null) {
            strokes.remove(live);
            overlay.link.send("R " + live.id + "\n");
            live = null;
        }
        endGesture();
    }

    private float toU(float x) {
        return InkTool.clamp((x - stream.left) / stream.width(), 0, 1);
    }

    private float toV(float y) {
        return InkTool.clamp((y - stream.top) / stream.height(), 0, 1);
    }

    // ---- eraser -----------------------------------------------------------------------------

    // Cuts everything the eraser passed over since the last frame out of the strokes
    private void applyEraser() {
        if (erasePath.isEmpty() || stream.isEmpty()) {
            erasePath.clear();
            return;
        }
        float w = stream.width(), h = stream.height();
        out.setLength(0);
        long now = SystemClock.uptimeMillis();
        for (int i = 0; i < strokes.size(); i++) {
            InkStroke s = strokes.get(i);
            float r = ERASER_RADIUS_DP * dp + s.width * h / 2;
            if (s == live || !touches(s, r, w, h)) {
                continue;
            }
            float step = Math.max(3, r / 5);
            ArrayList<InkStroke> pieces = new ArrayList<>();
            InkStroke piece = null;
            boolean cut = false;
            for (int j = 0; j < s.count; j++) {
                float x0 = s.u(Math.max(0, j - 1)) * w, y0 = s.v(Math.max(0, j - 1)) * h;
                float x1 = s.u(j) * w, y1 = s.v(j) * h;
                int n = near(x0, y0, x1, y1, r) ? Math.max(1, (int) Math.ceil(Math.hypot(x1 - x0, y1 - y0) / step)) : 1;
                for (int k = 1; k <= n; k++) {
                    float x = x0 + (x1 - x0) * k / n, y = y0 + (y1 - y0) * k / n;
                    if (near(x, y, x, y, r)) {
                        cut = true;
                        piece = null;
                    } else {
                        if (piece == null) {
                            piece = new InkStroke(nextId++, s.argb, s.width, s.flat);
                            piece.done = true;
                            pieces.add(piece);
                        }
                        piece.add(x / w, y / h, now);
                    }
                }
            }
            if (!cut) {
                continue;
            }
            out.append("R ").append(s.id).append('\n');
            strokes.remove(i);
            for (InkStroke p : pieces) {
                if (p.count > 1) {
                    p.writeAll(out);
                    strokes.add(i++, p);
                }
            }
            i--;
        }
        erasePath.clear();
        if (out.length() > 0) {
            overlay.link.send(out);
        }
    }

    private boolean touches(InkStroke s, float r, float w, float h) {
        for (int j = 0; j < s.count; j++) {
            int a = Math.max(0, j - 1);
            if (near(s.u(a) * w, s.v(a) * h, s.u(j) * w, s.v(j) * h, r)) {
                return true;
            }
        }
        return false;
    }

    // Is this piece of ink within r of any part of the eraser's path?
    private boolean near(float ax, float ay, float bx, float by, float r) {
        for (float[] e : erasePath) {
            float cx = e[0] - stream.left, cy = e[1] - stream.top, dx = e[2] - stream.left, dy = e[3] - stream.top;
            if (Math.max(ax, bx) < Math.min(cx, dx) - r || Math.min(ax, bx) > Math.max(cx, dx) + r
                    || Math.max(ay, by) < Math.min(cy, dy) - r || Math.min(ay, by) > Math.max(cy, dy) + r) {
                continue;
            }
            if (segmentDistance(ax, ay, bx, by, cx, cy, dx, dy) < r) {
                return true;
            }
        }
        return false;
    }

    static float segmentDistance(float ax, float ay, float bx, float by, float cx, float cy, float dx, float dy) {
        float d1 = cross(cx, cy, dx, dy, ax, ay), d2 = cross(cx, cy, dx, dy, bx, by);
        float d3 = cross(ax, ay, bx, by, cx, cy), d4 = cross(ax, ay, bx, by, dx, dy);
        if (((d1 > 0) != (d2 > 0)) && ((d3 > 0) != (d4 > 0)) && d1 != 0 && d2 != 0 && d3 != 0 && d4 != 0) {
            return 0;
        }
        return Math.min(Math.min(pointDistance(ax, ay, cx, cy, dx, dy), pointDistance(bx, by, cx, cy, dx, dy)),
                Math.min(pointDistance(cx, cy, ax, ay, bx, by), pointDistance(dx, dy, ax, ay, bx, by)));
    }

    private static float cross(float ax, float ay, float bx, float by, float px, float py) {
        return (bx - ax) * (py - ay) - (by - ay) * (px - ax);
    }

    private static float pointDistance(float px, float py, float ax, float ay, float bx, float by) {
        float vx = bx - ax, vy = by - ay, len = vx * vx + vy * vy;
        float t = len == 0 ? 0 : InkTool.clamp(((px - ax) * vx + (py - ay) * vy) / len, 0, 1);
        return (float) Math.hypot(px - ax - vx * t, py - ay - vy * t);
    }

    // ---- drawing ----------------------------------------------------------------------------

    @Override
    protected void onDraw(Canvas canvas) {
        applyEraser();
        boolean remote = overlay.laptopShowsInk();
        long now = SystemClock.uptimeMillis();
        long cutoff = remote ? now - overlay.echoMs() : Long.MIN_VALUE;
        boolean again = false;
        float w = stream.width(), h = stream.height();

        canvas.save();
        canvas.translate(stream.left, stream.top);
        canvas.clipRect(0, 0, w, h);
        for (int i = 0; i < strokes.size(); i++) {
            InkStroke s = strokes.get(i);
            if (s.times[s.count - 1] < cutoff) {
                continue; // the mirrored picture already shows all of it
            }
            int from = 0;
            while (from < s.count - 1 && s.times[from] < cutoff) {
                from++;
            }
            drawStroke(canvas, s, w, h, from);
            again |= remote;
        }
        canvas.restore();

        if (erasing && pointer != -1) {
            float r = ERASER_RADIUS_DP * dp;
            ring.setStrokeWidth(3 * dp);
            ring.setColor(0x40000000);
            canvas.drawCircle(rawX, rawY, r, ring);
            ring.setStrokeWidth(1.5f * dp);
            ring.setColor(0xFFFFFFFF);
            canvas.drawCircle(rawX, rawY, r, ring);
        }
        if (again) {
            postInvalidateOnAnimation();
        }
    }

    private void drawStroke(Canvas canvas, InkStroke s, float w, float h, int from) {
        paint.setColor(s.argb);
        float width = s.width * h;
        if (s.count == 1) {
            paint.setStyle(Paint.Style.FILL);
            canvas.drawCircle(s.u(0) * w, s.v(0) * h, width / 2, paint);
            paint.setStyle(Paint.Style.STROKE);
            return;
        }
        paint.setStrokeWidth(width);
        paint.setStrokeCap(s.flat || from > 0 ? Paint.Cap.BUTT : Paint.Cap.ROUND);
        s.buildPath(path, w, h, from);
        canvas.drawPath(path, paint);
        if (from > 0 && !s.flat) {
            // Only the far end is the real end of the line: give it its round tip back
            endCap(canvas, s, w, h, width);
        }
    }

    private void endCap(Canvas canvas, InkStroke s, float w, float h, float width) {
        int n = s.count - 1;
        float x = s.u(n) * w, y = s.v(n) * h;
        float a = (float) Math.toDegrees(Math.atan2(y - s.v(n - 1) * h, x - s.u(n - 1) * w));
        paint.setStyle(Paint.Style.FILL);
        canvas.drawArc(x - width / 2, y - width / 2, x + width / 2, y + width / 2, a - 90, 180, true, paint);
        paint.setStyle(Paint.Style.STROKE);
    }

    /**
     * The 1 euro filter: steadies slow strokes, stays out of the way of fast ones. Both axes share one
     * speed, so a straight swipe stays straight.
     */
    private static final class OneEuro {
        private static final float MIN_CUTOFF = 4f, BETA = 0.012f, SPEED_CUTOFF = 1f;
        float x, y;
        private float vx, vy;
        private long t;

        void reset(float px, float py, long time) {
            x = px;
            y = py;
            vx = vy = 0;
            t = time;
        }

        void add(float px, float py, long time) {
            float dt = Math.max(1, time - t) / 1000f;
            t = Math.max(t, time);
            float a = alpha(SPEED_CUTOFF, dt);
            vx += a * ((px - x) / dt - vx);
            vy += a * ((py - y) / dt - vy);
            a = alpha(MIN_CUTOFF + BETA * (float) Math.hypot(vx, vy), dt);
            x += a * (px - x);
            y += a * (py - y);
        }

        private static float alpha(float cutoff, float dt) {
            float r = 1 / (2 * (float) Math.PI * cutoff);
            return dt / (dt + r);
        }
    }
}
