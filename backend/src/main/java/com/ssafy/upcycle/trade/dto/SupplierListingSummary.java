package com.ssafy.upcycle.trade.dto;

/** 판매자 한 명의 상태별 판매글 수와 현재 판매 가능 수량(g). */
public record SupplierListingSummary(
        long onSale, long soldOut, long canceled, long unrecorded, long availableGram) {}
