package io.typstjava;

import com.fasterxml.jackson.databind.ObjectMapper;

/** Use the application's configured Jackson serializers and naming strategy. */
public final class JacksonInputs {
    private JacksonInputs() {}
    public static Object convert(ObjectMapper mapper, Object data) {
        return mapper.convertValue(data, Object.class);
    }
}
