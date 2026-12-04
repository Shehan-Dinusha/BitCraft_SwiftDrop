package com.swiftdrop.notification.util;

import java.util.Locale;
import java.util.Set;

/**
 * Email domains reserved for documentation and testing (RFC 2606, RFC 6761). No mail to them can
 * ever be delivered, so handing it to the real provider only produces bounces, and a high bounce
 * rate gets the sending domain throttled or suspended. The demo data uses {@code @example.com}.
 */
public final class ReservedEmailDomains {

    private static final Set<String> DOMAINS = Set.of("example.com", "example.net", "example.org");
    private static final Set<String> TOP_LEVEL = Set.of("example", "test", "invalid", "localhost");

    private ReservedEmailDomains() {
    }

    /** True when the address is at a reserved domain (or a subdomain of one) and cannot receive mail. */
    public static boolean isReserved(String address) {
        if (address == null) {
            return false;
        }
        int at = address.lastIndexOf('@');
        if (at < 0 || at == address.length() - 1) {
            return false;
        }
        String domain = address.substring(at + 1).trim().toLowerCase(Locale.ROOT);
        while (domain.endsWith(".")) {
            domain = domain.substring(0, domain.length() - 1);
        }
        for (String reserved : DOMAINS) {
            if (domain.equals(reserved) || domain.endsWith("." + reserved)) {
                return true;
            }
        }
        String topLevel = domain.substring(domain.lastIndexOf('.') + 1);
        return TOP_LEVEL.contains(topLevel);
    }
}
