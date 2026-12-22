package com.limelight.ink;

import android.content.SharedPreferences;

import com.limelight.R;

/** The seven drawing tools: three pens, three highlighters and the eraser. */
final class InkTool {
    static final int COUNT = 7;
    static final int DEFAULT = 0;
    static final int ERASER = 6;

    final int index;
    final String name;
    final int rgb;
    final boolean highlighter;
    final int icon;
    final float minSize, maxSize;
    float sizePt;   // points on the laptop's screen, like a font size
    float opacity;  // 0..1

    private InkTool(int index, String name, int rgb, boolean highlighter, int icon,
                    float minSize, float maxSize, float sizePt, float opacity) {
        this.index = index;
        this.name = name;
        this.rgb = rgb;
        this.highlighter = highlighter;
        this.icon = icon;
        this.minSize = minSize;
        this.maxSize = maxSize;
        this.sizePt = sizePt;
        this.opacity = opacity;
    }

    boolean isEraser() {
        return index == ERASER;
    }

    int argb() {
        return (Math.round(opacity * 255) << 24) | (rgb & 0xFFFFFF);
    }

    private static InkTool pen(int i, String name, int rgb) {
        return new InkTool(i, name, rgb, false, R.drawable.ink_pencil, 1, 14, 4, 0.85f);
    }

    private static InkTool highlighter(int i, String name, int rgb) {
        // 16 pt covers a line of 16-point text from the top of its tall letters to its tails
        return new InkTool(i, name, rgb, true, R.drawable.ink_highlighter, 8, 48, 16, 0.45f);
    }

    static InkTool[] load(SharedPreferences prefs) {
        InkTool[] tools = {
                pen(0, "Red pen", 0xF0383C),
                pen(1, "Blue pen", 0x2B74FF),
                pen(2, "Green pen", 0x1FAE5B),
                highlighter(3, "Yellow highlighter", 0xFFDD0A),
                highlighter(4, "Pink highlighter", 0xFF5CAB),
                highlighter(5, "Blue highlighter", 0x2FD3F2),
                new InkTool(ERASER, "Eraser", 0xFFFFFF, false, R.drawable.ink_eraser, 1, 1, 1, 1),
        };
        for (InkTool t : tools) {
            t.sizePt = clamp(prefs.getFloat("size" + t.index, t.sizePt), t.minSize, t.maxSize);
            t.opacity = clamp(prefs.getFloat("opacity" + t.index, t.opacity), 0.1f, 1);
        }
        return tools;
    }

    void save(SharedPreferences prefs) {
        prefs.edit().putFloat("size" + index, sizePt).putFloat("opacity" + index, opacity).apply();
    }

    static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
