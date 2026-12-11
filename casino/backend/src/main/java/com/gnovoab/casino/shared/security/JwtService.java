package com.gnovoab.casino.shared.security;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class JwtService {

  private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();
  private static final Base64.Decoder URL_DECODER = Base64.getUrlDecoder();
  private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

  private final JwtProperties properties;
  private final Clock clock;
  private final ObjectMapper objectMapper = new ObjectMapper();
  private final PrivateKey privateKey;
  private final PublicKey publicKey;

  public JwtService(JwtProperties properties, Clock clock) {
    this.properties = properties;
    this.clock = clock;
    KeyPair keyPair = loadOrGenerateKeyPair(properties);
    this.privateKey = keyPair.getPrivate();
    this.publicKey = keyPair.getPublic();
  }

  public String issueAccessToken(UUID playerId, String username) {
    Instant now = clock.instant();
    Instant exp = now.plusSeconds(properties.effectiveAccessTokenTtlSeconds());

    Map<String, Object> header = Map.of("alg", "RS256", "typ", "JWT");
    Map<String, Object> claims = new LinkedHashMap<>();
    claims.put("iss", properties.effectiveIssuer());
    claims.put("aud", properties.effectiveAudience());
    claims.put("sub", playerId.toString());
    claims.put("username", username);
    claims.put("iat", now.getEpochSecond());
    claims.put("exp", exp.getEpochSecond());
    claims.put("jti", UUID.randomUUID().toString());

    try {
      String encodedHeader = URL_ENCODER.encodeToString(objectMapper.writeValueAsBytes(header));
      String encodedPayload = URL_ENCODER.encodeToString(objectMapper.writeValueAsBytes(claims));
      String signingInput = encodedHeader + "." + encodedPayload;

      Signature signer = Signature.getInstance("SHA256withRSA");
      signer.initSign(privateKey);
      signer.update(signingInput.getBytes(StandardCharsets.UTF_8));
      String encodedSignature = URL_ENCODER.encodeToString(signer.sign());
      return signingInput + "." + encodedSignature;
    } catch (Exception ex) {
      throw new IllegalStateException("Failed to sign RS256 access token", ex);
    }
  }

  public Optional<AuthenticatedPlayer> verifyAccessToken(String token) {
    String[] parts = token.split("\\.", -1);
    if (parts.length != 3) {
      return Optional.empty();
    }
    try {
      Map<String, Object> header = objectMapper.readValue(URL_DECODER.decode(parts[0]), MAP_TYPE);
      if (!"RS256".equals(header.get("alg"))) {
        return Optional.empty();
      }

      String signingInput = parts[0] + "." + parts[1];
      byte[] signatureBytes = URL_DECODER.decode(parts[2]);

      Signature verifier = Signature.getInstance("SHA256withRSA");
      verifier.initVerify(publicKey);
      verifier.update(signingInput.getBytes(StandardCharsets.UTF_8));
      if (!verifier.verify(signatureBytes)) {
        return Optional.empty();
      }

      Map<String, Object> claims = objectMapper.readValue(URL_DECODER.decode(parts[1]), MAP_TYPE);
      if (!properties.effectiveIssuer().equals(claims.get("iss"))
          || !properties.effectiveAudience().equals(claims.get("aud"))) {
        return Optional.empty();
      }

      Object expObj = claims.get("exp");
      if (!(expObj instanceof Number expNum)) {
        return Optional.empty();
      }
      if (clock.instant().getEpochSecond() >= expNum.longValue()) {
        return Optional.empty();
      }

      Object subObj = claims.get("sub");
      Object usernameObj = claims.get("username");
      if (!(subObj instanceof String sub) || !(usernameObj instanceof String username)) {
        return Optional.empty();
      }
      return Optional.of(new AuthenticatedPlayer(UUID.fromString(sub), username));
    } catch (Exception ex) {
      return Optional.empty();
    }
  }

  public long accessTokenTtlSeconds() {
    return properties.effectiveAccessTokenTtlSeconds();
  }

  public long refreshTokenTtlDays() {
    return properties.effectiveRefreshTokenTtlDays();
  }

  private static KeyPair loadOrGenerateKeyPair(JwtProperties props) {
    String privPem = props.privateKeyPem();
    String pubPem = props.publicKeyPem();
    if (privPem != null && !privPem.isBlank() && pubPem != null && !pubPem.isBlank()) {
      try {
        KeyFactory kf = KeyFactory.getInstance("RSA");
        PrivateKey priv = kf.generatePrivate(new PKCS8EncodedKeySpec(decodePem(privPem)));
        PublicKey pub = kf.generatePublic(new X509EncodedKeySpec(decodePem(pubPem)));
        return new KeyPair(pub, priv);
      } catch (GeneralSecurityException ex) {
        throw new IllegalStateException("Invalid RSA PEM key configuration", ex);
      }
    }
    if (!props.allowEphemeralKeys()) {
      throw new IllegalStateException(
          "JWT_PRIVATE_KEY_PEM and JWT_PUBLIC_KEY_PEM are required outside the dev profile");
    }
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(2048);
      return generator.generateKeyPair();
    } catch (GeneralSecurityException ex) {
      throw new IllegalStateException("Unable to generate ephemeral RSA key pair", ex);
    }
  }

  private static byte[] decodePem(String pem) {
    String stripped =
        pem.replaceAll("-----BEGIN [A-Z ]+-----", "")
            .replaceAll("-----END [A-Z ]+-----", "")
            .replaceAll("\\s+", "");
    return Base64.getDecoder().decode(stripped);
  }
}
