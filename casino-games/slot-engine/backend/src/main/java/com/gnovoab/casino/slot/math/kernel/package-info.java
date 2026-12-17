/**
 * Framework-free exact-integer slot math kernel. Consumes already-validated immutable records and
 * performs all payline/scatter evaluation using checked 64-bit integer arithmetic. This package
 * imports zero Spring, JPA, servlet, or Jackson types (ADR-SL-09, architecture §3/§11.3).
 */
package com.gnovoab.casino.slot.math.kernel;
