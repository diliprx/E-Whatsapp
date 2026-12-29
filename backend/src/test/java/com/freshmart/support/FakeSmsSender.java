package com.freshmart.support;

import com.freshmart.identity.SmsSender;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

/** Test double for the SMS provider: records what would be sent. Nothing here ever reaches a real network. */
public class FakeSmsSender implements SmsSender {
    public record Sent(String mobile, String otp) {}
    public final List<Sent> sent = new CopyOnWriteArrayList<>();
    private volatile boolean failing;

    public void fail(boolean f) { this.failing = f; }
    public List<Sent> to(String mobile) { return sent.stream().filter(s -> s.mobile().equals(mobile)).toList(); }
    public Optional<String> lastCode(String mobile) { var l = to(mobile); return l.isEmpty() ? Optional.empty() : Optional.of(l.get(l.size() - 1).otp()); }

    @Override public boolean configured() { return true; }

    @Override public void sendOtp(String mobile, String otp) throws SmsException {
        if (failing) throw new SmsException("simulated provider failure");
        sent.add(new Sent(mobile, otp));
    }
}
