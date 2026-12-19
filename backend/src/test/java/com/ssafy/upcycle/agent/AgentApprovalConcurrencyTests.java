package com.ssafy.upcycle.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.ssafy.upcycle.agent.entity.AgentConversation;
import com.ssafy.upcycle.agent.entity.AgentMessage;
import com.ssafy.upcycle.agent.entity.AgentPendingAction;
import com.ssafy.upcycle.agent.entity.PendingActionStatus;
import com.ssafy.upcycle.agent.entity.PendingActionType;
import com.ssafy.upcycle.agent.repository.AgentConversationRepository;
import com.ssafy.upcycle.agent.repository.AgentMessageRepository;
import com.ssafy.upcycle.agent.repository.AgentPendingActionRepository;
import com.ssafy.upcycle.agent.service.AgentActionStore;
import com.ssafy.upcycle.agent.service.AgentToolExecutor;
import com.ssafy.upcycle.agent.tool.AgentToolResult;
import com.ssafy.upcycle.common.exception.BusinessException;
import com.ssafy.upcycle.user.entity.User;
import com.ssafy.upcycle.user.entity.UserRole;
import com.ssafy.upcycle.user.repository.UserRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest
@EnabledIfEnvironmentVariable(named = "PORTFOLIO_LAB_URL", matches = "jdbc:mysql:.*")
class AgentApprovalConcurrencyTests {
    @Autowired private AgentActionStore store;
    @Autowired private UserRepository users;
    @Autowired private AgentConversationRepository conversations;
    @Autowired private AgentMessageRepository messages;
    @Autowired private AgentPendingActionRepository actions;
    @Autowired private JdbcTemplate db;
    @Autowired private Clock clock;
    @MockitoBean private AgentToolExecutor executor;

    private long userId;
    private long actionId;

    @BeforeEach
    void fixture() {
        userId = users.save(User.register(UUID.randomUUID() + "@example.invalid",
                "{noop}test", "fixture buyer", "010-9999-9000", UserRole.BRAND)).getId();
        var conversation = conversations.save(AgentConversation.start(userId, "fixture"));
        var now = LocalDateTime.now(clock);
        var message = messages.save(AgentMessage.user(conversation.getId(), 1, "fixture", now));
        actionId = actions.save(AgentPendingAction.propose(conversation.getId(), message.getId(),
                PendingActionType.CONFIRM, "confirm_receipt", "confirm receipt",
                "{\"tradeId\":100}", 1, now.plusMinutes(5))).getId();
        db.execute("""
                CREATE TABLE IF NOT EXISTS portfolio_tool_effect (
                  id BIGINT PRIMARY KEY AUTO_INCREMENT, card_id BIGINT NOT NULL)
                """);
    }

    @Test
    void sameCardAllowsOnlyOneApprovalAndOneCommittedEffect() throws Exception {
        verifyRace(false);
    }

    @Test
    void aRejectCannotCommitWhileTheSameCardIsBeingApproved() throws Exception {
        verifyRace(true);
    }

    @Test
    void observeUnlockedStartsWithoutAnArtificialWaitInTheAction() throws Exception {
        when(executor.stalenessReason(any(), any(), any(), any())).thenReturn(Optional.empty());
        when(executor.runApproved(any(), any(), any(), any())).thenAnswer(invocation -> {
            db.update("INSERT INTO portfolio_tool_effect(card_id) VALUES (?)", actionId);
            return new AgentToolResult("{}", "observed");
        });
        try (var pool = Executors.newFixedThreadPool(2)) {
            for (int round = 0; round < 24; round++) {
                if (round > 0) fixture();
                var ready = new CountDownLatch(2);
                var go = new CountDownLatch(1);
                java.util.concurrent.Callable<String> task = () -> {
                    ready.countDown();
                    if (!go.await(6, TimeUnit.SECONDS)) throw new IllegalStateException("start timed out");
                    long start = System.nanoTime();
                    String outcome = attempt(false);
                    return String.format(Locale.ROOT, "%s,%.4f", outcome, (System.nanoTime() - start) / 1e6);
                };
                var first = pool.submit(task);
                var second = pool.submit(task);
                assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
                go.countDown();
                System.out.printf("APPROVALTIMING,%d,%s%n", round, first.get(10, TimeUnit.SECONDS));
                System.out.printf("APPROVALTIMING,%d,%s%n", round, second.get(10, TimeUnit.SECONDS));
            }
        }
    }

    private void verifyRace(boolean reject) throws Exception {
        var calls = new AtomicInteger();
        var firstExecuting = new CountDownLatch(1);
        var releaseFirst = new CountDownLatch(1);
        var contenderStarted = new CountDownLatch(1);
        var contenderCrossedGuard = new CountDownLatch(1);
        when(executor.stalenessReason(any(), any(), any(), any())).thenReturn(Optional.empty());
        when(executor.runApproved(any(), any(), any(), any())).thenAnswer(invocation -> {
            if (calls.incrementAndGet() == 1) {
                firstExecuting.countDown();
                assertThat(releaseFirst.await(6, TimeUnit.SECONDS)).isTrue();
            } else {
                contenderCrossedGuard.countDown();
            }
            // Same Spring transaction as apply(). This is a deterministic stand-in for the receipt effect.
            db.update("INSERT INTO portfolio_tool_effect(card_id) VALUES (?)", actionId);
            return new AgentToolResult("{}", "observed");
        });

        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> attempt(false));
            assertThat(firstExecuting.await(6, TimeUnit.SECONDS)).isTrue();
            var second = pool.submit(() -> {
                contenderStarted.countDown();
                var result = attempt(reject);
                if (reject) contenderCrossedGuard.countDown();
                return result;
            });
            boolean crossed;
            try {
                assertThat(contenderStarted.await(3, TimeUnit.SECONDS)).isTrue();
                crossed = contenderCrossedGuard.await(700, TimeUnit.MILLISECONDS);
            } finally {
                releaseFirst.countDown();
            }
            String firstOutcome = first.get(10, TimeUnit.SECONDS);
            String secondOutcome = second.get(10, TimeUnit.SECONDS);
            long committed = db.queryForObject(
                    "SELECT COUNT(*) FROM portfolio_tool_effect WHERE card_id=?", Long.class, actionId);
            var status = actions.findById(actionId).orElseThrow().getStatus();
            System.out.printf(Locale.ROOT, "APPROVAL,%s,%s,%s,%d,%d,%s,%s%n",
                    reject ? "approve-reject" : "approve-approve", firstOutcome, secondOutcome, calls.get(),
                    committed, status, crossed);
            assertThat(firstOutcome).isEqualTo("APPROVED");
            assertThat(secondOutcome).isEqualTo("REJECTED_BY_STATE");
            assertThat(crossed).isFalse();
            assertThat(calls).hasValue(1);
            assertThat(committed).isEqualTo(1);
            assertThat(status).isEqualTo(PendingActionStatus.COMPLETED);
        }
    }

    private String attempt(boolean reject) {
        try {
            if (reject) {
                store.recordUserRejection(userId, actionId);
                return "USER_REJECTED";
            }
            store.apply(userId, actionId, null);
            return "APPROVED";
        } catch (BusinessException failure) {
            return "REJECTED_BY_STATE";
        }
    }
}
