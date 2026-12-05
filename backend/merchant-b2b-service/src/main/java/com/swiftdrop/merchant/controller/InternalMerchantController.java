package com.swiftdrop.merchant.controller;

import com.swiftdrop.contracts.dto.ApiResponse;
import com.swiftdrop.merchant.dto.InternalMerchantName;
import com.swiftdrop.merchant.service.MerchantAccountService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Service-to-service only: dispatch-assignment-service reads a shop's name so the dispatcher sees it before the
 * shop presses Ready. Never routed by the gateway (it blocks every {@code /internal/} path).
 */
@RestController
@RequestMapping("/internal/v1/merchants")
@Tag(name = "Internal Merchant", description = "Service-to-service endpoints. Trusted network only.")
public class InternalMerchantController {

    private final MerchantAccountService merchantAccountService;

    public InternalMerchantController(MerchantAccountService merchantAccountService) {
        this.merchantAccountService = merchantAccountService;
    }

    @GetMapping("/{merchantId}/name")
    @Operation(summary = "The shop's business name", description = "Only the id and the name. Unknown merchant: 404.")
    public ApiResponse<InternalMerchantName> name(@PathVariable UUID merchantId) {
        var merchant = merchantAccountService.getMerchantById(merchantId);
        return ApiResponse.success(new InternalMerchantName(merchant.merchantId(), merchant.businessName()), "Merchant name");
    }
}
