package com.projectalice.backend.ai.infrastructure.openai;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class OpenAiFailureMapperTest {

    @Test
    void allowsKnownProviderCodesAndRedactsUnknownValues() {
        assertEquals("invalid_api_key", OpenAiFailureMapper.safeProviderErrorCode("invalid_api_key"));
        assertEquals("rate_limit_exceeded", OpenAiFailureMapper.safeProviderErrorCode("rate_limit_exceeded"));
        assertEquals("UNKNOWN", OpenAiFailureMapper.safeProviderErrorCode("unexpected.provider.code"));
        assertEquals("UNKNOWN", OpenAiFailureMapper.safeProviderErrorCode("sk-proj-secret-looking-value"));
        assertEquals("UNKNOWN", OpenAiFailureMapper.safeProviderErrorCode(null));
    }
}
