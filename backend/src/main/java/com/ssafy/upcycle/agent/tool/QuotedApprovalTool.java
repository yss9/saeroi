package com.ssafy.upcycle.agent.tool;

import com.fasterxml.jackson.databind.JsonNode;

/** Approval content whose terms must be obtained together from an authoritative quote. */
public interface QuotedApprovalTool extends AgentTool {
    record Card(String summary, String payloadJson) {}

    Card quoteCard(AgentToolContext context, JsonNode arguments);
}
