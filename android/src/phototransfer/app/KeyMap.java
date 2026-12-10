package phototransfer.app;

import android.view.KeyEvent;

/**
 * What the α6000's buttons actually report.
 *
 * Read off the log on a real body: everything except the four-way, centre and
 * MENU arrives with {@code keyCode == 0}, so the scan code is the only thing
 * worth switching on. Keeping the numbers and the "is this button pressed?"
 * questions in one place means the panel's behaviour can be read without
 * scrolling through a 900-line activity — and the mapping is a plain static
 * table, so a different body only ever has to be measured and added here.
 */
final class KeyMap {

    private KeyMap() {
    }

    static final int CENTRE = 232;      // also KEYCODE_DPAD_CENTER
    static final int UP = 103;          // also KEYCODE_DPAD_UP
    static final int DOWN = 108;        // also KEYCODE_DPAD_DOWN
    static final int MENU = 514;        // also KEYCODE_MENU
    static final int TRASH = 595;
    static final int FN = 520;
    static final int PLAY = 207;
    /** the wheel's own two events; they step the codes, they do not mean "the next key" */
    static final int WHEEL_A = 516;
    static final int WHEEL_B = 518;
    /**
     * The AEL button, which is not otherwise used while the page is being
     * served: it opens the debug panel in the spare half of the LCD.
     *
     * -1 means "not measured yet". It is filled in from the log, the same way
     * every other code in this file was: press it once and read
     * `key: key <keyCode> scan <scanCode>` off PHOTOXFR/LOG.TXT. Until then the
     * panel can still be opened with /__dev/debug?on=1.
     */
    static final int AEL = -1;
    /** what the footer calls that button, so the hint follows the measurement */
    static final String AEL_NAME = "AEL";

    static boolean isCentre(int keyCode, int scan) {
        return keyCode == KeyEvent.KEYCODE_DPAD_CENTER || scan == CENTRE;
    }

    static boolean isUp(int keyCode, int scan) {
        return keyCode == KeyEvent.KEYCODE_DPAD_UP || scan == UP;
    }

    static boolean isDown(int keyCode, int scan) {
        return keyCode == KeyEvent.KEYCODE_DPAD_DOWN || scan == DOWN;
    }

    /** MENU, BACK or the trash button: all of them mean "leave" */
    static boolean isLeave(int keyCode, int scan) {
        return keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_BACK
                || scan == MENU || scan == TRASH;
    }

    /** the same, but without the "confirm yes" meaning MENU has in a dialog */
    static boolean isNo(int keyCode, int scan) {
        return scan == FN || keyCode == KeyEvent.KEYCODE_BACK
                || keyCode == KeyEvent.KEYCODE_MENU || scan == MENU;
    }

    static boolean isFn(int scan) {
        return scan == FN;
    }

    /** the two events a wheel emits when it steps: they must not move the codes twice */
    static boolean isWheel(int scan) {
        return scan == WHEEL_A || scan == WHEEL_B;
    }
}
