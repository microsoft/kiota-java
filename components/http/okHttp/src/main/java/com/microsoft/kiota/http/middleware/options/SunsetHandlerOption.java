package com.microsoft.kiota.http.middleware.options;

import com.microsoft.kiota.RequestOption;

import jakarta.annotation.Nonnull;

/**
 * Controls Sunset telemetry for a client or an individual request.
 * An option on a request overrides the default configured when the client was created.
 */
public class SunsetHandlerOption implements RequestOption {
    private boolean enabled = true;

    /** Creates an option with Sunset telemetry enabled. */
    public SunsetHandlerOption() {}

    /**
     * Gets whether to report Sunset headers.
     * @return true if Sunset telemetry is enabled
     */
    public boolean getEnabled() {
        return enabled;
    }

    /**
     * Sets whether to report Sunset headers.
     * @param value true to enable Sunset telemetry
     */
    public void setEnabled(final boolean value) {
        enabled = value;
    }

    /** {@inheritDoc} */
    @SuppressWarnings("unchecked")
    @Override
    @Nonnull public <T extends RequestOption> Class<T> getType() {
        return (Class<T>) SunsetHandlerOption.class;
    }
}
