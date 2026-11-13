package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.security.IngestAuthentication;
import com.misfinanzas.expensetracker.service.ExpenseIngestService;
import com.misfinanzas.expensetracker.service.IngestResult;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.security.Principal;
import java.time.LocalDate;

/**
 * The endpoint a phone shortcut calls to file an expense: {@code POST /api/ingest/expenses} with a JSON body and
 * {@code Authorization: Bearer <token>} (spec R10, R13). The caller is the token's owner and nobody else: the body
 * cannot name another user or account. 201 when the expense was created, 200 when the same expense was already
 * there (a repeated {@code Idempotency-Key}, or the same one a moment ago). Failures are answered by
 * {@link IngestErrorResolver}.
 *
 * <p>The body is taken as text and read by {@link IngestRequestReader}, which keeps the amount exactly as written.
 */
@RestController
public class IngestController {

    public static final String PATH = "/api/ingest/expenses";

    /** What a client needs to confirm the expense: the stored values, not an echo of the request. */
    public record IngestResponse(long id, BigDecimal amount, String currency, LocalDate date) {
    }

    private final IngestRequestReader reader;
    private final ExpenseIngestService service;

    public IngestController(IngestRequestReader reader, ExpenseIngestService service) {
        this.reader = reader;
        this.service = service;
    }

    @PostMapping(path = PATH, consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<IngestResponse> create(@RequestBody String body,
                                                 @RequestHeader(value = "Idempotency-Key", required = false)
                                                 String idempotencyKey,
                                                 Principal caller) {
        IngestAuthentication authentication = (IngestAuthentication) caller;
        IngestResult result = service.ingest(authentication.identity(), reader.read(body, idempotencyKey));
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(new IngestResponse(result.id(), result.amount(), result.currency(), result.date()));
    }
}
