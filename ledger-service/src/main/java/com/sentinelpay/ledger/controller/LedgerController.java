package com.sentinelpay.ledger.controller;

import com.sentinelpay.ledger.dto.LedgerEntryResponse;
import com.sentinelpay.ledger.dto.PageResponse;
import com.sentinelpay.ledger.service.LedgerService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Read API for the ledger. ADMIN only: the URL rule in {@code SecurityConfig} and the
 * {@link PreAuthorize} here both check it (defense in depth inside the service as well).
 */
@RestController
@RequestMapping("/api/v1/ledger")
@Validated
public class LedgerController {

    private final LedgerService ledgerService;

    public LedgerController(LedgerService ledgerService) {
        this.ledgerService = ledgerService;
    }

    /**
     * With {@code paymentId}: every entry of that payment, oldest first (one page).
     * Without it: all entries, newest first, paged.
     */
    @GetMapping("/entries")
    @PreAuthorize("hasRole('ADMIN')")
    public PageResponse<LedgerEntryResponse> entries(
            @RequestParam(required = false) UUID paymentId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        if (paymentId != null) {
            List<LedgerEntryResponse> entries = ledgerService.entriesForPayment(paymentId).stream()
                    .map(LedgerEntryResponse::from)
                    .toList();
            return PageResponse.from(new PageImpl<>(entries, PageRequest.of(0, Math.max(entries.size(), 1)), entries.size()));
        }
        PageRequest pageRequest = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "recordedAt", "entryId"));
        return PageResponse.from(ledgerService.allEntries(pageRequest).map(LedgerEntryResponse::from));
    }
}
