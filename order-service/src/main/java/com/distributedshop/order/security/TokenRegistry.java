package com.distributedshop.order.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class TokenRegistry {
    public record Identity(String principal, String authority, String customerId) { }
    private record Credential(byte[] digest, Identity identity) { }
    private final List<Credential> credentials;
    public TokenRegistry(@Value("${DEMO_CUSTOMER_A_TOKEN_SHA256:}") String a,
                         @Value("${DEMO_CUSTOMER_B_TOKEN_SHA256:}") String b,
                         @Value("${PAYMENT_TO_ORDER_TOKEN_SHA256:}") String order) {
        byte[] da = configuredDigest(a), db = configuredDigest(b), ds = configuredDigest(order);
        if (MessageDigest.isEqual(da, db) || MessageDigest.isEqual(da, ds) || MessageDigest.isEqual(db, ds)) {
            throw new IllegalStateException("Cấu hình credential phải riêng biệt giữa các principal.");
        }
        credentials = List.of(
                new Credential(da, new Identity("customer:demo-a", "ROLE_CUSTOMER", "55555555-5555-4555-8555-555555555555")),
                new Credential(db, new Identity("customer:demo-b", "ROLE_CUSTOMER", "55555555-5555-4555-8555-555555555556")),
                new Credential(ds, new Identity("service:payment", "service:payment", null)));
    }
    private static byte[] configuredDigest(String value) {
        if (value == null || !value.matches("[a-fA-F0-9]{64}")) {
            throw new IllegalStateException("Thiếu hoặc sai cấu hình SHA-256 credential bắt buộc.");
        }
        return HexFormat.of().parseHex(value);
    }
    public Identity authenticate(String token) {
        byte[] actual = sha256(token);
        Identity matched = null;
        for (Credential credential : credentials) {
            if (MessageDigest.isEqual(actual, credential.digest())) matched = credential.identity();
        }
        return matched;
    }
    public static byte[] sha256(String value) {
        try { return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException("SHA-256 unavailable"); }
    }
}
