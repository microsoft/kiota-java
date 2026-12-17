package com.microsoft.kiota.http.middleware;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.microsoft.kiota.RequestOption;
import com.microsoft.kiota.http.KiotaClientFactory;
import com.microsoft.kiota.http.ObservabilityOptions;
import com.microsoft.kiota.http.middleware.options.SunsetHandlerOption;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Scope;

import okhttp3.Interceptor;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;

import java.io.IOException;

class SunsetHandlerTest {
    private static final String EVENT = "com.microsoft.kiota.sunset_header_received";
    private static final String DATE = "Sat, 31 Dec 2022 23:59:59 GMT";
    private final SpanBuilder builder = mock(SpanBuilder.class);
    private final Span span = mock(Span.class);
    private final Scope scope = mock(Scope.class);
    private MockedStatic<GlobalOpenTelemetry> telemetry;

    @BeforeEach
    void setUp() {
        telemetry = mockStatic(GlobalOpenTelemetry.class);
        Tracer tracer = mock(Tracer.class);
        telemetry.when(() -> GlobalOpenTelemetry.getTracer(anyString())).thenReturn(tracer);
        when(tracer.spanBuilder(anyString())).thenReturn(mock(SpanBuilder.class));
        when(tracer.spanBuilder("SunsetHandler_intercept")).thenReturn(builder);
        when(builder.startSpan()).thenReturn(span);
        when(span.makeCurrent()).thenReturn(scope);
    }

    @AfterEach
    void tearDown() {
        telemetry.close();
    }

    @Test
    void observesEachRedirectHopButNotResponsesConsumedByRetry() throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            Span target = mock(Span.class);
            when(builder.startSpan()).thenReturn(span, target);
            server.enqueue(
                    new MockResponse()
                            .setResponseCode(302)
                            .setHeader("Location", "/target")
                            .setHeader("Sunset", DATE));
            server.enqueue(
                    new MockResponse()
                            .setResponseCode(429)
                            .setHeader("Retry-After", "0")
                            .setHeader("Sunset", "Fri, 01 Jan 2027 00:00:00 GMT"));
            server.enqueue(
                    new MockResponse()
                            .setHeader("Sunset", DATE)
                            .setHeader("Link", "<https://example.org/migration>; rel=\"sunset\"")
                            .setBody("ok"));
            Request request =
                    new Request.Builder()
                            .url(server.url("/initial"))
                            .tag(ObservabilityOptions.class, new ObservabilityOptions())
                            .build();

            try (Response response =
                    KiotaClientFactory.create().build().newCall(request).execute()) {
                assertEquals("ok", response.body().string());
            }
            assertEquals(3, server.getRequestCount());
            verify(builder, times(2)).startSpan();
            verify(span).addEvent(EVENT, Attributes.builder().put("sunset_date", DATE).build());
            verify(target)
                    .addEvent(
                            EVENT,
                            Attributes.builder()
                                    .put("sunset_date", DATE)
                                    .put("sunset_link", "https://example.org/migration")
                                    .build());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void requestOverrideDoesNotChangeClientDefault(boolean enabled) throws IOException {
        SunsetHandlerOption defaults = new SunsetHandlerOption();
        defaults.setEnabled(enabled);
        SunsetHandlerOption override = new SunsetHandlerOption();
        override.setEnabled(!enabled);
        OkHttpClient client = KiotaClientFactory.create(new RequestOption[] {defaults}).build();
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setHeader("Sunset", DATE));
            server.enqueue(new MockResponse().setHeader("Sunset", DATE));
            Request request =
                    new Request.Builder()
                            .url(server.url("/"))
                            .tag(ObservabilityOptions.class, new ObservabilityOptions())
                            .build();
            Request custom = request.newBuilder().tag(override.getType(), override).build();
            try (Response response = client.newCall(custom).execute()) {
                assertEquals(200, response.code());
                verify(builder, times(enabled ? 0 : 1)).startSpan();
            }
            try (Response response = client.newCall(request).execute()) {
                assertEquals(200, response.code());
                verify(builder).startSpan();
                verify(span).addEvent(EVENT, Attributes.builder().put("sunset_date", DATE).build());
            }
        }
    }

    private Request request() {
        ObservabilityOptions options = new ObservabilityOptions();
        options.setIncludeEUIIAttributes(true);
        return new Request.Builder()
                .url("https://example.org/users?private=value")
                .tag(ObservabilityOptions.class, options)
                .build();
    }

    private Response.Builder response() {
        return new Response.Builder()
                .request(request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK");
    }

    private void intercept(Response response) throws IOException {
        Interceptor.Chain chain = mock(Interceptor.Chain.class);
        when(chain.request()).thenReturn(response.request());
        when(chain.proceed(any(Request.class))).thenReturn(response);
        assertSame(response, new SunsetHandler().intercept(chain));
        verify(chain).proceed(argThat(request -> request.tag(Span.class) == span));
    }

    @Test
    void reportsOnlyTheDateAndSunsetLinkEvenWhenUrlTracingIsEnabled() throws IOException {
        intercept(
                response()
                        .header("sunset", DATE)
                        .addHeader("Link", "</next>; rel=next")
                        .addHeader(
                                "link",
                                "</other>; title=\"a, b; rel=sunset\", "
                                        + "</retire,a>; title=\"info\"; REL=\"next Sunset\"")
                        .addHeader("Link", "</last>; rel=last")
                        .build());

        verify(span).makeCurrent();
        verify(span).setAttribute("com.microsoft.kiota.handler.sunset.enable", true);
        verify(span)
                .addEvent(
                        EVENT,
                        Attributes.builder()
                                .put("sunset_date", DATE)
                                .put("sunset_link", "/retire,a")
                                .build());
        verify(scope).close();
        verify(span).end();
        verifyNoMoreInteractions(span);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "</retire>; rel=sunset",
                "</retire>; flag; rel = sunset",
                "</retire>; title=\"a \\\"quote\\\", b\"; rel=sunset"
            })
    void acceptsAnUnquotedSunsetRelation(String link) throws IOException {
        intercept(response().header("Sunset", DATE).header("Link", link).build());
        verify(span)
                .addEvent(
                        EVENT,
                        Attributes.builder()
                                .put("sunset_date", DATE)
                                .put("sunset_link", "/retire")
                                .build());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "missing target; rel=sunset",
                "</other>; rel=sunset-extra",
                "</other>; rel=next; rel=sunset",
                "</other>; title=\"a, b; rel=sunset\"",
                "</other>; title=\"unterminated; rel=sunset",
                "</other>; rel=\"sunset\"extra",
                "</other>; rel"
            })
    void ignoresUnrelatedOrMalformedLinks(String link) throws IOException {
        intercept(response().header("Sunset", DATE).header("Link", link).build());
        verify(span).addEvent(EVENT, Attributes.builder().put("sunset_date", DATE).build());
    }

    @Test
    void linkAloneDoesNotTriggerAnEvent() throws IOException {
        intercept(response().header("Link", "</retire>; rel=sunset").build());
        verify(span, never()).addEvent(anyString(), any(Attributes.class));
        verify(span).end();
    }

    @Test
    void passesThroughUnchangedWithoutObservability() throws IOException {
        Request request = new Request.Builder().url("https://example.org").build();
        Response response = response().request(request).header("Sunset", DATE).build();
        Interceptor.Chain chain = mock(Interceptor.Chain.class);
        when(chain.request()).thenReturn(request);
        when(chain.proceed(request)).thenReturn(response);
        assertSame(response, new SunsetHandler().intercept(chain));
        verifyNoInteractions(builder);
    }

    @Test
    void closesTheScopeAndEndsTheSpanOnFailure() throws IOException {
        Interceptor.Chain chain = mock(Interceptor.Chain.class);
        when(chain.request()).thenReturn(request());
        IOException failure = new IOException("request failed");
        when(chain.proceed(any(Request.class))).thenThrow(failure);
        assertSame(
                failure,
                assertThrows(IOException.class, () -> new SunsetHandler().intercept(chain)));
        verify(scope).close();
        verify(span).end();
    }
}
