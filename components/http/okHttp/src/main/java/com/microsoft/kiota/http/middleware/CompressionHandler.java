package com.microsoft.kiota.http.middleware;

import static com.microsoft.kiota.http.TelemetrySemanticConventions.EXPERIMENTAL_HTTP_REQUEST_BODY_SIZE;

import com.microsoft.kiota.http.middleware.options.CompressionHandlerOption;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Scope;

import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;

import okhttp3.Interceptor;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

import okio.Buffer;
import okio.BufferedSink;
import okio.GzipSink;
import okio.Okio;

import java.io.IOException;
import java.util.Locale;
import java.util.Objects;

/**
 * Compresses request bodies with gzip.
 * If the server answers a compressed request with 415 Unsupported Media Type, the request is
 * sent once more with the original, uncompressed body.
 * This handler is not part of the default interceptors. Add it before the RedirectHandler and
 * the RetryHandler so the body is only compressed once.
 */
public class CompressionHandler implements Interceptor {
    private static final String CONTENT_ENCODING_HEADER = "Content-Encoding";
    private static final String CONTENT_RANGE_HEADER = "Content-Range";
    private static final String CONTENT_LENGTH_HEADER = "Content-Length";
    private static final String GZIP = "gzip";
    private static final int UNSUPPORTED_MEDIA_TYPE = 415;

    private final CompressionHandlerOption options;

    /**
     * Create a new instance of the CompressionHandler class with the default options
     */
    public CompressionHandler() {
        this(new CompressionHandlerOption());
    }

    /**
     * Create a new instance of the CompressionHandler class with the provided options
     * @param options The options to use for the handler
     */
    public CompressionHandler(@Nonnull final CompressionHandlerOption options) {
        this.options = Objects.requireNonNull(options, "parameter options cannot be null");
    }

    /** {@inheritDoc} */
    @Override
    @SuppressWarnings("UnknownNullness")
    @Nonnull public Response intercept(final Chain chain) throws IOException {
        Objects.requireNonNull(chain, "parameter chain cannot be null");
        Request request = chain.request();
        CompressionHandlerOption compressionOption = request.tag(CompressionHandlerOption.class);
        if (compressionOption == null) {
            compressionOption = options;
        }
        final Span span =
                ObservabilityHelper.getSpanForRequest(request, "CompressionHandler_Intercept");
        Scope scope = null;
        if (span != null) {
            scope = span.makeCurrent();
            span.setAttribute(
                    "com.microsoft.kiota.handler.compression.enable",
                    compressionOption.getEnableCompression());
            request = request.newBuilder().tag(Span.class, span).build();
        }
        try {
            final RequestBody body = request.body();
            if (!compressionOption.getEnableCompression() || !canCompress(request, body)) {
                return chain.proceed(request);
            }
            final byte[] uncompressedBody = readBody(body);
            if (uncompressedBody.length == 0) {
                return chain.proceed(request);
            }
            final byte[] compressedBody = gzip(uncompressedBody);
            final Request compressedRequest =
                    request.newBuilder()
                            .header(CONTENT_ENCODING_HEADER, GZIP)
                            .removeHeader(CONTENT_LENGTH_HEADER)
                            .method(
                                    request.method(),
                                    RequestBody.create(compressedBody, body.contentType()))
                            .build();
            if (span != null) {
                span.setAttribute("http.request.body.compressed", true);
                span.setAttribute(
                        EXPERIMENTAL_HTTP_REQUEST_BODY_SIZE, (long) compressedBody.length);
            }

            final Response response = chain.proceed(compressedRequest);
            if (response.code() != UNSUPPORTED_MEDIA_TYPE
                    || !isResponseToRequest(response, compressedRequest)) {
                return response;
            }

            // The server does not accept compressed bodies, send the original body once
            response.close();
            if (span != null) {
                span.setAttribute("http.request.body.compressed", false);
                span.setAttribute(
                        EXPERIMENTAL_HTTP_REQUEST_BODY_SIZE, (long) uncompressedBody.length);
            }
            final Request uncompressedRequest =
                    request.newBuilder()
                            .method(
                                    request.method(),
                                    RequestBody.create(uncompressedBody, body.contentType()))
                            .build();
            return chain.proceed(uncompressedRequest);
        } finally {
            if (scope != null) {
                scope.close();
            }
            if (span != null) {
                span.end();
            }
        }
    }

    /**
     * Bodies that are already encoded or that carry a byte range are sent as they are.
     * One-shot and duplex bodies are not buffered, so they cannot be sent again uncompressed.
     */
    private static boolean canCompress(
            @Nonnull final Request request, @Nullable final RequestBody body) {
        if (body == null || body.isOneShot() || body.isDuplex()) {
            return false;
        }
        if (request.header(CONTENT_ENCODING_HEADER) != null) {
            return false;
        }
        final String contentRange = request.header(CONTENT_RANGE_HEADER);
        return contentRange == null || !contentRange.toLowerCase(Locale.ROOT).contains("bytes");
    }

    /**
     * A 415 from another hop, after a redirect for example, must not replay the original request.
     */
    private static boolean isResponseToRequest(
            @Nonnull final Response response, @Nonnull final Request request) {
        final Request responseRequest = response.request();
        return responseRequest.url().equals(request.url())
                && GZIP.equals(responseRequest.header(CONTENT_ENCODING_HEADER));
    }

    @Nonnull private static byte[] readBody(@Nonnull final RequestBody body) throws IOException {
        final Buffer buffer = new Buffer();
        body.writeTo(buffer);
        return buffer.readByteArray();
    }

    @Nonnull private static byte[] gzip(@Nonnull final byte[] content) throws IOException {
        final Buffer compressed = new Buffer();
        try (BufferedSink sink = Okio.buffer(new GzipSink(compressed))) {
            sink.write(content);
        }
        return compressed.readByteArray();
    }
}
