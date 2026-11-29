package com.projectalice.backend.audit.infrastructure.persistence.dynamodb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;

import com.projectalice.backend.audit.application.port.AuditRepository.OpaquePageCursor;
import software.amazon.awssdk.core.SdkBytes;
import java.util.Map;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

class DynamoDbOpaquePageCursorCodecTest {
    @Test
    void encodesAndDecodesAllSupportedKeyTypes() {
        Map<String, AttributeValue> key = Map.of(
                "pk", AttributeValue.builder().s("OUTBOX#AUDIT#SHARD#01").build(),
                "sequence", AttributeValue.builder().n("123").build(),
                "binary", AttributeValue.builder().b(SdkBytes.fromByteArray(new byte[]{1, 2, 3})).build());

        OpaquePageCursor cursor = DynamoDbOpaquePageCursorCodec.encode(key);
        assertNotNull(cursor);
        Map<String, AttributeValue> restored = DynamoDbOpaquePageCursorCodec.decode(cursor);

        assertEquals("OUTBOX#AUDIT#SHARD#01", restored.get("pk").s());
        assertEquals("123", restored.get("sequence").n());
        assertArrayEquals(new byte[]{1, 2, 3}, restored.get("binary").b().asByteArray());
    }

    @Test
    void emptyKeyHasNoCursorAndMalformedCursorIsRejected() {
        assertNull(DynamoDbOpaquePageCursorCodec.encode(Map.of()));
        assertNull(DynamoDbOpaquePageCursorCodec.decode(null));
        assertThrows(IllegalArgumentException.class,
                () -> DynamoDbOpaquePageCursorCodec.decode(new OpaquePageCursor("not-a-valid-cursor")));
    }
}
