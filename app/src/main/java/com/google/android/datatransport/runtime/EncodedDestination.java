package com.google.android.datatransport.runtime;

import com.google.android.datatransport.Encoding;

import java.util.Set;

/** Part of the no-op transport stub; see {@link TransportRuntime}. */
public interface EncodedDestination extends Destination {
    Set<Encoding> getSupportedEncodings();
}
