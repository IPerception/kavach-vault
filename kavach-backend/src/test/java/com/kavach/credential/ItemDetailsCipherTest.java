package com.kavach.credential;

import com.kavach.crypto.CryptoException;
import com.kavach.crypto.EncryptionService;
import com.kavach.domain.VaultUser;
import org.junit.jupiter.api.Test;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ItemDetailsCipherTest {

    private final EncryptionService crypto = new EncryptionService();
    private final ItemDetailsCipher cipher = new ItemDetailsCipher(crypto);

    private SecretKey newKey() {
        return crypto.bytesToKey(crypto.generateDek());
    }

    @Test
    void sealAndOpen_roundTripsEveryField() {
        SecretKey key = newKey();
        ItemDetails details = new ItemDetails("Gmail", "alice@example.com", "https://mail.google.com",
                "two\nlines", List.of("mail", "work"));

        assertThat(cipher.open(cipher.seal(details, key), key)).isEqualTo(details);
    }

    @Test
    void sealAndOpen_keepsNullsAndEmptyStringsApart() {
        SecretKey key = newKey();
        ItemDetails nulls = new ItemDetails("T", "", null, null, List.of());
        ItemDetails empties = new ItemDetails("T", "", "", "", List.of());

        ItemDetails openedNulls = cipher.open(cipher.seal(nulls, key), key);
        ItemDetails openedEmpties = cipher.open(cipher.seal(empties, key), key);

        assertThat(openedNulls.url()).isNull();
        assertThat(openedNulls.notes()).isNull();
        assertThat(openedNulls.tags()).isEmpty();
        assertThat(openedEmpties.url()).isEmpty();
        assertThat(openedEmpties.notes()).isEmpty();
    }

    @Test
    void sealAndOpen_keepsUnicodeAndJsonSpecialCharacters() {
        SecretKey key = newKey();
        ItemDetails details = new ItemDetails("Bank \"Caf\u00e9\" \\ / \u4e2d\u6587 \ud83d\udd12",
                "us\u00e9r\t<>&", "https://x.test/?a=1&b=\"2\"", "line\r\nbreak \u2028 end",
                List.of("\u00fcber", "tag with space", "\u65e5\u672c"));

        assertThat(cipher.open(cipher.seal(details, key), key)).isEqualTo(details);
    }

    @Test
    void seal_paddingMakesTheBlobASizeBucketOf64Bytes() {
        SecretKey key = newKey();
        int overhead = 12 + 16; // IV + GCM tag
        for (String notes : new String[]{"", "x", "x".repeat(10), "x".repeat(30), "x".repeat(70)}) {
            byte[] blob = cipher.seal(new ItemDetails("T", "u", null, notes, List.of()), key);
            assertThat((blob.length - overhead) % ItemDetailsCipher.PAD_BLOCK)
                    .as("plaintext length for %d chars of notes", notes.length()).isZero();
        }
        // A few characters more text stays in the same bucket.
        int a = cipher.seal(new ItemDetails("T", "u", null, "x", List.of()), key).length;
        int b = cipher.seal(new ItemDetails("T", "u", null, "xxxxx", List.of()), key).length;
        assertThat(a).isEqualTo(b);
    }

    @Test
    void seal_aTextOfExactlyOneBlockIsNotPaddedFurther() {
        SecretKey key = newKey();
        // {"v":1,"title":"T","username":"u","url":null,"notes":null,"tags":[]} is 67 bytes; find
        // a title length that lands exactly on 64 or 128 and check the size is that and no more.
        for (int n = 1; n < 200; n++) {
            ItemDetails details = new ItemDetails("t".repeat(n), "u", null, null, List.of());
            byte[] blob = cipher.seal(details, key);
            int plaintext = blob.length - 28;
            int json = ("{\"v\":1,\"title\":\"" + "t".repeat(n) + "\",\"username\":\"u\",\"url\":null,"
                    + "\"notes\":null,\"tags\":[]}").getBytes(StandardCharsets.UTF_8).length;
            assertThat(plaintext).isEqualTo((json + 63) / 64 * 64);
        }
    }

    @Test
    void open_withTheWrongKey_fails() {
        byte[] blob = cipher.seal(new ItemDetails("T", "u", null, null, List.of()), newKey());

        assertThatThrownBy(() -> cipher.open(blob, newKey())).isInstanceOf(CryptoException.class);
    }

    @Test
    void open_aBlobSwappedFromAnotherItem_failsUnderThisItemsKey() {
        SecretKey dekOfItemA = newKey();
        SecretKey dekOfItemB = newKey();
        byte[] blobOfA = cipher.seal(new ItemDetails("A", "u", null, null, List.of()), dekOfItemA);

        // Each item has its own DEK, so a blob copied onto another row does not open there.
        assertThatThrownBy(() -> cipher.open(blobOfA, dekOfItemB)).isInstanceOf(CryptoException.class);
    }

    @Test
    void open_aTamperedBlob_fails() {
        SecretKey key = newKey();
        byte[] blob = cipher.seal(new ItemDetails("T", "u", null, null, List.of()), key);
        blob[20] ^= 1;

        assertThatThrownBy(() -> cipher.open(blob, key)).isInstanceOf(CryptoException.class);
    }

    @Test
    void open_aBlobThatIsNotTheDetailsFormat_failsWithoutQuotingTheText() {
        SecretKey key = newKey();
        for (String plaintext : new String[]{"not json at all secret-text", "[1,2]", "{\"v\":2,\"title\":\"x\"}"}) {
            byte[] blob = crypto.encrypt(plaintext.getBytes(StandardCharsets.UTF_8), key);

            assertThatThrownBy(() -> cipher.open(blob, key))
                    .isInstanceOf(CryptoException.class)
                    .hasMessageNotContaining("secret-text");
        }
    }

    @Test
    void sealTwice_givesDifferentBlobs() {
        SecretKey key = newKey();
        ItemDetails details = new ItemDetails("T", "u", null, null, List.of());

        assertThat(cipher.seal(details, key)).isNotEqualTo(cipher.seal(details, key));
    }

    @Test
    void titleMac_isExactlyHmacSha256OfTheUtf8Title() throws Exception {
        byte[] key = new byte[32];
        Arrays.fill(key, (byte) 9);
        javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));

        assertThat(cipher.titleMac(key, "Caf\u00e9"))
                .isEqualTo(mac.doFinal("Caf\u00e9".getBytes(StandardCharsets.UTF_8)))
                .hasSize(32);
    }

    @Test
    void titleMac_doesNotNormalise() {
        byte[] key = crypto.generateDek();

        assertThat(cipher.titleMac(key, "A")).isEqualTo(cipher.titleMac(key, "A"));
        assertThat(cipher.titleMac(key, "A")).isNotEqualTo(cipher.titleMac(key, "a"));
        assertThat(cipher.titleMac(key, "A")).isNotEqualTo(cipher.titleMac(key, "A "));
        assertThat(cipher.titleMac(key, "A")).isNotEqualTo(cipher.titleMac(key, " A"));
        // Different key (another vault): different MAC for the same title.
        assertThat(cipher.titleMac(key, "A")).isNotEqualTo(cipher.titleMac(crypto.generateDek(), "A"));
    }

    @Test
    void titleKey_isCreatedWrappedAndThenReused() {
        SecretKey master = newKey();
        VaultUser user = VaultUser.builder().id(1L).username("alice").build();

        byte[] created = cipher.titleKey(user, master);
        byte[] wrapped = user.getTitleKeyEncrypted();

        assertThat(created).hasSize(32);
        assertThat(wrapped).isNotNull();
        assertThat(crypto.decrypt(wrapped, master)).isEqualTo(created);
        assertThat(cipher.titleKey(user, master)).isEqualTo(created);
        assertThat(user.getTitleKeyEncrypted()).isSameAs(wrapped);
    }

    @Test
    void toString_hidesTheText() {
        assertThat(new ItemDetails("Secret title", "secret-user", null, "secret notes", List.of("tag")).toString())
                .doesNotContain("secret").doesNotContain("tag");
    }

    @Test
    void cleanTags_matchesTheOldCommaJoinedColumn() {
        assertThat(ItemDetails.cleanTags(List.of(" a ", "b,c", "", "  "))).containsExactly("a", "b", "c");
        assertThat(ItemDetails.cleanTags(null)).isEmpty();
        assertThat(ItemDetails.cleanTags(List.of())).isEmpty();
        assertThat(ItemDetails.parseTags("x, y,,z")).containsExactly("x", "y", "z");
        assertThat(ItemDetails.parseTags(null)).isEmpty();
    }
}
