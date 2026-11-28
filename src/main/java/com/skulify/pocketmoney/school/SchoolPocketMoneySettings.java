package com.skulify.pocketmoney.school;

import java.math.BigDecimal;

/** Resolved Pocket Money settings for a school, with property defaults applied. */
public record SchoolPocketMoneySettings(
        BigDecimal topupFeePercent,
        long offlineCap,
        int refundWindowMinutes,
        long dailyCashLimit,
        String currency) {
}
