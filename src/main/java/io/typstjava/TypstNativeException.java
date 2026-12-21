package io.typstjava;

/** Internal failure of the native compiler or its protocol. */
public final class TypstNativeException extends RuntimeException {
    TypstNativeException(String message, Throwable cause) { super(message, cause); }
}
