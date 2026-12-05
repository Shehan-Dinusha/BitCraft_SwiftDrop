package com.swiftdrop.dispatch.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.swiftdrop.contracts.dto.ApiResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.Optional;
import java.util.UUID;

/**
 * Asks the merchant service for a shop's name, so the dispatcher sees it before the shop presses Ready. Best effort:
 * any failure is "unknown", the parcel still enters the queue, and Ready fills the name in later.
 */
@Component
public class MerchantNameClient {

    private static final Logger log = LoggerFactory.getLogger(MerchantNameClient.class);

    private final RestClient client;

    @Autowired
    public MerchantNameClient(RestClient.Builder builder, @Value("${swiftdrop.merchant-service-url}") String baseUrl) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(1000);
        factory.setReadTimeout(2000);
        this.client = builder.baseUrl(baseUrl).requestFactory(factory).build();
    }

    MerchantNameClient(RestClient client) {
        this.client = client;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record MerchantName(UUID merchantId, String businessName) {
    }

    public Optional<String> name(UUID merchantId) {
        if (merchantId == null) {
            return Optional.empty();
        }
        try {
            ApiResponse<MerchantName> body = client.get()
                    .uri("/internal/v1/merchants/{merchantId}/name", merchantId)
                    .retrieve()
                    .body(new ParameterizedTypeReference<ApiResponse<MerchantName>>() { });
            if (body != null && body.success() && body.data() != null && body.data().businessName() != null
                    && !body.data().businessName().isBlank()) {
                return Optional.of(body.data().businessName().trim());
            }
        } catch (RestClientException ex) {
            log.warn("Could not read the name of merchant {}: {}", merchantId, ex.getClass().getSimpleName());
        }
        return Optional.empty();
    }
}
