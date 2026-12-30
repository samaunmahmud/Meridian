package com.meridian.backend.settlement;

/** Where a trade settles, which is what decides its cycle. */
public enum SettlementVenue {
    /** US equities: the NYSE/Nasdaq depository (DTC). */
    US,
    /** UK, EU and Swiss equities, which move to T+1 together on 11 October 2027. */
    UK_EU,
    /** Crypto: settles on confirmation, so T+0. */
    CRYPTO
}
