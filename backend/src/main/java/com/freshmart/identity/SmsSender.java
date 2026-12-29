package com.freshmart.identity;

/** Outbound port for the SMS provider. The only implementation that reaches a real network is {@link Msg91SmsSender}. */
public interface SmsSender {
    boolean configured();

    /** @param mobile international format without '+', e.g. 919876543210. @throws SmsException on any failure; the message never contains the code or the number. */
    void sendOtp(String mobile, String otp) throws SmsException;

    class SmsException extends Exception {
        public SmsException(String message) { super(message); }
    }
}
