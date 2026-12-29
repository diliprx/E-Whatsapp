-- V013: WhatsApp conversations and messages. Message bodies are customer PII: encrypted at rest (AES-GCM, row-bound AAD).

CREATE TABLE whatsapp_conversations (
    id               uuid PRIMARY KEY,
    store_id         uuid NOT NULL REFERENCES stores(id),
    customer_id      uuid NOT NULL,
    state            text NOT NULL DEFAULT 'IDLE' CHECK (state IN ('IDLE','CHOOSING_PRODUCT','ASK_QTY','CHOOSING_FULFILMENT','AWAITING_ADDRESS','AWAITING_PAYMENT_REF')),
    context          jsonb NOT NULL DEFAULT '{}'::jsonb CHECK (jsonb_typeof(context) = 'object' AND pg_column_size(context) < 4096),
    handover         text NOT NULL DEFAULT 'BOT' CHECK (handover IN ('BOT','HUMAN')),
    assigned_to      uuid,
    unknown_count    int NOT NULL DEFAULT 0 CHECK (unknown_count >= 0),
    last_inbound_at  timestamptz,
    created_at       timestamptz NOT NULL DEFAULT now(),
    updated_at       timestamptz NOT NULL DEFAULT now(),
    version          bigint NOT NULL DEFAULT 0,
    UNIQUE (store_id, customer_id),
    UNIQUE (store_id, id),
    FOREIGN KEY (store_id, customer_id) REFERENCES customers(store_id, id)
);
CREATE TRIGGER whatsapp_conversations_touch BEFORE UPDATE ON whatsapp_conversations FOR EACH ROW EXECUTE FUNCTION touch_updated_at();
CREATE INDEX whatsapp_conversations_handover ON whatsapp_conversations(store_id, handover, last_inbound_at DESC);

CREATE TABLE whatsapp_messages (
    id               uuid PRIMARY KEY,
    seq              bigint GENERATED ALWAYS AS IDENTITY,                -- deterministic thread order (timestamps can tie)
    store_id         uuid NOT NULL,
    conversation_id  uuid NOT NULL,
    direction        text NOT NULL CHECK (direction IN ('IN','OUT')),
    wamid            text CHECK (length(wamid) BETWEEN 1 AND 200),       -- WhatsApp message id: the replay / duplicate guard
    msg_type         text NOT NULL CHECK (length(msg_type) <= 30),
    body_enc         text,
    status           text NOT NULL CHECK (status IN ('RECEIVED','QUEUED','SENT','DELIVERED','READ','FAILED')),
    sent_by          uuid,                                               -- staff user for human replies; NULL = bot / customer
    attempts         int NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_attempt_at  timestamptz,
    error            text CHECK (length(error) <= 200),
    created_at       timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (store_id, conversation_id) REFERENCES whatsapp_conversations(store_id, id),
    CHECK ((direction = 'IN' AND status = 'RECEIVED') OR direction = 'OUT')
);
CREATE UNIQUE INDEX whatsapp_messages_wamid_once ON whatsapp_messages(store_id, wamid) WHERE wamid IS NOT NULL;
CREATE INDEX whatsapp_messages_conv ON whatsapp_messages(store_id, conversation_id, seq);
CREATE INDEX whatsapp_messages_queue ON whatsapp_messages(next_attempt_at) WHERE status = 'QUEUED';

DO $$
DECLARE t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['whatsapp_conversations','whatsapp_messages']
    LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format('CREATE POLICY store_isolation ON %I AS PERMISSIVE FOR ALL TO freshmart_app '
                       'USING (store_id = app_store_id()) WITH CHECK (store_id = app_store_id())', t);
    END LOOP;
END $$;
GRANT SELECT, INSERT, UPDATE ON whatsapp_conversations, whatsapp_messages TO freshmart_app;       -- no DELETE: retention is a policy job (Phase 9)
