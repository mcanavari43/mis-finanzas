package com.misfinanzas.expensetracker.admin;

import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/** How the admin pages print instants: minute precision, always in UTC and labelled as such. */
final class AdminDates {

    static final DateTimeFormatter FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);

    private AdminDates() {
    }
}
