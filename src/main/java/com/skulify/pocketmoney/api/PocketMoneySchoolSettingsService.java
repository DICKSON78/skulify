package com.skulify.pocketmoney.api;

import com.skulify.pocketmoney.api.PocketMoneyApiDtos.SchoolSettingsResponse;
import com.skulify.pocketmoney.api.PocketMoneyApiDtos.UpdateSchoolSettingsRequest;
import com.skulify.pocketmoney.common.PocketMoneyErrorCode;
import com.skulify.pocketmoney.common.PocketMoneyException;
import com.skulify.pocketmoney.common.RequestHashes;
import com.skulify.pocketmoney.ledger.IdempotencyKeyRepository;
import com.skulify.pocketmoney.ledger.IdempotencyKeyService;
import com.skulify.pocketmoney.school.PmSchool;
import com.skulify.pocketmoney.school.PmSchoolRepository;
import com.skulify.pocketmoney.school.SchoolPocketMoneySettings;
import com.skulify.pocketmoney.school.SchoolPocketMoneySettingsResolver;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.example.school_wallet.common.error.Errors;
import org.example.school_wallet.common.tenant.SchoolContext;
import org.example.school_wallet.common.tenant.TenantContext;
import org.example.school_wallet.security.AuthenticatedUser;
import org.example.school_wallet.security.CurrentUser;
import org.example.school_wallet.security.ResourceAccessPolicy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class PocketMoneySchoolSettingsService {

    private static final String SCOPE = "SCHOOL_POCKET_SETTINGS";

    private final PmSchoolRepository schools;
    private final SchoolPocketMoneySettingsResolver resolver;
    private final IdempotencyKeyRepository idempotencyKeys;
    private final IdempotencyKeyService idempotencyKeyService;
    private final ResourceAccessPolicy accessPolicy;

    public PocketMoneySchoolSettingsService(
            PmSchoolRepository schools,
            SchoolPocketMoneySettingsResolver resolver,
            IdempotencyKeyRepository idempotencyKeys,
            IdempotencyKeyService idempotencyKeyService,
            ResourceAccessPolicy accessPolicy) {
        this.schools = schools;
        this.resolver = resolver;
        this.idempotencyKeys = idempotencyKeys;
        this.idempotencyKeyService = idempotencyKeyService;
        this.accessPolicy = accessPolicy;
    }

    @Transactional(readOnly = true)
    public SchoolSettingsResponse get(UUID tenantId) {
        AuthenticatedUser user = requireAdmin();
        UUID targetTenant = resolveTenant(tenantId, user);
        SchoolPocketMoneySettings settings = resolver.resolve(targetTenant);
        return toResponse(targetTenant, settings);
    }

    public SchoolSettingsResponse update(UUID tenantId, UpdateSchoolSettingsRequest request, String idempotencyKey) {
        AuthenticatedUser user = requireAdmin();
        requireKey(idempotencyKey);
        if (request == null) {
            throw Errors.badRequest("SETTINGS_REQUIRED", "School Pocket Money settings are required");
        }
        UUID targetTenant = resolveTenant(tenantId, user);
        validate(request);
        String fee = request.topupFeePercent() == null ? null : request.topupFeePercent().toPlainString();
        String hash = RequestHashes.forSchoolSettings(
                targetTenant,
                fee,
                request.offlineCap(),
                request.refundWindowMinutes(),
                request.dailyCashLimit(),
                request.currency(),
                user.id());

        var existing = idempotencyKeyService.find(idempotencyKey);
        if (existing.isPresent()) {
            idempotencyKeyService.verify(existing.get(), SCOPE, hash);
            return get(targetTenant);
        }

        PmSchool school = schools.findById(targetTenant).orElseGet(() -> {
            PmSchool created = new PmSchool();
            created.setTenantId(targetTenant);
            created.setCreatedAt(Instant.now());
            return created;
        });
        apply(school, request, resolver.resolve(targetTenant));
        school.setUpdatedAt(Instant.now());
        schools.save(school);
        idempotencyKeys.save(idempotencyKeyService.newKey(
                idempotencyKey, SCOPE, hash, targetTenant.toString()));
        return toResponse(targetTenant, resolver.resolve(targetTenant));
    }

    private void apply(PmSchool school, UpdateSchoolSettingsRequest request, SchoolPocketMoneySettings current) {
        school.setTopupFeePercent(request.topupFeePercent() == null ? current.topupFeePercent() : request.topupFeePercent());
        school.setOfflineCap(request.offlineCap() == null ? current.offlineCap() : request.offlineCap());
        school.setRefundWindowMinutes(request.refundWindowMinutes() == null
                ? current.refundWindowMinutes()
                : request.refundWindowMinutes());
        school.setDailyCashLimit(request.dailyCashLimit() == null ? current.dailyCashLimit() : request.dailyCashLimit());
        String currency = request.currency() == null || request.currency().isBlank()
                ? current.currency()
                : request.currency().trim().toUpperCase();
        school.setCurrency(currency);
    }

    private void validate(UpdateSchoolSettingsRequest request) {
        if (request.topupFeePercent() != null) {
            BigDecimal fee = request.topupFeePercent();
            if (fee.signum() < 0 || fee.compareTo(BigDecimal.ONE) > 0) {
                throw Errors.badRequest("INVALID_FEE", "Top-up fee percent must be between 0 and 1");
            }
        }
        if (request.offlineCap() != null && request.offlineCap() < 0) {
            throw Errors.badRequest("INVALID_LIMIT", "Offline cap cannot be negative");
        }
        if (request.refundWindowMinutes() != null && request.refundWindowMinutes() < 0) {
            throw Errors.badRequest("INVALID_LIMIT", "Refund window cannot be negative");
        }
        if (request.dailyCashLimit() != null && request.dailyCashLimit() < 0) {
            throw Errors.badRequest("INVALID_LIMIT", "Daily cash limit cannot be negative");
        }
    }

    private UUID resolveTenant(UUID tenantId, AuthenticatedUser user) {
        if (tenantId == null) {
            throw Errors.badRequest("TENANT_REQUIRED", "A tenant is required");
        }
        if (user.isSuperAdmin()) {
            if (TenantContext.SYSTEM_TENANT_ID.equals(tenantId)) {
                throw Errors.forbidden("SCHOOL_CONTEXT_REQUIRED", "Select a school to continue");
            }
            UUID selected = SchoolContext.require(user.tenantId(), true);
            if (!Objects.equals(selected, tenantId)) {
                throw Errors.forbidden("FORBIDDEN", "Record belongs to another school");
            }
            return selected;
        }
        UUID currentTenant = SchoolContext.require(user.tenantId(), false);
        if (!Objects.equals(currentTenant, tenantId)) {
            throw Errors.forbidden("FORBIDDEN", "Record belongs to another school");
        }
        return currentTenant;
    }

    private AuthenticatedUser requireAdmin() {
        AuthenticatedUser user = CurrentUser.get()
                .orElseThrow(() -> Errors.unauthorized("UNAUTHORIZED", "Authentication is required"));
        if (user.isSuperAdmin() || accessPolicy.isPrivileged(user)) {
            return user;
        }
        throw Errors.forbidden("FORBIDDEN", "Only school administrators can manage Pocket Money settings");
    }

    private void requireKey(String key) {
        if (key == null || key.isBlank()) {
            throw new PocketMoneyException(
                    PocketMoneyErrorCode.IDEMPOTENCY_REQUIRED, "An Idempotency-Key header is required");
        }
    }

    private SchoolSettingsResponse toResponse(UUID tenantId, SchoolPocketMoneySettings settings) {
        return new SchoolSettingsResponse(
                tenantId,
                settings.topupFeePercent(),
                settings.offlineCap(),
                settings.refundWindowMinutes(),
                settings.dailyCashLimit(),
                settings.currency());
    }
}
