package io.typstjava;

import java.beans.BeanInfo;
import java.beans.IntrospectionException;
import java.beans.Introspector;
import java.beans.PropertyDescriptor;
import java.io.*;
import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Binary typed values. Keep the tags in sync with native/core/src/inputs.rs. */
final class InputEncoder {
    private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
    private final DataOutputStream out = new DataOutputStream(buffer);
    private final Set<Object> stack = Collections.newSetFromMap(new IdentityHashMap<>());

    static byte[] encode(Map<String,Object> inputs) {
        if (inputs.isEmpty()) return new byte[0];
        InputEncoder encoder = new InputEncoder();
        try {
            encoder.write(inputs, 0);
            return encoder.buffer.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void string(String s) throws IOException {
        byte[] bytes = s.getBytes(UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    private void write(Object value, int depth) throws IOException {
        if (depth > 64) throw new IllegalArgumentException("Input nesting exceeds 64");
        if (value == null) {
            out.writeByte(0);
        } else if (value instanceof Boolean) {
            out.writeByte((Boolean) value ? 2 : 1);
        } else if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long) {
            out.writeByte(3);
            out.writeLong(((Number)value).longValue());
        } else if (value instanceof Double || value instanceof Float) {
            double n = ((Number)value).doubleValue();
            if (!Double.isFinite(n)) throw new IllegalArgumentException("Input must be finite");
            out.writeByte(4);
            out.writeDouble(n);
        } else if (value instanceof CharSequence || value instanceof Character || value instanceof Enum<?>) {
            out.writeByte(5);
            string(value.toString());
        } else if (value instanceof BigDecimal || value instanceof BigInteger) {
            BigDecimal n = new BigDecimal(value.toString()).stripTrailingZeros();
            if (n.scale() < -28 || n.scale() > 28 || n.precision() > 29)
                throw new IllegalArgumentException("Decimal outside Typst range");
            out.writeByte(6);
            string(n.toPlainString());
        } else if (value instanceof LocalDate || value instanceof LocalDateTime) {
            LocalDateTime time = value instanceof LocalDateTime ? (LocalDateTime)value : null;
            LocalDate date = time == null ? (LocalDate)value : time.toLocalDate();
            out.writeByte(time == null ? 7 : 8);
            out.writeInt(date.getYear());
            out.writeByte(date.getMonthValue());
            out.writeByte(date.getDayOfMonth());
            if (time != null) {
                out.writeByte(time.getHour());
                out.writeByte(time.getMinute());
                out.writeByte(time.getSecond());
            }
        } else {
            if (!stack.add(value)) throw new IllegalArgumentException("Cyclic input");
            if (value.getClass().isArray()) {
                out.writeByte(9);
                out.writeInt(Array.getLength(value));
                for (int i = 0; i < Array.getLength(value); i++) write(Array.get(value,i), depth+1);
            } else if (value instanceof Collection<?>) {
                Collection<?> items = (Collection<?>) value;
                out.writeByte(9);
                out.writeInt(items.size());
                for (Object item : items) write(item, depth+1);
            } else {
                Map<?,?> map = value instanceof Map<?,?> ? (Map<?,?>)value : properties(value);
                out.writeByte(10);
                out.writeInt(map.size());
                for (Map.Entry<?,?> item : map.entrySet()) {
                    if (!(item.getKey() instanceof String)) throw new IllegalArgumentException("Expected string keys");
                    string((String)item.getKey());
                    write(item.getValue(), depth+1);
                }
            }
            stack.remove(value);
        }
    }

    private static Map<String,Object> properties(Object value) {
        Class<?> type = value.getClass();
        Map<String,Object> result = new LinkedHashMap<>();
        if (!type.getName().startsWith("java.")) {
            try {
                // Keep the class loadable on Java 8, where RecordComponent does not exist.
                if (type.getSuperclass() != null && "java.lang.Record".equals(type.getSuperclass().getName())) {
                    Object[] components = (Object[]) Class.class.getMethod("getRecordComponents").invoke(type);
                    for (Object component : components) {
                        Method getter = (Method) component.getClass().getMethod("getAccessor").invoke(component);
                        result.put(getter.getName(), getter.invoke(value));
                    }
                    return result;
                }
                BeanInfo info = Introspector.getBeanInfo(type, Object.class);
                for (PropertyDescriptor p : info.getPropertyDescriptors()) {
                    Method read = p.getReadMethod();
                    if (read != null) result.put(p.getName(), read.invoke(value));
                }
            } catch (IntrospectionException | ReflectiveOperationException e) {
                throw new IllegalArgumentException("Cannot read " + type.getName(), e);
            }
        }
        if (result.isEmpty()) throw new IllegalArgumentException("Unsupported input type " + type.getName());
        return result;
    }
}
