package com.ssafy.upcycle.agent.repository;

import com.ssafy.upcycle.agent.entity.AgentPendingAction;
import com.ssafy.upcycle.agent.entity.PendingActionStatus;
import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AgentPendingActionRepository extends JpaRepository<AgentPendingAction, Long> {

    List<AgentPendingAction> findByConversationIdAndStatus(Long conversationId, PendingActionStatus status);

    List<AgentPendingAction> findByConversationIdOrderByIdAsc(Long conversationId);

    /** 대화까지 함께 조건에 넣어, 남의 대화의 액션을 id 만으로 건드릴 수 없게 한다. */
    Optional<AgentPendingAction> findByIdAndConversationId(Long id, Long conversationId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select a from AgentPendingAction a
            where a.id = :id and exists (
                select c.id from AgentConversation c where c.id = a.conversationId and c.brandUserId = :userId
            )
            """)
    Optional<AgentPendingAction> findOwnedForUpdate(@Param("id") Long id, @Param("userId") Long userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select a from AgentPendingAction a
            where a.conversationId = :conversationId and a.status = :status and a.expiresAt <= :now
            order by a.id
            """)
    List<AgentPendingAction> findExpiredForUpdate(
            @Param("conversationId") Long conversationId,
            @Param("status") PendingActionStatus status,
            @Param("now") LocalDateTime now);
}
