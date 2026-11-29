package com.projectalice.backend.audit.infrastructure.persistence.dynamodb;

import com.projectalice.backend.audit.application.port.AuditRepository.OpaquePageCursor;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/** Encodes DynamoDB ExclusiveStartKey with its AttributeValue types intact. */
final class DynamoDbOpaquePageCursorCodec {
    private DynamoDbOpaquePageCursorCodec() {}

    static OpaquePageCursor encode(Map<String, AttributeValue> key) {
        if (key == null || key.isEmpty()) return null;
        Map<String, String> encoded = new LinkedHashMap<>();
        for (Map.Entry<String, AttributeValue> entry : key.entrySet()) {
            AttributeValue value = entry.getValue();
            if (value.s() != null) {
                encoded.put(entry.getKey() + "|S", value.s());
            } else if (value.n() != null) {
                encoded.put(entry.getKey() + "|N", value.n());
            } else if (value.b() != null) {
                encoded.put(entry.getKey() + "|B",
                        Base64.getEncoder().encodeToString(value.b().asByteArray()));
            } else {
                throw new IllegalArgumentException("Unsupported DynamoDB ExclusiveStartKey attribute type");
            }
        }
        String body = encoded.entrySet().stream()
                .map(entry -> java.util.HexFormat.of().formatHex(entry.getKey().getBytes(StandardCharsets.UTF_8))
                        + "="
                        + java.util.HexFormat.of().formatHex(entry.getValue().getBytes(StandardCharsets.UTF_8)))
                .reduce((left, right) -> left + "&" + right)
                .orElse("");
        return new OpaquePageCursor(Base64.getUrlEncoder().withoutPadding()
                .encodeToString(body.getBytes(StandardCharsets.UTF_8)));
    }

    static Map<String, AttributeValue> decode(OpaquePageCursor cursor) {
        if (cursor == null || cursor.value() == null || cursor.value().isBlank()) return null;
        try {
            String body = new String(Base64.getUrlDecoder().decode(cursor.value()), StandardCharsets.UTF_8);
            Map<String, AttributeValue> key = new LinkedHashMap<>();
            if (body.isBlank()) return key;
            for (String pair : body.split("&", -1)) {
                String[] parts = pair.split("=", 2);
                if (parts.length != 2) throw new IllegalArgumentException("Malformed page cursor");
                String encodedName = new String(java.util.HexFormat.of().parseHex(parts[0]), StandardCharsets.UTF_8);
                String encodedValue = new String(java.util.HexFormat.of().parseHex(parts[1]), StandardCharsets.UTF_8);
                int separator = encodedName.lastIndexOf('|');
                if (separator < 1) throw new IllegalArgumentException("Malformed page cursor key");
                String name = encodedName.substring(0, separator);
                String type = encodedName.substring(separator + 1);
                AttributeValue value = switch (type) {
                    case "S" -> AttributeValue.builder().s(encodedValue).build();
                    case "N" -> AttributeValue.builder().n(encodedValue).build();
                    case "B" -> AttributeValue.builder().b(SdkBytes.fromByteArray(
                            Base64.getDecoder().decode(encodedValue))).build();
                    default -> throw new IllegalArgumentException("Unsupported page cursor key type");
                };
                key.put(name, value);
            }
            return key;
        } catch (RuntimeException exception) {
            throw new IllegalArgumentException("Malformed opaque page cursor", exception);
        }
    }
}
