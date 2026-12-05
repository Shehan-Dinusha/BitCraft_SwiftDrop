package com.swiftdrop.merchant.controller;

import com.swiftdrop.contracts.enums.SriLankanDistrict;
import com.swiftdrop.merchant.dto.MerchantAccountResponse;
import com.swiftdrop.merchant.exception.MerchantNotFoundException;
import com.swiftdrop.merchant.service.MerchantAccountService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.UUID;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(InternalMerchantController.class)
class InternalMerchantControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private MerchantAccountService merchantAccountService;

    @Test
    @DisplayName("Returns only the shop's id and business name")
    void name() throws Exception {
        UUID merchantId = UUID.randomUUID();
        when(merchantAccountService.getMerchantById(merchantId)).thenReturn(new MerchantAccountResponse(merchantId,
                "Lagoon Catch Exports", "owner@lagoon.lk", "+94771234567", "12 Beach Rd, Negombo",
                SriLankanDistrict.GAMPAHA, "APPROVED", Instant.now()));

        mockMvc.perform(get("/internal/v1/merchants/{id}/name", merchantId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.merchantId").value(merchantId.toString()))
                .andExpect(jsonPath("$.data.businessName").value("Lagoon Catch Exports"))
                .andExpect(jsonPath("$.data.contactEmail").doesNotExist());
    }

    @Test
    @DisplayName("An unknown merchant is 404")
    void unknown() throws Exception {
        UUID merchantId = UUID.randomUUID();
        when(merchantAccountService.getMerchantById(merchantId))
                .thenThrow(new MerchantNotFoundException("Merchant not found: " + merchantId));

        mockMvc.perform(get("/internal/v1/merchants/{id}/name", merchantId)).andExpect(status().isNotFound());
    }
}
