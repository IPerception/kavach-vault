package com.kavach.credential;

import com.kavach.crypto.CryptoException;
import com.kavach.crypto.EncryptionService;
import com.kavach.domain.VaultUser;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Seals and opens the text of an item, and computes the title MAC.
 *
 * The blob is AES-256-GCM under the item's own DEK (the same DEK as its password), as
 * [IV | ciphertext | tag] from EncryptionService. The plaintext is JSON
 * {"v":1,"title":..,"username":..,"url":..,"notes":..,"tags":[..]} padded with trailing spaces
 * to a multiple of 64 bytes, so the stored size shows only roughly how much text an item has,
 * not whether a note is one word longer. JSON ignores trailing spaces. Because the DEK already
 * exists per item, a master password change still only re-wraps keys: this blob is untouched.
 *
 * The title MAC is HMAC-SHA256(title key, exact UTF-8 title) with no normalisation: it only has
 * to be equal for equal titles (the unique index on (user_id, title_mac)), and "A", "a" and
 * "A " stay different items, as they always were.
 */
@Component
public class ItemDetailsCipher {

    static final int PAD_BLOCK = 64;
    private static final int FORMAT_VERSION = 1;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final EncryptionService encryptionService;

    public ItemDetailsCipher(EncryptionService encryptionService) {
        this.encryptionService = encryptionService;
    }

    public byte[] seal(ItemDetails details, SecretKey dekKey) {
        ObjectNode node = JSON.createObjectNode();
        node.put("v", FORMAT_VERSION);
        node.put("title", details.title());
        node.put("username", details.username());
        node.put("url", details.url());
        node.put("notes", details.notes());
        ArrayNode tags = node.putArray("tags");
        details.tags().forEach(tags::add);

        byte[] json = JSON.writeValueAsBytes(node);
        byte[] padded = Arrays.copyOf(json, (json.length + PAD_BLOCK - 1) / PAD_BLOCK * PAD_BLOCK);
        Arrays.fill(padded, json.length, padded.length, (byte) ' ');
        try {
            return encryptionService.encrypt(padded, dekKey);
        } finally {
            Arrays.fill(json, (byte) 0);
            Arrays.fill(padded, (byte) 0);
        }
    }

    /** @throws CryptoException when the blob does not open under this key or is not a v1 blob */
    public ItemDetails open(byte[] blob, SecretKey dekKey) {
        byte[] padded = encryptionService.decrypt(blob, dekKey);
        try {
            JsonNode node = JSON.readTree(padded);
            if (node == null || !node.isObject() || node.path("v").asInt(-1) != FORMAT_VERSION) {
                throw new CryptoException("Unsupported item details format");
            }
            List<String> tags = new ArrayList<>();
            for (JsonNode tag : node.path("tags")) {
                tags.add(tag.asString());
            }
            return new ItemDetails(text(node, "title"), text(node, "username"),
                    text(node, "url"), text(node, "notes"), tags);
        } catch (CryptoException e) {
            throw e;
        } catch (RuntimeException e) {
            // Not logged with the cause: a parser message can quote the text it choked on.
            throw new CryptoException("Item details are not valid");
        } finally {
            Arrays.fill(padded, (byte) 0);
        }
    }

    /** A new random 32-byte title key. */
    public byte[] newTitleKey() {
        return encryptionService.generateDek();
    }

    /**
     * The user's title key, unwrapped. A vault that has none yet gets one: it is generated,
     * wrapped under the master key and set on {@code user}, which the caller must save.
     */
    public byte[] titleKey(VaultUser user, SecretKey masterKey) {
        byte[] wrapped = user.getTitleKeyEncrypted();
        if (wrapped == null) {
            byte[] key = newTitleKey();
            user.setTitleKeyEncrypted(encryptionService.encrypt(key, masterKey));
            return key;
        }
        return encryptionService.decrypt(wrapped, masterKey);
    }

    public byte[] titleMac(byte[] titleKey, String title) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(titleKey, "HmacSHA256"));
            return mac.doFinal(title.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new CryptoException("Title MAC failed", e);
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isNull() || value.isMissingNode() ? null : value.asString();
    }
}
