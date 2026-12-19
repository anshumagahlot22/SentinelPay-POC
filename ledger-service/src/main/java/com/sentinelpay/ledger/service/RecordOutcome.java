package com.sentinelpay.ledger.service;

/** What happened to one consumed event. */
public enum RecordOutcome {
    /** A new ledger entry was appended. */
    RECORDED,
    /** The eventId was already in the ledger: a redelivery, safely ignored. */
    DUPLICATE,
    /** The event moves no money (declined, failed), so the ledger has nothing to record. */
    IGNORED
}
