package com.google.android.datatransport.cct;

import com.google.android.datatransport.Encoding;
import com.google.android.datatransport.runtime.EncodedDestination;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * No-op stand-in for {@code com.google.android.datatransport:transport-backend-cct}'s destination
 * (Google's "Clearcut" log endpoint). The real class carries the endpoint URL and an API key;
 * this one carries no address at all, and nothing in the stub ever reads it. See
 * {@link com.google.android.datatransport.runtime.TransportRuntime}.
 */
public final class CCTDestination implements EncodedDestination {
    public static final CCTDestination INSTANCE = new CCTDestination();
    public static final CCTDestination LEGACY_INSTANCE = INSTANCE;

    private static final Set<Encoding> ENCODINGS;

    static {
        Set<Encoding> s = new HashSet<>(2);
        s.add(Encoding.of("proto"));
        s.add(Encoding.of("json"));
        ENCODINGS = Collections.unmodifiableSet(s);
    }

    private CCTDestination() {}

    @Override
    public String getName() {
        return "cct";
    }

    @Override
    public byte[] getExtras() {
        return null;
    }

    @Override
    public Set<Encoding> getSupportedEncodings() {
        return ENCODINGS;
    }
}
