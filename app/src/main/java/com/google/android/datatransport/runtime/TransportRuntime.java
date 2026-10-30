package com.google.android.datatransport.runtime;

import android.content.Context;

import com.google.android.datatransport.Encoding;
import com.google.android.datatransport.Event;
import com.google.android.datatransport.Transformer;
import com.google.android.datatransport.Transport;
import com.google.android.datatransport.TransportFactory;
import com.google.android.datatransport.TransportScheduleCallback;

/**
 * No-op stand-in for Google's "Firelog" event transport
 * ({@code com.google.android.datatransport:transport-runtime}).
 *
 * <p>ML Kit (the Gemini Nano client, {@code com.google.mlkit:common}) logs its own usage to Google
 * through this transport. The real library is excluded from the build ({@code configurations.all
 * { exclude(group = "com.google.android.datatransport") }}); this package provides exactly the
 * classes ML Kit's bytecode resolves at start-up and when it logs, and every one of them does
 * nothing. There is no network code anywhere in this package: nothing is queued, scheduled,
 * stored or sent. {@code TransportStubTest} checks that.
 *
 * <p>What ML Kit calls, from its decompiled logger (18.11.0 / genai-prompt 1.0.0-beta4):
 * {@code TransportRuntime.initialize(context)}, {@code getInstance().newFactory(CCTDestination.INSTANCE)},
 * {@code CCTDestination.INSTANCE.getSupportedEncodings().contains(Encoding.of("json"))},
 * {@code factory.getTransport("FIREBASE_ML_SDK", byte[].class, Encoding.of("json"|"proto"), transformer)}
 * and {@code transport.send(Event.ofTelemetry(bytes))}.
 */
public class TransportRuntime {
    private static final TransportRuntime INSTANCE = new TransportRuntime();
    private static final NoOpFactory FACTORY = new NoOpFactory();

    private TransportRuntime() {}

    /** The real one builds a Dagger graph with a SQLite event store and a JobScheduler uploader. This one does nothing. */
    public static void initialize(Context applicationContext) {}

    public static TransportRuntime getInstance() {
        return INSTANCE;
    }

    public TransportFactory newFactory(String backendName) {
        return FACTORY;
    }

    public TransportFactory newFactory(Destination destination) {
        return FACTORY;
    }

    /** Hands out transports that drop every event. */
    static final class NoOpFactory implements TransportFactory {
        @Override
        public <T> Transport<T> getTransport(String name, Class<T> payloadType, Transformer<T, byte[]> payloadTransformer) {
            return new NoOpTransport<>();
        }

        @Override
        public <T> Transport<T> getTransport(String name, Class<T> payloadType, Encoding payloadEncoding, Transformer<T, byte[]> payloadTransformer) {
            return new NoOpTransport<>();
        }
    }

    /** Drops the event. {@link #schedule} reports success so a caller waiting on the callback never hangs. */
    static final class NoOpTransport<T> implements Transport<T> {
        @Override
        public void send(Event<T> event) {}

        @Override
        public void schedule(Event<T> event, TransportScheduleCallback callback) {
            if (callback != null) callback.onSchedule(null);
        }
    }
}
