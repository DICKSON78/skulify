package com.skulify.pocketmoney.school;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PmSchoolRepository extends JpaRepository<PmSchool, UUID> {
}
