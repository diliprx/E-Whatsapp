package com.freshmart.support;

import com.freshmart.whatsapp.WhatsAppClient;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/** Test double for the Cloud API: records what would be sent and can simulate failures. Nothing here ever reaches Meta. */
public class FakeWhatsAppClient implements WhatsAppClient {
    public record Sent(String to, String text, String wamid) {}
    public final List<Sent> sent = new CopyOnWriteArrayList<>();
    private volatile SendException failure;

    public void failWith(SendException e) { this.failure = e; }
    public void recover() { this.failure = null; }
    public List<Sent> sentTo(String waId) { return sent.stream().filter(s -> s.to().equals(waId)).toList(); }

    @Override public boolean configured() { return true; }

    /** Interactive messages are recorded as their readable body plus the raw structure, so tests can check both. */
    @Override public String sendInteractive(String to, String interactiveJson) throws SendException {
        if (failure != null) throw failure;
        String id = "wamid.OUT" + UUID.randomUUID().toString().replace("-", "");
        sent.add(new Sent(to, "[interactive] " + interactiveJson, id));
        return id;
    }

    @Override public String sendText(String to, String text) throws SendException {
        if (failure != null) throw failure;
        String id = "wamid.OUT" + UUID.randomUUID().toString().replace("-", "");
        sent.add(new Sent(to, text, id));
        return id;
    }
}
