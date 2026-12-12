package com.gnovoab.casino.wallet.service;

import java.util.UUID;

/** Narrow port exposed by the wallet module for atomic wallet provisioning during registration. */
public interface WalletProvisioningPort {

  UUID provisionWallet(UUID playerId);
}
