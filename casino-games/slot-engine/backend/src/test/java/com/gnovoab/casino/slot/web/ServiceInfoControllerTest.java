package com.gnovoab.casino.slot.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("ServiceInfoController Unit Tests")
class ServiceInfoControllerTest {

  @Test
  @DisplayName("Returns the service name and API version")
  void returnsServiceInfo() {
    ServiceInfoController controller = new ServiceInfoController();

    ServiceInfoResponse response = controller.info();

    assertThat(response).isEqualTo(new ServiceInfoResponse("slot-engine", "v1"));
    assertThat(response.service()).isEqualTo("slot-engine");
    assertThat(response.apiVersion()).isEqualTo("v1");
  }
}
