package phototransfer;

/** A response the router decided on. Never thrown at the network layer. */
public final class HttpException extends Exception {

    private static final long serialVersionUID = 1L;

    public final int status;

    public HttpException(int status, String message) {
        super(message);
        this.status = status;
    }

    public static HttpException badRequest(String why) {
        return new HttpException(400, why);
    }

    public static HttpException notFound(String why) {
        return new HttpException(404, why);
    }
}
