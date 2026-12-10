package phototransfer;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.util.LinkedHashMap;
import java.util.Map;

/** One HTTP response. Headers plus a body that is either memory or a file. */
public final class Response {

    public final int status;
    public final String contentType;
    public final Map<String, String> headers = new LinkedHashMap<String, String>();

    /**
     * Why this response exists, in one line, for the log. Null on success: the
     * log line for a 404 that says only "404" costs the reader a trip to the
     * code to find out which 404 it was.
     */
    public String note;

    /** exactly one of these is set (a 0-length body is an empty byte array) */
    public byte[] bytes;
    public File file;
    public long fileOffset;
    public long fileLength;

    public Response(int status, String contentType) {
        this.status = status;
        this.contentType = contentType;
    }

    public static Response ok(String contentType, byte[] body) {
        Response r = new Response(200, contentType);
        r.bytes = body;
        return r;
    }

    public static Response text(String contentType, String body) {
        return ok(contentType, utf8(body));
    }

    public static Response json(String body) {
        return ok("application/json; charset=utf-8", utf8(body));
    }

    public static Response error(int status, String message) {
        Response r = new Response(status, "application/json; charset=utf-8");
        r.bytes = utf8("{\"error\":" + Json.str(message) + "}");
        r.note = message;
        return r;
    }

    /** A whole file, streamed. */
    public static Response file(File f, String contentType) throws IOException {
        Response r = new Response(200, contentType);
        r.file = f;
        r.fileOffset = 0;
        r.fileLength = f.length();
        return r;
    }

    /** A slice of a file, for Range requests. */
    public static Response range(File f, String contentType, long offset, long length) {
        Response r = new Response(206, contentType);
        r.file = f;
        r.fileOffset = offset;
        r.fileLength = length;
        return r;
    }

    public long length() {
        if (file != null) {
            return fileLength;
        }
        return bytes == null ? 0 : bytes.length;
    }

    public InputStream body() throws IOException {
        if (file != null) {
            FileInputStream in = new FileInputStream(file);
            long skipped = 0;
            while (skipped < fileOffset) {
                long n = in.skip(fileOffset - skipped);
                if (n <= 0) {
                    in.close();
                    throw new IOException("cannot seek to " + fileOffset + " in " + file);
                }
                skipped += n;
            }
            return in;
        }
        return new ByteArrayInputStream(bytes == null ? new byte[0] : bytes);
    }

    public Response header(String name, String value) {
        headers.put(name, value);
        return this;
    }

    static byte[] utf8(String s) {
        return toBytes(s, "UTF-8");
    }

    static byte[] toBytes(String s, String charset) {
        try {
            return s.getBytes(charset);
        } catch (UnsupportedEncodingException e) {
            throw new RuntimeException(e);
        }
    }

    public static String reason(int status) {
        switch (status) {
            case 200:
                return "OK";
            case 204:
                return "No Content";
            case 206:
                return "Partial Content";
            case 304:
                return "Not Modified";
            case 400:
                return "Bad Request";
            case 403:
                return "Forbidden";
            case 404:
                return "Not Found";
            case 405:
                return "Method Not Allowed";
            case 416:
                return "Range Not Satisfiable";
            case 500:
                return "Internal Server Error";
            case 503:
                return "Service Unavailable";
            default:
                return "Status " + status;
        }
    }
}
