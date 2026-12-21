package io.typstjava;

import java.time.Instant;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Immutable PDF settings. Ranges are one-based and include both ends. */
public final class PdfOptions {
    static final PdfOptions DEFAULT = builder().build();
    final int first, last;
    final byte[][] options;

    private PdfOptions(Builder b) {
        first = b.first;
        last = b.last;
        boolean tagged = b.tagged != null ? b.tagged : first == 0;
        if (first > 0 && tagged) throw new IllegalArgumentException("Tagged PDF cannot export a page range");
        StringJoiner standards = new StringJoiner(",");
        for (PdfStandard s : b.standards) standards.add(s.name());
        options = new byte[][]{standards.toString().getBytes(UTF_8), b.id.getBytes(UTF_8),
                b.creator.getBytes(UTF_8), b.timestamp.getBytes(UTF_8),
                Boolean.toString(tagged).getBytes(UTF_8), Boolean.toString(b.pretty).getBytes(UTF_8)};
    }
    public static Builder builder() { return new Builder(); }
    public static final class Builder {
        private final Set<PdfStandard> standards = EnumSet.noneOf(PdfStandard.class);
        private int first, last;
        private Boolean tagged;
        private boolean pretty;
        private String creator = "", id = "", timestamp = "";
        private Builder() {}
        public Builder pages(int first, int last) {
            if (first < 1 || last < first) throw new IllegalArgumentException("Invalid page range");
            this.first = first;
            this.last = last;
            return this;
        }
        public Builder standard(PdfStandard value) { standards.add(value); return this; }
        public Builder tagged(boolean value) { tagged = value; return this; }
        public Builder pretty(boolean value) { pretty = value; return this; }
        public Builder creator(String value) { creator = value; return this; }
        public Builder identifier(String value) { id = value; return this; }
        public Builder creationTime(Instant value) { timestamp = Long.toString(value.getEpochSecond()); return this; }
        public PdfOptions build() { return new PdfOptions(this); }
    }
}
