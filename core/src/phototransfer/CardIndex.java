package phototransfer;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * The card, as the phone sees it: JPEGs, RAWs and the two clip layouts Sony
 * uses, newest first. Everything else (AVF_INFO, DCIM/.thumbnails, the rest of
 * PRIVATE) is deliberately invisible.
 */
public final class CardIndex {

    public static final class Item {
        public final String path;   // relative to the card root, '/' separated
        public final long size;
        public final long modified; // epoch millis
        public final String kind;      // jpg | arw | mp4 | mts

        public Item(String path, long size, long modified, String kind) {
            this.path = path;
            this.size = size;
            this.modified = modified;
            this.kind = kind;
        }
    }

    private CardIndex() {
    }

    public static String kindOf(String name) {
        String n = name.toLowerCase();
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) {
            return "jpg";
        }
        if (n.endsWith(".arw")) {
            return "arw";
        }
        if (n.endsWith(".mp4")) {
            return "mp4";
        }
        if (n.endsWith(".mts")) {
            return "mts";
        }
        return null;
    }

    public static List<Item> list(File cardRoot) {
        List<Item> out = new ArrayList<Item>();
        if (cardRoot == null || !cardRoot.isDirectory()) {
            return out;
        }
        // DCIM: all DCF folders
        walk(new File(cardRoot, "DCIM"), "DCIM", out, true);
        // MP_ROOT/100ANV01/MAH00001.MP4
        walk(new File(cardRoot, "MP_ROOT"), "MP_ROOT", out, true);
        // XAVC S clips
        walk(new File(cardRoot, "PRIVATE/M4ROOT/CLIP"), "PRIVATE/M4ROOT/CLIP", out, false);
        // AVCHD clips
        walk(new File(cardRoot, "PRIVATE/AVCHD/BDMV/STREAM"), "PRIVATE/AVCHD/BDMV/STREAM", out, false);

        Collections.sort(out, new Comparator<Item>() {
            public int compare(Item a, Item b) {
                if (a.modified != b.modified) {
                    return a.modified > b.modified ? -1 : 1;
                }
                return b.path.compareTo(a.path);
            }
        });
        return out;
    }

    private static void walk(File dir, String prefix, List<Item> out, boolean recurse) {
        File[] children = dir.listFiles();
        if (children == null) {
            return;
        }
        for (int i = 0; i < children.length; i++) {
            File f = children[i];
            String name = f.getName();
            if (name.startsWith(".")) {
                continue;
            }
            String rel = prefix + "/" + name;
            if (f.isDirectory()) {
                if (recurse) {
                    walk(f, rel, out, true);
                }
                continue;
            }
            String kind = kindOf(name);
            if (kind == null) {
                continue;
            }
            // deliberately no per-file reads here: opening 260 files to look up
            // their orientation took this walk from 2 s to 10 s on a real card
            out.add(new Item(rel, f.length(), f.lastModified(), kind));
        }
    }
}
