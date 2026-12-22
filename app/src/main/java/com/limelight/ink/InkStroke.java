package com.limelight.ink;

import android.graphics.Path;

import java.util.Arrays;

/**
 * One line of ink. Points are fractions of the mirrored screen (0..1), so the tablet and the
 * laptop draw the same shape whatever their resolutions are.
 */
final class InkStroke {
    final int id;
    final int argb;
    final float width;      // fraction of the screen height
    final boolean flat;     // highlighter: flat ends
    float[] pts = new float[64];
    long[] times = new long[32];
    int count;
    int sent;               // points already sent to the laptop
    boolean done;

    InkStroke(int id, int argb, float width, boolean flat) {
        this.id = id;
        this.argb = argb;
        this.width = width;
        this.flat = flat;
    }

    void add(float u, float v, long now) {
        if (count == times.length) {
            pts = Arrays.copyOf(pts, pts.length * 2);
            times = Arrays.copyOf(times, times.length * 2);
        }
        pts[count * 2] = u;
        pts[count * 2 + 1] = v;
        times[count++] = now;
    }

    float u(int i) {
        return pts[i * 2];
    }

    float v(int i) {
        return pts[i * 2 + 1];
    }

    /** Smooth curve through the midpoints, from point {@code from}. The laptop uses the same maths. */
    void buildPath(Path out, float w, float h, int from) {
        out.rewind();
        if (count == 0) {
            return;
        }
        if (from <= 0) {
            out.moveTo(u(0) * w, v(0) * h);
            from = 0;
        } else {
            from = Math.min(from, count - 1);
            out.moveTo((u(from - 1) + u(from)) / 2 * w, (v(from - 1) + v(from)) / 2 * h);
        }
        for (int i = Math.max(from, 1); i < count - 1; i++) {
            out.quadTo(u(i) * w, v(i) * h, (u(i) + u(i + 1)) / 2 * w, (v(i) + v(i + 1)) / 2 * h);
        }
        out.lineTo(u(count - 1) * w, v(count - 1) * h);
    }

    /** "B id argb width cap x y x y ..." with every point; width in millionths, points in 1/65535. */
    void writeAll(StringBuilder sb) {
        sb.append("B ").append(id).append(' ').append(Integer.toHexString(argb)).append(' ')
                .append(Math.round(width * 1e6f)).append(' ').append(flat ? 1 : 0);
        writePoints(sb, 0);
    }

    void writePoints(StringBuilder sb, int from) {
        for (int i = from; i < count; i++) {
            sb.append(' ').append(Math.round(u(i) * 65535)).append(' ').append(Math.round(v(i) * 65535));
        }
        sb.append('\n');
        sent = count;
    }
}
