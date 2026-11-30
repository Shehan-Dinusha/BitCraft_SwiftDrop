package com.swiftdrop.webhook.security;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.util.Base64;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The keys that encrypt merchant signing secrets at rest: {@code WEBHOOK_SECRET_KEYRING}, one line of JSON
 * <pre>{"activeKeyId":"v1","keys":{"v1":"&lt;standard Base64 of 32 random bytes&gt;"}}</pre>
 *
 * <p>New secrets are encrypted with {@code activeKeyId}; a stored secret is decrypted with the key id stored next to
 * it, so older keys stay listed until nothing uses them (rotation: {@code docs/deployment/OPERATIONS-RUNBOOK.md}).
 * The rules match the Helm chart's render-time checks ({@code templates/secrets.yaml}): ids
 * {@code ^[a-z0-9-]{1,32}$}, every key canonical standard Base64 of exactly 32 bytes, {@code activeKeyId} one of the
 * keys, no other fields. There is no default, generated or fallback key.</p>
 *
 * <p>Error messages name the problem and, at most, a key id: never key material or the raw value.</p>
 */
public final class SecretKeyring {

    public static final String ENV = "WEBHOOK_SECRET_KEYRING";
    public static final int KEY_BYTES = 32;

    private static final Pattern KEY_ID = Pattern.compile("^[a-z0-9-]{1,32}$");
    /** Standard Base64 of exactly 32 bytes: 43 characters and one "=". */
    private static final Pattern KEY_BASE64 = Pattern.compile("^[A-Za-z0-9+/]{43}=$");
    private static final Set<String> FIELDS = Set.of("activeKeyId", "keys");

    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);

    private final String activeKeyId;
    private final Map<String, SecretKey> keys;

    private SecretKeyring(String activeKeyId, Map<String, SecretKey> keys) {
        this.activeKeyId = activeKeyId;
        this.keys = Collections.unmodifiableMap(keys);
    }

    /** Parses and validates the keyring, or throws {@link InvalidKeyringException}. */
    public static SecretKeyring parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new InvalidKeyringException(ENV + " is not set. The service needs it to read and store webhook "
                    + "signing secrets; create one with scripts/generate-webhook-keyring.sh");
        }
        JsonNode root;
        try {
            root = JSON.readTree(raw.trim());
        } catch (JsonProcessingException malformed) {
            throw new InvalidKeyringException(ENV + " is not valid JSON");
        }
        if (root == null || !root.isObject()) {
            throw new InvalidKeyringException(ENV + " must be a JSON object with activeKeyId and keys");
        }
        for (Iterator<String> names = root.fieldNames(); names.hasNext(); ) {
            String name = names.next();
            if (!FIELDS.contains(name)) {
                throw new InvalidKeyringException(ENV + " has an unknown field (only activeKeyId and keys are allowed)");
            }
        }
        JsonNode keysNode = root.get("keys");
        if (keysNode == null || !keysNode.isObject() || keysNode.isEmpty()) {
            throw new InvalidKeyringException(ENV + " needs a non-empty \"keys\" object");
        }
        Map<String, SecretKey> keys = new LinkedHashMap<>();
        for (Iterator<Map.Entry<String, JsonNode>> it = keysNode.fields(); it.hasNext(); ) {
            Map.Entry<String, JsonNode> entry = it.next();
            String id = entry.getKey();
            if (!KEY_ID.matcher(id).matches()) {
                throw new InvalidKeyringException(ENV + ": key ids must match ^[a-z0-9-]{1,32}$");
            }
            JsonNode value = entry.getValue();
            if (!value.isTextual() || !KEY_BASE64.matcher(value.textValue()).matches()) {
                throw new InvalidKeyringException(ENV + ": key \"" + id + "\" must be standard Base64 of exactly "
                        + KEY_BYTES + " bytes");
            }
            byte[] material = Base64.getDecoder().decode(value.textValue());
            if (material.length != KEY_BYTES) { // cannot happen after the pattern; kept as a guard
                throw new InvalidKeyringException(ENV + ": key \"" + id + "\" is not " + KEY_BYTES + " bytes");
            }
            keys.put(id, new SecretKeySpec(material, "AES"));
            java.util.Arrays.fill(material, (byte) 0);
        }
        JsonNode active = root.get("activeKeyId");
        if (active == null || !active.isTextual() || active.textValue().isEmpty()) {
            throw new InvalidKeyringException(ENV + " needs an activeKeyId");
        }
        if (!keys.containsKey(active.textValue())) {
            throw new InvalidKeyringException(ENV + ": activeKeyId must name one of its keys");
        }
        return new SecretKeyring(active.textValue(), keys);
    }

    public String activeKeyId() {
        return activeKeyId;
    }

    public Set<String> keyIds() {
        return keys.keySet();
    }

    public boolean contains(String keyId) {
        return keyId != null && keys.containsKey(keyId);
    }

    SecretKey key(String keyId) {
        return keys.get(keyId);
    }

    /** Names the key ids only. */
    @Override
    public String toString() {
        return "SecretKeyring[activeKeyId=" + activeKeyId + ", keyIds=" + keys.keySet() + "]";
    }

    /** A missing or unusable keyring. The message never contains key material. */
    public static class InvalidKeyringException extends IllegalStateException {
        public InvalidKeyringException(String message) {
            super(message);
        }
    }
}
