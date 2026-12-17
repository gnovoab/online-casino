package com.gnovoab.virtualsports.football.sportsbook.shared;

import static org.assertj.core.api.Assertions.assertThat;

import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookApiException.FieldError;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("SportsbookApiException factories and accessors")
@SuppressWarnings("NullAway")
class SportsbookApiExceptionTest {

  @Test
  @DisplayName("constructors preserve error code, detail, and immutable field errors")
  void constructorsPreserveFields() {
    SportsbookApiException defaultDetail =
        new SportsbookApiException(SportsbookErrorCode.MATCH_NOT_FOUND);
    assertThat(defaultDetail.errorCode()).isEqualTo(SportsbookErrorCode.MATCH_NOT_FOUND);
    assertThat(defaultDetail.detail()).isEqualTo(SportsbookErrorCode.MATCH_NOT_FOUND.detail());
    assertThat(defaultDetail.fieldErrors()).isEmpty();

    SportsbookApiException custom =
        new SportsbookApiException(SportsbookErrorCode.VALIDATION_ERROR, "x");
    assertThat(custom.detail()).isEqualTo("x");
    assertThat(custom.fieldErrors()).isEmpty();

    SportsbookApiException explicit =
        new SportsbookApiException(
            SportsbookErrorCode.VALIDATION_ERROR, "d", List.of(new FieldError("f", "m")));
    assertThat(explicit.fieldErrors()).containsExactly(new FieldError("f", "m"));
  }

  @Test
  @DisplayName("validation factories attach field errors and tolerate null list")
  void validationFactoriesAttachFieldErrors() {
    SportsbookApiException field = SportsbookApiException.validation("stake", "bad");
    assertThat(field.errorCode()).isEqualTo(SportsbookErrorCode.VALIDATION_ERROR);
    assertThat(field.fieldErrors()).containsExactly(new FieldError("stake", "bad"));

    SportsbookApiException nullList = SportsbookApiException.validationWithDetail("detail", null);
    assertThat(nullList.detail()).isEqualTo("detail");
    assertThat(nullList.fieldErrors()).isEmpty();

    SportsbookApiException list =
        SportsbookApiException.validationWithDetail("detail", List.of(new FieldError("a", "b")));
    assertThat(list.fieldErrors()).containsExactly(new FieldError("a", "b"));
  }
}
