package com.microsoft.kiota.http.middleware;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.microsoft.kiota.http.middleware.options.CompressionHandlerOption;

import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

import okio.Buffer;
import okio.BufferedSink;
import okio.GzipSource;
import okio.Okio;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

class CompressionHandlerTest {
    private static final MediaType JSON = MediaType.parse("application/json");
    private static final String PAYLOAD = "{\"displayName\":\"compress me please\"}";

    /** Records every request it receives and answers with the next status code. */
    private static class RecordingHandler implements Interceptor {
        final List<Request> requests = new ArrayList<>();
        final List<byte[]> bodies = new ArrayList<>();
        private final int[] statusCodes;
        private final String answerUrl;

        RecordingHandler(int... statusCodes) {
            this(null, statusCodes);
        }

        RecordingHandler(String answerUrl, int... statusCodes) {
            this.answerUrl = answerUrl;
            this.statusCodes = statusCodes.length == 0 ? new int[] {200} : statusCodes;
        }

        @Override
        public Response intercept(Chain chain) throws IOException {
            final Request request = chain.request();
            requests.add(request);
            final Buffer buffer = new Buffer();
            final RequestBody body = request.body();
            if (body != null) {
                body.writeTo(buffer);
            }
            bodies.add(buffer.readByteArray());
            final int code = statusCodes[Math.min(requests.size(), statusCodes.length) - 1];
            final Request answered =
                    answerUrl == null ? request : request.newBuilder().url(answerUrl).build();
            return new Response.Builder()
                    .code(code)
                    .message("status " + code)
                    .protocol(Protocol.HTTP_1_1)
                    .request(answered)
                    .body(ResponseBody.create("", JSON))
                    .build();
        }
    }

    private static Response send(Interceptor handler, RecordingHandler recorder, Request request)
            throws IOException {
        final OkHttpClient client =
                new OkHttpClient.Builder().addInterceptor(handler).addInterceptor(recorder).build();
        return client.newCall(request).execute();
    }

    private static Request.Builder post(RequestBody body) {
        return new Request.Builder().url("https://graph.microsoft.com/v1.0/me").post(body);
    }

    private static RequestBody jsonBody() {
        return RequestBody.create(PAYLOAD.getBytes(StandardCharsets.UTF_8), JSON);
    }

    private static String gunzip(byte[] content) throws IOException {
        final Buffer compressed = new Buffer().write(content);
        try (GzipSource source = new GzipSource(compressed)) {
            return Okio.buffer(source).readUtf8();
        }
    }

    @Test
    void compressesTheRequestBody() throws IOException {
        final RecordingHandler recorder = new RecordingHandler();
        try (Response response =
                send(new CompressionHandler(), recorder, post(jsonBody()).build())) {
            assertEquals(200, response.code());
        }
        assertEquals(1, recorder.requests.size());
        final Request sent = recorder.requests.get(0);
        assertEquals("gzip", sent.header("Content-Encoding"));
        assertEquals(JSON, sent.body().contentType());
        assertEquals(recorder.bodies.get(0).length, sent.body().contentLength());
        assertEquals(PAYLOAD, gunzip(recorder.bodies.get(0)));
    }

    @Test
    void doesNotCompressWhenDisabled() throws IOException {
        final RecordingHandler recorder = new RecordingHandler();
        send(
                        new CompressionHandler(new CompressionHandlerOption(false)),
                        recorder,
                        post(jsonBody()).build())
                .close();
        assertNull(recorder.requests.get(0).header("Content-Encoding"));
        assertEquals(PAYLOAD, new String(recorder.bodies.get(0), StandardCharsets.UTF_8));
    }

    @Test
    void requestOptionTakesPrecedenceOverHandlerOption() throws IOException {
        final RecordingHandler enabledPerRequest = new RecordingHandler();
        send(
                        new CompressionHandler(new CompressionHandlerOption(false)),
                        enabledPerRequest,
                        post(jsonBody())
                                .tag(
                                        CompressionHandlerOption.class,
                                        new CompressionHandlerOption(true))
                                .build())
                .close();
        assertEquals("gzip", enabledPerRequest.requests.get(0).header("Content-Encoding"));

        final RecordingHandler disabledPerRequest = new RecordingHandler();
        send(
                        new CompressionHandler(),
                        disabledPerRequest,
                        post(jsonBody())
                                .tag(
                                        CompressionHandlerOption.class,
                                        new CompressionHandlerOption(false))
                                .build())
                .close();
        assertNull(disabledPerRequest.requests.get(0).header("Content-Encoding"));
    }

    @Test
    void leavesRequestsWithoutBodyAlone() throws IOException {
        final RecordingHandler recorder = new RecordingHandler();
        send(
                        new CompressionHandler(),
                        recorder,
                        new Request.Builder().url("https://graph.microsoft.com/v1.0/me").build())
                .close();
        assertNull(recorder.requests.get(0).header("Content-Encoding"));
        assertEquals(0, recorder.bodies.get(0).length);
    }

    @Test
    void leavesEmptyBodiesAlone() throws IOException {
        final RecordingHandler recorder = new RecordingHandler();
        send(
                        new CompressionHandler(),
                        recorder,
                        post(RequestBody.create(new byte[0], JSON)).build())
                .close();
        assertNull(recorder.requests.get(0).header("Content-Encoding"));
    }

    @Test
    void doesNotCompressAlreadyEncodedBodies() throws IOException {
        final RecordingHandler recorder = new RecordingHandler(415);
        try (Response response =
                send(
                        new CompressionHandler(),
                        recorder,
                        post(jsonBody()).header("Content-Encoding", "br").build())) {
            // the encoding was set by the caller, so a 415 is passed on without a retry
            assertEquals(415, response.code());
        }
        assertEquals(1, recorder.requests.size());
        assertEquals("br", recorder.requests.get(0).header("Content-Encoding"));
        assertEquals(PAYLOAD, new String(recorder.bodies.get(0), StandardCharsets.UTF_8));
    }

    @Test
    void doesNotCompressByteRanges() throws IOException {
        final RecordingHandler recorder = new RecordingHandler();
        send(
                        new CompressionHandler(),
                        recorder,
                        post(jsonBody()).header("Content-Range", "bytes 0-36/100").build())
                .close();
        assertNull(recorder.requests.get(0).header("Content-Encoding"));
        assertEquals(PAYLOAD, new String(recorder.bodies.get(0), StandardCharsets.UTF_8));
    }

    @Test
    void doesNotCompressOneShotBodies() throws IOException {
        final RequestBody oneShot =
                new RequestBody() {
                    @Override
                    public MediaType contentType() {
                        return JSON;
                    }

                    @Override
                    public boolean isOneShot() {
                        return true;
                    }

                    @Override
                    public void writeTo(BufferedSink sink) throws IOException {
                        sink.writeUtf8(PAYLOAD);
                    }
                };
        final RecordingHandler recorder = new RecordingHandler();
        send(new CompressionHandler(), recorder, post(oneShot).build()).close();
        assertNull(recorder.requests.get(0).header("Content-Encoding"));
        assertEquals(PAYLOAD, new String(recorder.bodies.get(0), StandardCharsets.UTF_8));
    }

    @Test
    void sendsTheUncompressedBodyOnceOnUnsupportedMediaType() throws IOException {
        final RecordingHandler recorder = new RecordingHandler(415, 415);
        try (Response response =
                send(
                        new CompressionHandler(),
                        recorder,
                        post(jsonBody()).header("Content-Length", "36").build())) {
            assertEquals(415, response.code());
        }
        assertEquals(2, recorder.requests.size());
        assertEquals("gzip", recorder.requests.get(0).header("Content-Encoding"));
        assertNull(recorder.requests.get(0).header("Content-Length"));
        assertEquals(PAYLOAD, gunzip(recorder.bodies.get(0)));

        final Request retry = recorder.requests.get(1);
        assertNull(retry.header("Content-Encoding"));
        assertEquals("36", retry.header("Content-Length"));
        assertEquals(JSON, retry.body().contentType());
        assertArrayEquals(PAYLOAD.getBytes(StandardCharsets.UTF_8), recorder.bodies.get(1));
    }

    @Test
    void returnsTheUncompressedResponseAfterTheRetry() throws IOException {
        final RecordingHandler recorder = new RecordingHandler(415, 201);
        try (Response response =
                send(new CompressionHandler(), recorder, post(jsonBody()).build())) {
            assertEquals(201, response.code());
        }
        assertEquals(2, recorder.requests.size());
    }

    @Test
    void doesNotRetryWhenTheRejectionComesFromAnotherUrl() throws IOException {
        // a later hop (a redirect, for example) answered 415, the original request is not replayed
        final RecordingHandler recorder =
                new RecordingHandler("https://graph.microsoft.com/v1.0/redirected", 415);
        try (Response response =
                send(new CompressionHandler(), recorder, post(jsonBody()).build())) {
            assertEquals(415, response.code());
        }
        assertEquals(1, recorder.requests.size());
    }

    @Test
    void keepsOtherStatusCodesAsTheyAre() throws IOException {
        for (final int code : Arrays.asList(400, 500)) {
            final RecordingHandler recorder = new RecordingHandler(code);
            try (Response response =
                    send(new CompressionHandler(), recorder, post(jsonBody()).build())) {
                assertEquals(code, response.code());
            }
            assertEquals(1, recorder.requests.size());
        }
    }
}
