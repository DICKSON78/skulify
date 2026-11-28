package org.example.school_wallet.academic;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface NotificationOutboxRepository extends JpaRepository<NotificationOutbox, UUID> {

    boolean existsByRelatedResourceAndRelatedIdAndSubject(
            String relatedResource, UUID relatedId, String subject);
}
