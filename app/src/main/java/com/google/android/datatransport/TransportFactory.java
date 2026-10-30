package com.google.android.datatransport;

/** Part of the no-op transport stub; see {@link com.google.android.datatransport.runtime.TransportRuntime}. */
public interface TransportFactory {
    <T> Transport<T> getTransport(String name, Class<T> payloadType, Transformer<T, byte[]> payloadTransformer);

    <T> Transport<T> getTransport(String name, Class<T> payloadType, Encoding payloadEncoding, Transformer<T, byte[]> payloadTransformer);
}
