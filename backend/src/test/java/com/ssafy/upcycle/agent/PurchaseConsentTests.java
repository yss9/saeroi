package com.ssafy.upcycle.agent;

import com.ssafy.upcycle.trade.TradeErrorCode;
import com.ssafy.upcycle.common.exception.BusinessException;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ssafy.upcycle.agent.entity.AgentConversation;
import com.ssafy.upcycle.agent.entity.AgentMessage;
import com.ssafy.upcycle.agent.entity.AgentPendingAction;
import com.ssafy.upcycle.agent.repository.AgentPendingActionRepository;
import com.ssafy.upcycle.agent.service.*;
import com.ssafy.upcycle.agent.service.llm.ToolCall;
import com.ssafy.upcycle.agent.tool.AgentToolArgumentException;
import com.ssafy.upcycle.agent.tool.AgentToolContext;
import com.ssafy.upcycle.agent.tool.trade.PurchaseMaterialTool;
import com.ssafy.upcycle.trade.dto.ListingResponse;
import com.ssafy.upcycle.trade.entity.ListingStatus;
import com.ssafy.upcycle.trade.repository.ListingSearchQueryRepository;
import com.ssafy.upcycle.trade.service.PaymentService;
import com.ssafy.upcycle.trade.service.TradeCommandService;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PurchaseConsentTests {
    private final ObjectMapper json = new ObjectMapper();
    private final AgentConversation conversation = mock(AgentConversation.class);
    private final AgentMessage message = mock(AgentMessage.class);
    private final ListingSearchQueryRepository listings = mock(ListingSearchQueryRepository.class);
    private final TradeCommandService trades = mock(TradeCommandService.class);
    private final PaymentService payments = mock(PaymentService.class);
    private final AgentPendingActionRepository cards = mock(AgentPendingActionRepository.class);
    private final AgentToolRegistry registry = mock(AgentToolRegistry.class);
    private final ConversationListings seen = mock(ConversationListings.class);
    private final PurchaseMaterialTool tool = new PurchaseMaterialTool(json, trades, payments, listings,
            seen, mock(CompanyNames.class));
    private final AgentToolExecutor executor = new AgentToolExecutor(registry, mock(OpenCards.class),
            cards, json, Clock.systemUTC());
    private final ListingResponse listing = mock(ListingResponse.class);
    private ObjectNode request;

    @BeforeEach
    void prepare() {
        when(conversation.getId()).thenReturn(3L);
        when(message.getId()).thenReturn(4L);
        when(registry.find(tool.name())).thenReturn(Optional.of(tool));
        when(seen.seen(3L)).thenReturn(List.of(21L));
        when(listing.pricePerKg()).thenReturn(3333L);
        when(listing.availableQuantity()).thenReturn(5000L);
        when(listing.status()).thenReturn(ListingStatus.ON_SALE);
        when(listing.materialName()).thenReturn("Sample");
        when(listings.findDetail(21L)).thenReturn(listing);
        when(cards.save(any(AgentPendingAction.class))).thenAnswer(call -> call.getArgument(0));
        request = json.createObjectNode().put("listingId", 21L).put("quantityGram", 1500L)
                .put("receiverName", "fixture").put("receiverPhone", "sample")
                .put("zipCode", "sample").put("address", "sample street");
    }

    private String propose() {
        return executor.execute(conversation, 2L, new ToolCall("sample", tool.name(), request.toString()),
                message, Duration.ofMinutes(5));
    }

    @Test
    void stableQuoteUsesOneReadForTheTitleAndDetails() throws Exception {
        assertThat(propose()).contains("AWAITING_USER_CONFIRMATION");
        var capture = ArgumentCaptor.forClass(AgentPendingAction.class);
        verify(cards).save(capture.capture());
        var saved = capture.getValue();
        assertThat(saved.getSummary()).contains("4,999");
        assertThat(json.readTree(saved.getPayloadJson()).path("totalPrice").longValue()).isEqualTo(4999);
        verifyNoInteractions(trades, payments);
        verify(listings, times(2)).findDetail(21L); // eligibility, then one price snapshot
    }

    @Test
    void onlyReviewedFieldsReachTheCard() throws Exception {
        assertThat(json.readTree(tool.parametersJsonSchema()).path("properties").has("summary")).isFalse();
        request.put("summary", "model description").put("fee", 77).put("grade", "sample-grade");
        propose();
        var capture = ArgumentCaptor.forClass(AgentPendingAction.class);
        verify(cards).save(capture.capture());
        var payload = json.readTree(capture.getValue().getPayloadJson());
        assertThat(payload.has("fee")).isFalse();
        assertThat(payload.has("grade")).isFalse();
        assertThat(payload.path("summary").asText()).isEqualTo(capture.getValue().getSummary());
        assertThat(payload.path("address").asText()).isEqualTo("sample street");
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing quote", "unavailable precheck", "fractional quantity"})
    void missingTermsCannotCreateACard(String scenario) {
        switch (scenario) {
            case "missing quote" -> when(listings.findDetail(21L)).thenReturn(listing, null);
            case "unavailable precheck" -> when(seen.seen(3L)).thenThrow(new IllegalStateException("offline"));
            case "fractional quantity" -> request.put("quantityGram", 1.5);
            default -> throw new AssertionError(scenario);
        }
        assertThat(propose()).contains("QUOTE_UNAVAILABLE");
        verifyNoInteractions(cards, trades, payments);
    }

    @Test
    void changedTermsStopBeforePaymentPreparation() {
        request.put("pricePerKg", 3333L).put("totalPrice", 4999L);
        when(trades.createAtApprovedPrice(eq(2L), any(), eq(3333L), eq(4999L)))
                .thenThrow(new BusinessException(
                        TradeErrorCode.TRADE_QUOTE_CHANGED));
        assertThatThrownBy(() -> tool.execute(new AgentToolContext(2L, conversation), request))
                .hasMessageContaining("새 견적");
        verifyNoInteractions(payments);
    }

    @Test
    void oldCardWithoutStoredTermsRequiresANewQuote() {
        assertThatThrownBy(() -> tool.execute(new AgentToolContext(2L, conversation), request))
                .isInstanceOf(AgentToolArgumentException.class);
        verifyNoInteractions(trades, payments);
    }
}
