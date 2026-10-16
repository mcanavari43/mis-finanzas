package com.misfinanzas.expensetracker.admin;

import java.util.Optional;

/** How an admin handed an invitation on: the WhatsApp button, the mail button or the phone's share sheet. */
public enum ShareChannel {
    WHATSAPP,
    EMAIL,
    SHARE;

    /** The channel named exactly like a constant (as the page sends it); empty for anything else, null included. */
    public static Optional<ShareChannel> parse(String value) {
        if (value == null) {
            return Optional.empty();
        }
        for (ShareChannel channel : values()) {
            if (channel.name().equals(value)) {
                return Optional.of(channel);
            }
        }
        return Optional.empty();
    }
}
