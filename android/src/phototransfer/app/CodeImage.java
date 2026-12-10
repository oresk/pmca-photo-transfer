package phototransfer.app;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;

import phototransfer.Qr;

/**
 * The QR code as the camera's LCD draws it.
 *
 * The black square is always the same fraction of the box, whatever the
 * payload: the JOIN code needs 33 modules and the URL code only 25, and a quiet
 * zone counted in modules eats a bigger share of the smaller code — which is
 * why the page code used to look smaller than the Wi-Fi one. 440 of 512 leaves
 * 36 px of white, i.e. between 2 and 4 modules of quiet zone depending on the
 * payload: plenty for a decoder, identical for the eye.
 */
final class CodeImage {

    private CodeImage() {
    }

    private static final int CODE_PX = 440;
    private static final int BOX_PX = 512;

    static Bitmap draw(Qr code) {
        int n = code.size();
        Bitmap canvas = Bitmap.createBitmap(BOX_PX, BOX_PX, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(canvas);
        c.drawColor(Color.WHITE);
        Paint black = new Paint();
        black.setColor(Color.BLACK);
        // no antialiasing: a module boundary that lands mid-pixel would blur
        black.setAntiAlias(false);
        float m = (float) CODE_PX / n;
        float o = (BOX_PX - CODE_PX) / 2f;
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                if (code.dark(x, y)) {
                    c.drawRect(o + x * m, o + y * m, o + (x + 1) * m, o + (y + 1) * m, black);
                }
            }
        }
        return canvas;
    }
}
