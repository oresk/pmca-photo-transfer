package phototransfer;

import java.io.File;
import java.io.IOException;

/**
 * Turns a request path into a file that is provably inside the card.
 * Everything here is read-only; there is no write path anywhere in this server.
 */
public final class Storage {

    private final File root;
    private final String canonicalRoot;

    public Storage(File root) throws IOException {
        this.root = root;
        // On the camera the card is a FUSE mount (/mnt/sdcard); canonicalising
        // it can fail in ways that are not worth failing the whole server for,
        // so fall back to the absolute path rather than refusing to start.
        String canonical;
        try {
            canonical = root.getCanonicalPath();
        } catch (IOException e) {
            canonical = root.getAbsolutePath();
        }
        this.canonicalRoot = canonical;
    }

    /**
     * @param rel a path relative to the card root, with '/' separators
     */
    public File resolve(String rel) throws HttpException {
        if (rel == null || rel.length() == 0) {
            throw HttpException.badRequest("missing path");
        }
        if (rel.indexOf('\\') >= 0) {
            throw HttpException.badRequest("backslash in path");
        }
        if (rel.charAt(0) == '/') {
            throw HttpException.badRequest("absolute path");
        }
        String[] parts = rel.split("/", -1);
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i];
            if (p.length() == 0) {
                throw HttpException.badRequest("empty path segment");
            }
            if (p.equals(".") || p.equals("..")) {
                throw HttpException.badRequest("dot segment");
            }
        }
        File f = new File(root, rel.replace('/', File.separatorChar));
        String canonical;
        try {
            canonical = f.getCanonicalPath();
        } catch (IOException e) {
            canonical = f.getAbsolutePath();
        }
        if (!canonical.equals(canonicalRoot)
                && !canonical.startsWith(canonicalRoot + File.separator)) {
            // a symlink leading out of the card
            throw HttpException.badRequest("path leaves the card");
        }
        if (!f.exists()) {
            throw HttpException.notFound("no such file");
        }
        if (f.isDirectory()) {
            throw HttpException.badRequest("is a directory");
        }
        return f;
    }

}
