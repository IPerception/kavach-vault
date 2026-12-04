package com.kavach.repository;

import com.kavach.domain.Document;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface DocumentRepository extends JpaRepository<Document, Long> {

    List<Document> findByUserIdOrderByUpdatedAtDesc(Long userId);

    Optional<Document> findByIdAndUserId(Long id, Long userId);

    /** Every file id referenced by a row; used by startup reconciliation and mirror pruning. */
    @Query("select d.fileId from Document d")
    List<String> findAllFileIds();

    /**
     * Changes only the title and updated_at. Renaming must not save the whole entity: a stale
     * copy would write an old-key-wrapped dek_encrypted back over one that a concurrent master
     * password change just re-wrapped.
     *
     * @return rows changed (0 when the document no longer exists)
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update Document d set d.titleEncrypted = :title, d.updatedAt = :now "
            + "where d.id = :id and d.user.id = :userId")
    int updateTitle(@Param("id") Long id, @Param("userId") Long userId,
                    @Param("title") byte[] titleEncrypted, @Param("now") LocalDateTime updatedAt);
}
