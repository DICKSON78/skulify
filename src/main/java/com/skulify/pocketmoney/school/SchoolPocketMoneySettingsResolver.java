package com.skulify.pocketmoney.school;

import com.skulify.pocketmoney.PocketMoneyProperties;
import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Resolves per-school Pocket Money settings with fallback to global properties. */
@Component
public class SchoolPocketMoneySettingsResolver {

    private final PmSchoolRepository schools;
    private final PocketMoneyProperties properties;

    public SchoolPocketMoneySettingsResolver(PmSchoolRepository schools, PocketMoneyProperties properties) {
        this.schools = schools;
        this.properties = properties;
    }

    @Transactional(readOnly = true)
    public SchoolPocketMoneySettings resolve(UUID tenantId) {
        if (tenantId == null) {
            return defaults();
        }
        return schools.findById(tenantId).map(this::fromSchool).orElseGet(this::defaults);
    }

    private SchoolPocketMoneySettings fromSchool(PmSchool school) {
        BigDecimal fee = school.getTopupFeePercent() == null
                ? defaultFee()
                : school.getTopupFeePercent();
        long offlineCap = school.getOfflineCap() < 0 ? properties.getOfflineCap() : school.getOfflineCap();
        int refundWindow = school.getRefundWindowMinutes() < 0
                ? properties.getRefundWindowMinutes()
                : school.getRefundWindowMinutes();
        long dailyCashLimit = school.getDailyCashLimit() < 0
                ? properties.getDailyCashLimit()
                : school.getDailyCashLimit();
        String currency = school.getCurrency() == null || school.getCurrency().isBlank()
                ? "TZS"
                : school.getCurrency();
        return new SchoolPocketMoneySettings(fee, offlineCap, refundWindow, dailyCashLimit, currency);
    }

    private SchoolPocketMoneySettings defaults() {
        return new SchoolPocketMoneySettings(
                defaultFee(),
                properties.getOfflineCap(),
                properties.getRefundWindowMinutes(),
                properties.getDailyCashLimit(),
                "TZS");
    }

    private BigDecimal defaultFee() {
        BigDecimal fee = properties.getTopupFeePercent();
        return fee == null ? BigDecimal.ZERO : fee;
    }
}
