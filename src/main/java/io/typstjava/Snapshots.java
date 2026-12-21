package io.typstjava;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class Snapshots {
    private Snapshots() {}
    static <T> List<T> copy(List<T> values) {
        return Collections.unmodifiableList(new ArrayList<>(values));
    }
}
