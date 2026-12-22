package com.microsoft.kiota.http.middleware;

import com.microsoft.kiota.http.middleware.options.SunsetHandlerOption;

import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Scope;

import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;

import okhttp3.Interceptor;
import okhttp3.Request;
import okhttp3.Response;

import java.io.IOException;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reports HTTP Sunset headers (RFC 8594) on the current request's trace. */
public final class SunsetHandler implements Interceptor {
    private final boolean enabledByDefault;

    /** Creates a handler that reports Sunset headers by default. */
    public SunsetHandler() {
        this(new SunsetHandlerOption());
    }

    /**
     * Creates a handler with a client default that individual requests can override.
     * @param options the default Sunset options
     */
    public SunsetHandler(@Nonnull final SunsetHandlerOption options) {
        enabledByDefault = Objects.requireNonNull(options).getEnabled();
    }

    /** {@inheritDoc} */
    @Override
    @SuppressWarnings("UnknownNullness")
    @Nonnull public Response intercept(final Chain chain) throws IOException {
        Objects.requireNonNull(chain, "parameter chain cannot be null");
        final Request request = chain.request();
        final SunsetHandlerOption option = request.tag(SunsetHandlerOption.class);
        final boolean enabled = option == null ? enabledByDefault : option.getEnabled();
        if (!enabled) {
            return chain.proceed(request);
        }

        final Span span = ObservabilityHelper.getSpanForRequest(request, "SunsetHandler_intercept");
        if (span == null) {
            return chain.proceed(request);
        }

        try (Scope ignored = span.makeCurrent()) {
            span.setAttribute("com.microsoft.kiota.handler.sunset.enable", true);
            final Response response =
                    chain.proceed(request.newBuilder().tag(Span.class, span).build());
            final String date = response.header("Sunset");
            if (date != null) {
                final AttributesBuilder attributes = Attributes.builder().put("sunset_date", date);
                final String link = getSunsetLink(response);
                if (link != null) {
                    attributes.put("sunset_link", link);
                }
                span.addEvent("com.microsoft.kiota.sunset_header_received", attributes.build());
            }
            return response;
        } finally {
            span.end();
        }
    }

    // RFC 8288 allows commas inside both the target and quoted parameter values.
    // Match consecutive parts (\G) so a malformed title cannot be read as a relation.
    private static final String PARAMETER_VALUE =
            "(?:\"(?<quoted>(?:[^\"\\\\]++|\\\\.)*+)\"|(?<token>[^\\s;,\"]+))";
    private static final Pattern LINK_PART =
            Pattern.compile(
                    "\\G(?:(?:^|,)\\s*<(?<target>[^<>\\s]+)>"
                            + "|;\\s*(?<name>[^\\s=;,]+)(?:\\s*=\\s*"
                            + PARAMETER_VALUE
                            + ")?)"
                            + "\\s*(?=[,;]|$)");

    @Nullable private static String getSunsetLink(@Nonnull final Response response) {
        for (final String header : response.headers("Link")) {
            final Matcher part = LINK_PART.matcher(header);
            String target = null;
            while (part.find()) {
                if (part.group("target") != null) {
                    target = part.group("target");
                } else if (target != null && "rel".equalsIgnoreCase(part.group("name"))) {
                    final String quoted = part.group("quoted");
                    final String relations = quoted == null ? part.group("token") : quoted;
                    if (relations == null) {
                        break;
                    }
                    for (final String relation : relations.split("\\s+")) {
                        if ("sunset".equalsIgnoreCase(relation)) {
                            return target;
                        }
                    }
                    // Only the first rel parameter on a link is significant.
                    target = null;
                }
            }
        }
        return null;
    }
}
