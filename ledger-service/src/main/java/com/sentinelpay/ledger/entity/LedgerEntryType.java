package com.sentinelpay.ledger.entity;

/** Kind of money movement. A charge is stored as a positive amount, a refund as a negative one. */
public enum LedgerEntryType {
    CHARGE,
    REFUND
}
