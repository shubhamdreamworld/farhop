package com.google.android.datatransport;

/** Part of the no-op transport stub; see {@link com.google.android.datatransport.runtime.TransportRuntime}. */
public final class Encoding {
    private final String name;

    private Encoding(String name) {
        this.name = name;
    }

    public static Encoding of(String name) {
        if (name == null) throw new NullPointerException("name is null");
        return new Encoding(name);
    }

    public String getName() {
        return name;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Encoding && name.equals(((Encoding) o).name);
    }

    @Override
    public int hashCode() {
        return name.hashCode();
    }

    @Override
    public String toString() {
        return "Encoding{name=\"" + name + "\"}";
    }
}
