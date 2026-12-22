package com.limelight;

import android.accessibilityservice.AccessibilityService;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

/**
 * Laptop Mirror: catches the tablet's volume buttons while a mirror stream is on screen and sends
 * them to the PC instead. Needed on Googlebook OS, where the window manager handles volume keys
 * before any app sees them; accessibility key filtering runs before that. In every other app the
 * keys pass straight through. Enable in Settings > Accessibility > Laptop Mirror volume buttons.
 */
public class MirrorVolumeKeyService extends AccessibilityService {
    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        if (code != KeyEvent.KEYCODE_VOLUME_UP && code != KeyEvent.KEYCODE_VOLUME_DOWN) {
            return false;
        }
        return Game.handleMirrorVolumeFromService(event);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
    }

    @Override
    public void onInterrupt() {
    }
}
