package com.freshmart.whatsapp;

import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Customer-facing message catalogue (resources/whatsapp/messages_{lang}.properties). English is complete; any other language falls back to English
 * key by key. Machine-translated text must NOT be added without native-speaker review (see COMPLIANCE_REGISTER).
 */
@Component
public class Msg {
    private final Map<String, Properties> bundles = new ConcurrentHashMap<>();

    public String get(String lang, String key, String... kv) {
        String t = bundle(lang).getProperty(key);
        if (t == null) t = bundle("en").getProperty(key);
        if (t == null) throw new IllegalStateException("Missing message key " + key);
        for (int i = 0; i + 1 < kv.length; i += 2) t = t.replace("{" + kv[i] + "}", kv[i + 1] == null ? "" : kv[i + 1]);
        return t.replace("\\n", "\n");
    }

    /** True if a dedicated (reviewed) catalogue exists for this language. */
    public boolean has(String lang) { return !bundle(lang).isEmpty(); }

    private Properties bundle(String lang) {
        String l = lang == null || !lang.matches("[a-z]{2}") ? "en" : lang;
        return bundles.computeIfAbsent(l, k -> {
            Properties p = new Properties();
            try (InputStream in = Msg.class.getResourceAsStream("/whatsapp/messages_" + k + ".properties")) {
                if (in != null) p.load(new InputStreamReader(in, StandardCharsets.UTF_8));
            } catch (Exception e) { throw new IllegalStateException(e); }
            return p;
        });
    }
}
