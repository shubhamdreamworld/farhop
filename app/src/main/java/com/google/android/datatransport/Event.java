package com.google.android.datatransport;

/** Part of the no-op transport stub; see {@link com.google.android.datatransport.runtime.TransportRuntime}. */
public abstract class Event<T> {
    public abstract Integer getCode();

    public abstract T getPayload();

    public abstract Priority getPriority();

    public static <T> Event<T> ofData(int code, T payload) {
        return new Simple<>(code, payload, Priority.DEFAULT);
    }

    public static <T> Event<T> ofData(T payload) {
        return new Simple<>(null, payload, Priority.DEFAULT);
    }

    public static <T> Event<T> ofTelemetry(int code, T payload) {
        return new Simple<>(code, payload, Priority.VERY_LOW);
    }

    public static <T> Event<T> ofTelemetry(T payload) {
        return new Simple<>(null, payload, Priority.VERY_LOW);
    }

    public static <T> Event<T> ofUrgent(int code, T payload) {
        return new Simple<>(code, payload, Priority.HIGHEST);
    }

    public static <T> Event<T> ofUrgent(T payload) {
        return new Simple<>(null, payload, Priority.HIGHEST);
    }

    private static final class Simple<T> extends Event<T> {
        private final Integer code;
        private final T payload;
        private final Priority priority;

        Simple(Integer code, T payload, Priority priority) {
            this.code = code;
            this.payload = payload;
            this.priority = priority;
        }

        @Override
        public Integer getCode() {
            return code;
        }

        @Override
        public T getPayload() {
            return payload;
        }

        @Override
        public Priority getPriority() {
            return priority;
        }
    }
}
