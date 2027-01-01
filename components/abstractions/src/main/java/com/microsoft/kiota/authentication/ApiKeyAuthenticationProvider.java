package com.microsoft.kiota.authentication;

import com.microsoft.kiota.RequestInformation;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;

import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;

import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;

/** This authentication provider adds an API key to the request as a query parameter or header. */
public class ApiKeyAuthenticationProvider implements AuthenticationProvider {
    private final ApiKeyLocation location;
    @Nonnull private final String paramName;
    @Nonnull private final String apiKey;
    private final AllowedHostsValidator validator;

    /**
     * Creates a new instance of ApiKeyAuthenticationProvider.
     * @param apiKey The API key to use.
     * @param paramName The name of the query parameter or header to use.
     * @param location The location of the API key.
     * @param validHosts The list of allowed hosts for which to add the API key.
     */
    public ApiKeyAuthenticationProvider(
            @Nonnull final String apiKey,
            @Nonnull final String paramName,
            @Nonnull final ApiKeyLocation location,
            @Nonnull final String... validHosts) {
        Objects.requireNonNull(apiKey);
        Objects.requireNonNull(paramName);
        Objects.requireNonNull(location);
        if (apiKey.isEmpty()) {
            throw new IllegalArgumentException("apiKey cannot be empty");
        }
        if (paramName.isEmpty()) {
            throw new IllegalArgumentException("paramName cannot be empty");
        }
        this.apiKey = apiKey;
        this.paramName = paramName;
        this.location = location;
        this.validator = new AllowedHostsValidator(validHosts);
    }

    private static final String parentSpanKey = "parent-span";

    /** {@inheritDoc} */
    @Override
    public void authenticateRequest(
            @Nonnull final RequestInformation request,
            @Nullable final Map<String, Object> additionalAuthenticationContext) {
        Objects.requireNonNull(request);
        Span span;
        if (additionalAuthenticationContext != null
                && additionalAuthenticationContext.containsKey(parentSpanKey)
                && additionalAuthenticationContext.get(parentSpanKey) instanceof Span) {
            final Span parentSpan = (Span) additionalAuthenticationContext.get(parentSpanKey);
            span =
                    GlobalOpenTelemetry.getTracer("com.microsoft.kiota")
                            .spanBuilder("authenticateRequest")
                            .setParent(Context.current().with(parentSpan))
                            .startSpan();
        } else {
            span =
                    GlobalOpenTelemetry.getTracer("com.microsoft.kiota")
                            .spanBuilder("authenticateRequest")
                            .startSpan();
        }
        try (final Scope scope = span.makeCurrent()) {
            final URI uri = request.getUri();
            if (uri == null || !validator.isUrlHostValid(uri)) {
                span.setAttribute("com.microsoft.kiota.authentication.is_url_valid", false);
                return;
            }
            if (!uri.getScheme().equalsIgnoreCase("https")) {
                span.setAttribute("com.microsoft.kiota.authentication.is_url_valid", false);
                throw new IllegalArgumentException("Only https is supported");
            }
            span.setAttribute("com.microsoft.kiota.authentication.is_url_valid", true);

            switch (location) {
                case HEADER:
                    request.headers.add(paramName, apiKey);
                    break;
                case QUERY_PARAMETER:
                    request.setUri(appendQueryParameter(uri, paramName, apiKey));
                    break;
                default:
                    throw new IllegalArgumentException("Unsupported key location");
            }
        } catch (URISyntaxException e) {
            span.recordException(e);
            throw new RuntimeException("Malformed URI", e);
        } catch (IllegalArgumentException e) {
            span.recordException(e);
            throw e;
        } finally {
            span.end();
        }
    }

    private static URI appendQueryParameter(
            @Nonnull final URI uri, @Nonnull final String name, @Nonnull final String value)
            throws URISyntaxException {
        final String queryParam = encodeQueryComponent(name) + "=" + encodeQueryComponent(value);
        final String rawQuery = uri.getRawQuery();
        final String newQuery =
                (rawQuery == null || rawQuery.isEmpty()) ? queryParam : rawQuery + "&" + queryParam;
        final StringBuilder uriBuilder = new StringBuilder();
        uriBuilder.append(uri.getScheme()).append("://");
        if (uri.getRawAuthority() != null) {
            uriBuilder.append(uri.getRawAuthority());
        }
        if (uri.getRawPath() != null) {
            uriBuilder.append(uri.getRawPath());
        }
        uriBuilder.append('?').append(newQuery);
        if (uri.getRawFragment() != null) {
            uriBuilder.append('#').append(uri.getRawFragment());
        }
        return new URI(uriBuilder.toString());
    }

    private static String encodeQueryComponent(@Nonnull final String component) {
        try {
            return URLEncoder.encode(component, StandardCharsets.UTF_8.name()).replace("+", "%20");
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException("UTF-8 encoding is not supported", e);
        }
    }
}
