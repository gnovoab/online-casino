package com.gnovoab.casino.slot.web;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Minimal service-info probe proving the Spring MVC stack without exposing game state. */
@RestController
@RequestMapping("/v1/slots")
public class ServiceInfoController {

  static final String SERVICE_NAME = "slot-engine";
  static final String API_VERSION = "v1";

  @GetMapping("/info")
  public ServiceInfoResponse info() {
    return new ServiceInfoResponse(SERVICE_NAME, API_VERSION);
  }
}
