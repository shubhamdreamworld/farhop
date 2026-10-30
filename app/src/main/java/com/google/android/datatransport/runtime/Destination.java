package com.google.android.datatransport.runtime;

/** Part of the no-op transport stub; see {@link TransportRuntime}. */
public interface Destination {
    String getName();

    byte[] getExtras();
}
