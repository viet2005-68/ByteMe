package org.example.common;

public class CheckoutBusyException extends RuntimeException {
    public CheckoutBusyException() { super("CHECKOUT_BUSY", null, false, false); }
}
