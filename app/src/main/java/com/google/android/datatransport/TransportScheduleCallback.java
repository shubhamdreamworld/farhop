package com.google.android.datatransport;

/** Part of the no-op transport stub; see {@link com.google.android.datatransport.runtime.TransportRuntime}. */
public interface TransportScheduleCallback {
    void onSchedule(Exception error);
}
