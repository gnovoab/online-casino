package com.gnovoab.virtualsports.football.engine.snapshot.security;

import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Loads and fail-fast validates Snapshot reader public keys (PEM SPKI, >= 2048-bit RSA, no private
 * key). Supplied keys are validated even when the Snapshot API is disabled; only the requirement to
 * configure readers and keys is lifted, and a disabled API loads no keys.
 */
public final class SnapshotReaderKeyLoader {

  public static final int MIN_RSA_BITS = 2048;

  private SnapshotReaderKeyLoader() {}

  public static Map<String, SnapshotReaderVerifier.ReaderKeySet> load(
      SnapshotProperties properties) {
    boolean enabled = properties.enabled();
    Map<String, SnapshotProperties.Reader> configured = properties.readers();
    if (enabled && configured.isEmpty()) {
      throw new IllegalStateException("engine.snapshot.readers must be configured when enabled");
    }
    Map<String, SnapshotReaderVerifier.ReaderKeySet> readers = new LinkedHashMap<>();
    for (Map.Entry<String, SnapshotProperties.Reader> entry : configured.entrySet()) {
      String readerId = entry.getKey();
      SnapshotProperties.Reader reader = entry.getValue();
      if (readerId == null || readerId.isBlank()) {
        throw new IllegalStateException("Snapshot reader id must not be blank");
      }
      Map<String, RSAPublicKey> keys =
          parseKeyMap(readerId, reader.publicKeys() == null ? "" : reader.publicKeys());
      if (enabled && reader.enabled() && keys.isEmpty()) {
        throw new IllegalStateException(
            "Enabled snapshot reader " + readerId + " has no configured public keys");
      }
      readers.put(readerId, new SnapshotReaderVerifier.ReaderKeySet(reader.enabled(), keys));
    }
    return enabled ? Map.copyOf(readers) : Map.of();
  }

  static Map<String, RSAPublicKey> parseKeyMap(String readerId, String publicKeysJson) {
    if (publicKeysJson.isBlank()) {
      return Map.of();
    }
    if (publicKeysJson.contains("PRIVATE KEY")) {
      throw new IllegalStateException("Snapshot reader keys must be public keys only");
    }
    JsonMapper strictMapper =
        JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
    JsonNode node;
    try {
      node = strictMapper.readTree(publicKeysJson);
    } catch (RuntimeException ex) {
      throw new IllegalStateException(
          "Snapshot reader " + readerId + " public-keys is not valid JSON", ex);
    }
    if (node == null || !node.isObject() || node.isEmpty()) {
      throw new IllegalStateException(
          "Snapshot reader " + readerId + " public-keys must be a non-empty kid-to-PEM map");
    }
    Map<String, RSAPublicKey> keys = new LinkedHashMap<>();
    for (Map.Entry<String, JsonNode> field : node.properties()) {
      String kid = field.getKey();
      JsonNode value = field.getValue();
      if (kid == null || kid.isBlank() || value == null || !value.isString()) {
        throw new IllegalStateException(
            "Snapshot reader " + readerId + " public-keys must map non-blank kid to PEM string");
      }
      keys.put(kid, parsePublicKey(readerId, kid, value.stringValue()));
    }
    return Map.copyOf(keys);
  }

  static RSAPublicKey parsePublicKey(String readerId, String kid, String pem) {
    if (!pem.contains("-----BEGIN PUBLIC KEY-----") || !pem.contains("-----END PUBLIC KEY-----")) {
      throw new IllegalStateException(
          "Snapshot reader " + readerId + " kid " + kid + " is not a PEM public key");
    }
    String base64 =
        pem.replace("-----BEGIN PUBLIC KEY-----", "")
            .replace("-----END PUBLIC KEY-----", "")
            .replaceAll("\\s", "");
    try {
      byte[] der = Base64.getDecoder().decode(base64);
      PublicKey key = KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));
      if (!(key instanceof RSAPublicKey rsaKey)) {
        throw new IllegalStateException("Snapshot reader key must be RSA");
      }
      if (rsaKey.getModulus().bitLength() < MIN_RSA_BITS) {
        throw new IllegalStateException(
            "Snapshot reader RSA key must be at least " + MIN_RSA_BITS + " bits");
      }
      return rsaKey;
    } catch (IllegalArgumentException | GeneralSecurityException ex) {
      throw new IllegalStateException(
          "Snapshot reader " + readerId + " kid " + kid + " public key is invalid", ex);
    }
  }
}
