package com.skulify.pocketmoney.api;

import com.skulify.pocketmoney.api.PocketMoneyApiDtos.SchoolSettingsResponse;
import com.skulify.pocketmoney.api.PocketMoneyApiDtos.UpdateSchoolSettingsRequest;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/pocket-money/schools")
public class PocketMoneySchoolSettingsController {

    private final PocketMoneySchoolSettingsService service;

    public PocketMoneySchoolSettingsController(PocketMoneySchoolSettingsService service) {
        this.service = service;
    }

    @GetMapping("/{tenantId}/settings")
    public SchoolSettingsResponse get(@PathVariable UUID tenantId) {
        return service.get(tenantId);
    }

    @PutMapping("/{tenantId}/settings")
    public SchoolSettingsResponse update(
            @PathVariable UUID tenantId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody UpdateSchoolSettingsRequest request) {
        return service.update(tenantId, request, idempotencyKey);
    }
}
