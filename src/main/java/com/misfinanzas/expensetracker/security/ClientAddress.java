package com.misfinanzas.expensetracker.security;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.HexFormat;
import java.util.regex.Pattern;

/** How the public forms tell visitors apart for their per-address limits. */
public final class ClientAddress {

    private static final Pattern IPV6 = Pattern.compile("[0-9A-Fa-f:.]*:[0-9A-Fa-f:.]*(%.*)?");

    private ClientAddress() {
    }

    /**
     * A client address as a limiter key part: an IPv4 address as is, an IPv6 address by its /64 prefix (the rest of
     * the address is usually chosen freely by the device, so it would be a new key per request).
     */
    public static String of(String address) {
        if (address != null && IPV6.matcher(address).matches()) {
            String literal = address.contains("%") ? address.substring(0, address.indexOf('%')) : address;
            try {
                byte[] bytes = InetAddress.getByName(literal).getAddress(); // a literal: no DNS lookup
                if (bytes.length == 16) {
                    return HexFormat.of().formatHex(bytes, 0, 8) + "::/64";
                }
            } catch (UnknownHostException e) {
                // Not a valid literal after all: fall back to the address as given.
            }
        }
        return String.valueOf(address);
    }
}
