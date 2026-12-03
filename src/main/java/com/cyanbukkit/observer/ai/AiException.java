package com.cyanbukkit.observer.ai;

/** Only fixed, safe messages cross the transport boundary. Never attach vendor exception causes. */
public final class AiException extends RuntimeException {
    public AiException(String safeMessage) { super(safeMessage); }
}
