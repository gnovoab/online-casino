package com.gnovoab.casino.slot.web;

import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Temporary {@code dev}-only scaffold probe proving the Spring MVC stack without exposing game
 * state. This endpoint is outside the §6 public route contract and is not loaded outside {@code
 * dev}.
 */
@RestController
@RequestMapping("/v1/slots")
@Profile("dev")
public class ServiceInfoController {

  static final String SERVICE_NAME = "slot-engine";
  static final String API_VERSION = "v1";

  @GetMapping("/info")
  public ServiceInfoResponse info() {
    return new ServiceInfoResponse(SERVICE_NAME, API_VERSION);
  }
}
