package com.gnovoab.casino.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

@DisplayName("JwksController Slice Tests (AC-WG-13, TM-M2)")
class JwksControllerWebMvcTest {

  private static final String CACHE_CONTROL = "public, max-age=300, stale-while-revalidate=60";

  private MockMvc mockMvc;
  private JwtService jwtService;

  @BeforeEach
  void setUp() {
    jwtService =
        new JwtService(
            new JwtProperties(null, null, 0, 0, null, null, true, null),
            Clock.fixed(Instant.parse("2026-12-16T10:00:00Z"), ZoneOffset.UTC));
    mockMvc = MockMvcBuilders.standaloneSetup(new JwksController(jwtService)).build();
  }

  @Test
  @DisplayName("GET /.well-known/jwks.json returns 200 with ETag, cache headers and public JWK")
  void getJwksReturnsPublicKeyWithCacheHeaders() throws Exception {
    mockMvc
        .perform(get("/.well-known/jwks.json"))
        .andExpect(status().isOk())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
        .andExpect(header().string(HttpHeaders.ETAG, "\"" + jwtService.getKid() + "\""))
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, CACHE_CONTROL))
        .andExpect(jsonPath("$.keys.length()").value(1))
        .andExpect(jsonPath("$.keys[0].kty").value("RSA"))
        .andExpect(jsonPath("$.keys[0].use").value("sig"))
        .andExpect(jsonPath("$.keys[0].alg").value("RS256"))
        .andExpect(jsonPath("$.keys[0].kid").value(jwtService.getKid()))
        .andExpect(jsonPath("$.keys[0].n").isNotEmpty())
        .andExpect(jsonPath("$.keys[0].e").value("AQAB"))
        .andExpect(jsonPath("$.keys[0].d").doesNotExist())
        .andExpect(jsonPath("$.keys[0].p").doesNotExist())
        .andExpect(jsonPath("$.keys[0].q").doesNotExist())
        .andExpect(jsonPath("$.keys[0].dp").doesNotExist())
        .andExpect(jsonPath("$.keys[0].dq").doesNotExist())
        .andExpect(jsonPath("$.keys[0].qi").doesNotExist());
  }

  @Test
  @DisplayName(
      "Conditional GET with matching If-None-Match returns 304 with ETag and cache headers")
  void conditionalGetReturnsNotModified() throws Exception {
    String etag = jwtService.getJwksETag();
    for (String headerValue : new String[] {etag, "W/" + etag, "\"other\", " + etag, "*"}) {
      MvcResult result =
          mockMvc
              .perform(get("/.well-known/jwks.json").header(HttpHeaders.IF_NONE_MATCH, headerValue))
              .andExpect(status().isNotModified())
              .andExpect(header().string(HttpHeaders.ETAG, etag))
              .andExpect(header().string(HttpHeaders.CACHE_CONTROL, CACHE_CONTROL))
              .andReturn();
      assertThat(result.getResponse().getContentAsString()).isEmpty();
    }
  }

  @Test
  @DisplayName("Conditional GET with non-matching If-None-Match returns the full JWK Set")
  void nonMatchingIfNoneMatchReturns200() throws Exception {
    mockMvc
        .perform(
            get("/.well-known/jwks.json").header(HttpHeaders.IF_NONE_MATCH, "\"someone-else\""))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.keys[0].kid").value(jwtService.getKid()));
  }

  @Test
  @DisplayName("POST /.well-known/jwks.json is not mapped (405) at MVC layer")
  void postIsNotAllowedByController() throws Exception {
    mockMvc
        .perform(post("/.well-known/jwks.json").contentType(MediaType.APPLICATION_JSON))
        .andExpect(status().isMethodNotAllowed());
  }
}
