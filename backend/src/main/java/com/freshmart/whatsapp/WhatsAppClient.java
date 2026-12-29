package com.freshmart.whatsapp;

/** Outbound port to the WhatsApp Cloud API. The only implementation that talks to Meta is {@link HttpWhatsAppClient}. */
public interface WhatsAppClient {
    boolean configured();

    /** @return the WhatsApp message id (wamid) on success. @throws SendException with retryable=false for permanent rejections. */
    String sendText(String toWaId, String text) throws SendException;

    /** Sends a button/list/location-request message; {@code interactiveJson} is the Cloud API "interactive" object. */
    String sendInteractive(String toWaId, String interactiveJson) throws SendException;

    class SendException extends Exception {
        private final boolean retryable;
        public SendException(String message, boolean retryable) { super(message); this.retryable = retryable; }
        public boolean retryable() { return retryable; }
    }
}
