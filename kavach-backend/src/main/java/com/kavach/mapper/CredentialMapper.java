package com.kavach.mapper;

import com.kavach.credential.ItemDetails;
import com.kavach.domain.Credential;
import com.kavach.dto.CredentialSummaryDto;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

/**
 * MapStruct generates the implementation at compile time.
 * Encrypted fields (encryptedPassword, dekEncrypted, detailsEncrypted, titleMac) are
 * deliberately omitted from toSummaryDto so they are never accidentally included in API
 * responses. The item text comes from the decrypted ItemDetails, not from the entity.
 */
@Mapper(componentModel = "spring")
public interface CredentialMapper {

    @Mapping(target = "id", source = "credential.id")
    @Mapping(target = "purpose", source = "details.title")
    @Mapping(target = "username", source = "details.username")
    @Mapping(target = "url", source = "details.url")
    @Mapping(target = "notes", source = "details.notes")
    @Mapping(target = "tags", source = "details.tags")
    @Mapping(target = "credentialType", source = "credential.credentialType")
    @Mapping(target = "favourite", source = "credential.favourite")
    @Mapping(target = "createdAt", source = "credential.createdAt")
    @Mapping(target = "updatedAt", source = "credential.updatedAt")
    @Mapping(target = "passwordChangedAt", source = "credential.passwordChangedAt")
    CredentialSummaryDto toSummaryDto(Credential credential, ItemDetails details);
}
