package io.typstjava;

/** PNG density defaults to 144 dots per inch. */
public final class PngOptions {
    static final PngOptions DEFAULT = builder().build();
    private final int dpi;
    private PngOptions(int dpi) { this.dpi = dpi; }
    public int dpi() { return dpi; }
    public static Builder builder() { return new Builder(); }
    public static final class Builder {
        private int dpi = 144;
        private Builder() {}
        public Builder dpi(int value) {
            if (value < 1) throw new IllegalArgumentException("DPI must be positive");
            dpi = value;
            return this;
        }
        public PngOptions build() { return new PngOptions(dpi); }
    }
}
