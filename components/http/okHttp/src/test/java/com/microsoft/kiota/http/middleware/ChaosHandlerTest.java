package com.microsoft.kiota.http.middleware;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import okhttp3.Interceptor;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;

import org.junit.jupiter.api.Test;

import java.io.IOException;

class ChaosHandlerTest {

    @Test
    void throwsWhenChainIsNull() {
        final ChaosHandler handler = new ChaosHandler();
        final Interceptor.Chain nullChain =
                System.nanoTime() < 0 ? mock(Interceptor.Chain.class) : null;
        assertThrows(NullPointerException.class, () -> handler.intercept(nullChain));
    }

    @Test
    void doesNotThrowWhenObservabilityOptionsAreAbsent() throws IOException {
        final ChaosHandler handler = new ChaosHandler();
        final Interceptor.Chain mockChain = mock(Interceptor.Chain.class);
        final Request request = new Request.Builder().url("http://localhost/test").build();
        when(mockChain.request()).thenReturn(request);
        when(mockChain.proceed(any(Request.class)))
                .thenAnswer(
                        invocation ->
                                new Response.Builder()
                                        .request(invocation.getArgument(0))
                                        .protocol(Protocol.HTTP_1_1)
                                        .code(200)
                                        .message("OK")
                                        .build());

        boolean saw429 = false;
        for (int i = 0; i < 60 && !saw429; i++) {
            final Response response = handler.intercept(mockChain);
            assertNotNull(response);
            if (response.code() == ChaosHandler.MSClientErrorCodeTooManyRequests) {
                saw429 = true;
            }
            if (response.body() != null) {
                response.close();
            }
        }
        assertTrue(saw429, "Expected at least one 429 response from ChaosHandler");
    }
}
