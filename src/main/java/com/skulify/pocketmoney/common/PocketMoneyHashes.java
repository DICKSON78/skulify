package com.skulify.pocketmoney.common;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.UUID;

/** Stable, non-reversible hashes for terminal identifiers and deterministic ids. */
public final class PocketMoneyHashes {

    private PocketMoneyHashes() {
    }

    /** Card UIDs and device keys are normalised before hashing so tap casing cannot vary. */
    public static String identifier(String value) {
        if (value == null || value.isBlank()) {
            throw new PocketMoneyException(
                    PocketMoneyErrorCode.INVALID_AMOUNT, "An identifier is required");
        }
        return sha256(value.trim().toUpperCase());
    }

    /** A non-reversible display label derived from the stored hash, never from the raw UID. */
    public static String maskedLabel(String uidHash) {
        String suffix = uidHash == null || uidHash.length() < 4
                ? "0000"
                : uidHash.substring(uidHash.length() - 4).toUpperCase(Locale.ROOT);
        return "CARD-****" + suffix;
    }

    /** SHA-256 of the exact bytes supplied, used for webhook payload fingerprints. */
    public static String rawSha256(String value) {
        return rawSha256((value == null ? "" : value).getBytes(StandardCharsets.UTF_8));
    }

    /** SHA-256 of exact bytes, safe for binary uploads. */
    public static String rawSha256(byte[] value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value);
            StringBuilder result = new StringBuilder(digest.length * 2);
            for (byte part : digest) {
                result.append(String.format("%02x", part));
            }
            return result.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    public static UUID deterministicId(String scope, String value) {
        return UUID.nameUUIDFromBytes((scope + "|" + value).getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(digest.length * 2);
            for (byte part : digest) {
                result.append(String.format("%02x", part));
            }
            return result.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
