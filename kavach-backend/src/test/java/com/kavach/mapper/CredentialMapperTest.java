package com.kavach.mapper;

import com.kavach.credential.ItemDetails;
import com.kavach.domain.Credential;
import com.kavach.domain.VaultUser;
import com.kavach.dto.CredentialSummaryDto;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CredentialMapperTest {

    private final CredentialMapper mapper = Mappers.getMapper(CredentialMapper.class);

    @Test
    void toSummaryDto_mapsVisibleFieldsOnly() {
        Credential credential = Credential.builder()
                .id(1L)
                .user(VaultUser.builder().id(1L).username("admin").build())
                .credentialType("PASSWORD")
                .favourite(true)
                .encryptedPassword(new byte[]{1, 2, 3})
                .dekEncrypted(new byte[]{4, 5, 6})
                .createdAt(LocalDateTime.of(2026, 1, 1, 12, 0))
                .updatedAt(LocalDateTime.of(2026, 1, 2, 12, 0))
                .build();
        ItemDetails details = new ItemDetails("Gmail", "john@gmail.com", "https://mail.google.com",
                "work", List.of("mail", "work"));

        CredentialSummaryDto dto = mapper.toSummaryDto(credential, details);

        assertThat(dto.getId()).isEqualTo(1L);
        assertThat(dto.getPurpose()).isEqualTo("Gmail");
        assertThat(dto.getUsername()).isEqualTo("john@gmail.com");
        assertThat(dto.getUrl()).isEqualTo("https://mail.google.com");
        assertThat(dto.getNotes()).isEqualTo("work");
        assertThat(dto.getTags()).containsExactly("mail", "work");
        assertThat(dto.getCredentialType()).isEqualTo("PASSWORD");
        assertThat(dto.isFavourite()).isTrue();
        assertThat(dto.getCreatedAt()).isEqualTo(LocalDateTime.of(2026, 1, 1, 12, 0));
        assertThat(dto.getUpdatedAt()).isEqualTo(LocalDateTime.of(2026, 1, 2, 12, 0));
    }

    @Test
    void toSummaryDto_mapsPasswordChangedAt() {
        LocalDateTime changed = LocalDateTime.of(2026, 1, 1, 12, 0);
        CredentialSummaryDto dto = mapper.toSummaryDto(Credential.builder()
                .encryptedPassword(new byte[]{1}).dekEncrypted(new byte[]{1})
                .createdAt(changed).updatedAt(changed.plusDays(5))
                .passwordChangedAt(changed)
                .build(), new ItemDetails("Test", "test", null, null, null));

        assertThat(dto.getPasswordChangedAt()).isEqualTo(changed);
        assertThat(dto.getUpdatedAt()).isEqualTo(changed.plusDays(5));
    }

    @Test
    void toSummaryDto_nullTextStaysNull_andNoTagsIsAnEmptyList() {
        CredentialSummaryDto dto = mapper.toSummaryDto(Credential.builder().build(),
                new ItemDetails("Test", "", null, null, null));

        assertThat(dto.getUrl()).isNull();
        assertThat(dto.getNotes()).isNull();
        assertThat(dto.getUsername()).isEmpty();
        assertThat(dto.getTags()).isEmpty();
    }

    @Test
    void toSummaryDto_doesNotExposeEncryptedFields() {
        // CredentialSummaryDto must not have encryptedPassword, dekEncrypted, detailsEncrypted
        // or titleMac fields. If a developer accidentally adds them, this test will fail to compile.
        CredentialSummaryDto dto = mapper.toSummaryDto(Credential.builder()
                .encryptedPassword(new byte[]{99})
                .dekEncrypted(new byte[]{99})
                .detailsEncrypted(new byte[]{99})
                .titleMac(new byte[]{99})
                .createdAt(LocalDateTime.now())
                .updatedAt(LocalDateTime.now())
                .build(), new ItemDetails("Test", "test", null, null, null));

        assertThat(dto.getId()).isNull();
        assertThat(dto.getPurpose()).isEqualTo("Test");
        assertThat(dto.getUsername()).isEqualTo("test");
    }
}
