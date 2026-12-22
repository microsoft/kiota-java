package com.microsoft.kiota.http.middleware.options;

import com.microsoft.kiota.RequestOption;

import jakarta.annotation.Nonnull;

/**
 * The options to be passed to the compression middleware.
 */
public class CompressionHandlerOption implements RequestOption {
    private boolean enableCompression;

    /**
     * Create default instance of compression options, with compression enabled.
     */
    public CompressionHandlerOption() {
        this(true);
    }

    /**
     * Create an instance with the provided value
     * @param enableCompression Whether to compress request bodies
     */
    public CompressionHandlerOption(final boolean enableCompression) {
        this.enableCompression = enableCompression;
    }

    /**
     * Gets whether request bodies should be compressed
     * @return Whether request bodies should be compressed
     */
    public boolean getEnableCompression() {
        return enableCompression;
    }

    /**
     * Sets whether request bodies should be compressed
     * @param enableCompression Whether request bodies should be compressed
     */
    public void setEnableCompression(final boolean enableCompression) {
        this.enableCompression = enableCompression;
    }

    /** {@inheritDoc} */
    @SuppressWarnings("unchecked")
    @Override
    @Nonnull public <T extends RequestOption> Class<T> getType() {
        return (Class<T>) CompressionHandlerOption.class;
    }
}
