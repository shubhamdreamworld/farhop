package com.google.android.datatransport;

/** Part of the no-op transport stub; see {@link com.google.android.datatransport.runtime.TransportRuntime}. */
public interface Transport<T> {
    void send(Event<T> event);

    void schedule(Event<T> event, TransportScheduleCallback callback);
}
