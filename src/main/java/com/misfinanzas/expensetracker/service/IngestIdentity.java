package com.misfinanzas.expensetracker.service;

import java.time.ZoneId;
import java.util.Locale;

/**
 * Who an authenticated ingest request is: the owner, the token used, and the language and zone snapshotted on the
 * token when it was created (the zone already falls back to the application default when the stored one no longer
 * parses).
 */
public record IngestIdentity(long userId, long tokenId, Locale lang, ZoneId zone) {
}
