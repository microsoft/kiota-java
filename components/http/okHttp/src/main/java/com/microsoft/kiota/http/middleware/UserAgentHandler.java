package com.microsoft.kiota.http.middleware;

import com.microsoft.kiota.http.middleware.options.UserAgentHandlerOption;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Scope;

import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;

import okhttp3.Interceptor;
import okhttp3.Request;
import okhttp3.Response;

import java.io.IOException;
import java.util.Arrays;
import java.util.Objects;

/** Adds the current library version as a product to the user agent header */
public class UserAgentHandler implements Interceptor {
    @Nonnull private final UserAgentHandlerOption _userAgentOption;

    /**
     * Creates a new instance of the user agent handler with the default options
     */
    public UserAgentHandler() {
        this(null);
    }

    /**
     * Creates a new instance of the user agent handler with the provided options
     * @param userAgentHandlerOption the options to use
     */
    public UserAgentHandler(@Nullable UserAgentHandlerOption userAgentHandlerOption) {
        if (userAgentHandlerOption == null) {
            _userAgentOption = new UserAgentHandlerOption();
        } else {
            _userAgentOption = userAgentHandlerOption;
        }
    }

    private static final String USER_AGENT_HEADER_NAME = "User-Agent";

    /** {@inheritDoc} */
    @Override
    @SuppressWarnings("UnknownNullness")
    public Response intercept(final Chain chain) throws IOException {
        Objects.requireNonNull(chain, "parameter chain cannot be null");
        final Request request = chain.request();

        UserAgentHandlerOption userAgentHandlerOption = request.tag(UserAgentHandlerOption.class);
        if (userAgentHandlerOption == null) {
            userAgentHandlerOption = this._userAgentOption;
        }

        if (!userAgentHandlerOption.getEnabled()) return chain.proceed(request);

        final Span span =
                ObservabilityHelper.getSpanForRequest(request, "UserAgentHandler_Intercept");
        Scope scope = null;
        if (span != null) {
            scope = span.makeCurrent();
            span.setAttribute("com.microsoft.kiota.handler.useragent.enable", true);
        }
        final Request.Builder builder = request.newBuilder();
        try {
            final String productName = userAgentHandlerOption.getProductName();
            final String productVersion = userAgentHandlerOption.getProductVersion();
            final String valueToAppend;
            if (!productName.isEmpty() && !productVersion.isEmpty()) {
                valueToAppend = productName + "/" + productVersion;
            } else if (!productName.isEmpty()) {
                valueToAppend = productName;
            } else {
                valueToAppend = "";
            }
            if (!valueToAppend.isEmpty()) {
                String currentValue = request.headers().get(USER_AGENT_HEADER_NAME);
                if (currentValue == null || currentValue.isEmpty()) {
                    builder.header(USER_AGENT_HEADER_NAME, valueToAppend);
                } else if (!Arrays.asList(currentValue.split("\\s+")).contains(valueToAppend)) {
                    builder.header(USER_AGENT_HEADER_NAME, currentValue + " " + valueToAppend);
                }
            }
            if (span != null) {
                builder.tag(Span.class, span);
            }
            return chain.proceed(builder.build());
        } finally {
            if (scope != null) {
                scope.close();
            }
            if (span != null) {
                span.end();
            }
        }
    }
}
