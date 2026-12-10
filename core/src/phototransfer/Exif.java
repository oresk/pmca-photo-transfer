package phototransfer;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;

/**
 * The handful of shooting details a photographer actually looks at, read out of
 * the Exif block the camera already wrote. Same machinery as the preview
 * finder: no decoding, a few small reads, and every field optional.
 *
 *   {"camera":"ILCE-6000","lens":"E 35mm F1.8 OSS","shutter":"1/250 s",
 *    "aperture":"f/4.0","iso":"ISO 400","focal":"35 mm (52 mm eq.)",
 *    "bias":"+0.3 EV","taken":"2026:11:17 16:16:12","wb":"auto","flash":"no"}
 */
public final class Exif {

    private Exif() {
    }

    public static String toJson(File f, String kind) throws IOException {
        RandomAccessFile raf = null;
        Tiff tiff = null;
        try {
            long base;
            if ("jpg".equals(kind)) {
                raf = new RandomAccessFile(f, "r");
                base = Preview.findExif(raf);
                if (base < 0) {
                    return "{}";
                }
                tiff = Tiff.open(raf, base);
            } else if ("arw".equals(kind)) {
                tiff = Tiff.open(f, 0);
            } else {
                return "{}";
            }

            long[] ifd0 = tiff.ifd0Entries();
            long[] exif = tiff.ifd(Tiff.value(ifd0, 0x8769));   // ExifIFD

            StringBuilder j = new StringBuilder(256);
            j.append('{');
            add(j, "camera", tiff.ascii(ifd0, 0x0110));                 // Model
            add(j, "make", tiff.ascii(ifd0, 0x010f));                   // Make
            add(j, "lens", tiff.ascii(exif, 0xa434));                   // LensModel
            add(j, "taken", tiff.ascii(exif, 0x9003));                  // DateTimeOriginal
            add(j, "shutter", shutter(tiff.rational(exif, 0x829a)));     // ExposureTime
            add(j, "aperture", aperture(tiff.rational(exif, 0x829d)));   // FNumber
            add(j, "iso", iso(tiff, exif));
            add(j, "focal", focal(tiff, exif));
            add(j, "bias", bias(tiff.rational(exif, 0x9204)));           // ExposureBiasValue
            add(j, "wb", tiff.shortValue(exif, 0xa403) == 1 ? "manual" : "auto");
            add(j, "flash", (tiff.shortValue(exif, 0x9209) & 1) == 1 ? "fired" : "no");
            StringBuilder out = new StringBuilder(j.length() + 2);
            out.append(j);
            if (out.charAt(out.length() - 1) == ',') {
                out.setLength(out.length() - 1);
            }
            out.append('}');
            return out.toString();
        } catch (Exception e) {
            return "{}";
        } finally {
            if (tiff != null) {
                tiff.close();
            } else if (raf != null) {
                try {
                    raf.close();
                } catch (IOException e) {
                    // ignore
                }
            }
        }
    }

    private static void add(StringBuilder j, String key, String value) {
        if (value == null || value.length() == 0) {
            return;
        }
        j.append(phototransfer.Json.str(key)).append(':').append(phototransfer.Json.str(value)).append(',');
    }

    private static String shutter(double seconds) {
        if (Double.isNaN(seconds) || seconds <= 0) {
            return null;
        }
        if (seconds >= 1) {
            return trim(seconds) + " s";
        }
        return "1/" + Math.round(1 / seconds) + " s";
    }

    private static String aperture(double f) {
        if (Double.isNaN(f) || f <= 0) {
            return null;
        }
        return "f/" + trim(Math.round(f * 10) / 10.0);
    }

    private static String iso(Tiff tiff, long[] exif) throws IOException {
        int iso = (int) tiff.shortValue(exif, 0x8827);   // ISOSpeedRatings
        return iso > 0 ? "ISO " + iso : null;
    }

    private static String focal(Tiff tiff, long[] exif) throws IOException {
        double mm = tiff.rational(exif, 0x920a);
        if (Double.isNaN(mm) || mm <= 0) {
            return null;
        }
        int eq = (int) tiff.shortValue(exif, 0xa405);    // FocalLengthIn35mmFilm
        String s = Math.round(mm) + " mm";
        return eq > 0 ? s + " (" + eq + " mm eq.)" : s;
    }

    private static String bias(double ev) {
        if (Double.isNaN(ev)) {
            return null;
        }
        if (Math.abs(ev) < 0.05) {
            return "0 EV";
        }
        return (ev > 0 ? "+" : "") + trim(Math.round(ev * 10) / 10.0) + " EV";
    }

    private static String trim(double v) {
        if (v == Math.rint(v)) {
            return String.valueOf((long) v);
        }
        return String.valueOf(v);
    }
}
