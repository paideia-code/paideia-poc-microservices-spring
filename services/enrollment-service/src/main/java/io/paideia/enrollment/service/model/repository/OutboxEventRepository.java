package io.paideia.enrollment.service.model.repository;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import io.paideia.enrollment.service.model.entity.OutboxEventEntity;

public interface OutboxEventRepository extends JpaRepository<OutboxEventEntity, UUID> {

    List<OutboxEventEntity> findTop10ByPublishedAtIsNullOrderByCreatedAtAscIdAsc();
}
