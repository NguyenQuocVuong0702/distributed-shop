package com.distributedshop.inventory.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class TokenRegistry {
    public record Identity(String principal, String authority, String customerId) { }
    private final byte[] digest;
    public TokenRegistry(@Value("${ORDER_TO_INVENTORY_TOKEN_SHA256:}") String configured) {
        if (!configured.matches("[a-fA-F0-9]{64}")) {
            throw new IllegalStateException("Thiếu hoặc sai cấu hình SHA-256 credential bắt buộc.");
        }
        digest = HexFormat.of().parseHex(configured);
    }
    public Identity authenticate(String token) {
        return MessageDigest.isEqual(digest, sha256(token))
                ? new Identity("service:order", "service:order", null) : null;
    }
    public static byte[] sha256(String value) {
        try { return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException("SHA-256 unavailable"); }
    }
}
