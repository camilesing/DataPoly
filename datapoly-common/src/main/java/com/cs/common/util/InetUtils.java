// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.util;

import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;

import java.io.IOException;
import java.net.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

@Slf4j
@UtilityClass
public class InetUtils {

    private static final Pattern IP_PATTERN = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3,5}$");
    private static final String ANY_HOST_VALUE = "0.0.0.0";
    private final static String LOCAL_HOST = "127.0.0.1";
    private static volatile InetAddress LOCAL_ADDRESS = null;

    private static final Pattern IPV4_LITERAL = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}");
    private static final Pattern IPV6_GROUP = Pattern.compile("[0-9a-fA-F]{1,4}");
    /** The characters an IPv6 literal is written with; anything else (a zone id, brackets, a port) disqualifies it. */
    private static final Pattern IPV6_CHARACTERS = Pattern.compile("[0-9a-fA-F:.]+");
    /**
     * The longest an IP literal can be written (a full IPv6 address with an embedded IPv4 tail is 45);
     * anything longer is rejected before a single character of it is parsed.
     */
    private static final int IP_LITERAL_MAX_LENGTH = 64;

    public static String getLocalIpStr() {
        return getLocalAddress().getHostAddress();
    }

    public static InetAddress getLocalAddress() {
        if (LOCAL_ADDRESS != null) {
            return LOCAL_ADDRESS;
        }
        InetAddress localAddress = getLocalAddress0();
        LOCAL_ADDRESS = localAddress;
        return localAddress;
    }

    private static InetAddress getLocalAddress0() {
        InetAddress localAddress = null;
        try {
            localAddress = InetAddress.getLocalHost();
            Optional<InetAddress> addressOp = toValidAddress(localAddress);
            if (addressOp.isPresent()) {
                return addressOp.get();
            }
        } catch (Throwable e) {
            log.warn("Get local address error: {}", e.getMessage(), e);
        }

        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces.hasMoreElements()) {
                try {
                    NetworkInterface network = interfaces.nextElement();
                    if (network.isLoopback() || network.isVirtual() || !network.isUp()) {
                        continue;
                    }
                    Enumeration<InetAddress> addresses = network.getInetAddresses();
                    while (addresses.hasMoreElements()) {
                        try {
                            Optional<InetAddress> addressOp = toValidAddress(addresses.nextElement());
                            if (addressOp.isPresent()) {
                                try {
                                    if (addressOp.get().isReachable(100)) {
                                        return addressOp.get();
                                    }
                                } catch (IOException e) {  //NOSONAR
                                    // ignore
                                }
                            }
                        } catch (Throwable e) {
                            log.warn("Get local address error: {}", e.getMessage(), e);
                        }
                    }
                } catch (Throwable e) {
                    log.warn("Get local address error: {}", e.getMessage(), e);
                }
            }
        } catch (Throwable e) {
            log.warn("Get local address error: {}", e.getMessage(), e);
        }

        return localAddress;
    }

    private static Optional<InetAddress> toValidAddress(InetAddress address) {
        if (address instanceof Inet6Address) {
            Inet6Address v6Address = (Inet6Address) address;
            if (isPreferIPV6Address()) {
                return Optional.ofNullable(normalizeV6Address(v6Address));
            }
        }
        if (isValidV4Address(address)) {
            return Optional.of(address);
        }
        return Optional.empty();
    }

    private static boolean isValidV4Address(InetAddress address) {
        if (address == null || address.isLoopbackAddress()) {
            return false;
        }
        String name = address.getHostAddress();
        return (name != null
                && IP_PATTERN.matcher(name).matches()
                && !ANY_HOST_VALUE.equals(name)
                && !LOCAL_HOST.equals(name));
    }

    private static InetAddress normalizeV6Address(Inet6Address address) {
        String addr = address.getHostAddress();
        int i = addr.lastIndexOf('%');
        if (i > 0) {
            try {
                return InetAddress.getByName(addr.substring(0, i) + '%' + address.getScopeId());
            } catch (UnknownHostException e) {
                if (log.isDebugEnabled()) {
                    log.debug("Unknown IPV6 address: ", e);
                }
            }
        }
        return address;
    }

    private static boolean isPreferIPV6Address() {
        return Boolean.getBoolean("java.net.preferIPv6Addresses");
    }

    // ---------------------------------------------------------------------------------------------
    // Trusted address rules and IP literals. One implementation of each: the executor's gateway
    // source check, and the judge that picks the client address of a lockout key, both come here.
    // ---------------------------------------------------------------------------------------------

    private static final AtomicBoolean CIDR_MISCONFIG_WARNED = new AtomicBoolean(false);

    /**
     * Whether {@code addr} is covered by any rule of {@code rules}: a comma-separated list in the
     * form the two trusted-address properties take (see {@link #matches}). A blank list trusts
     * nobody — that is what an unset property means, so it fails closed.
     */
    public static boolean matchesAny(String rules, String addr) {
        if (StringUtils.isBlank(rules)) {
            return false;
        }
        for (String rule : rules.split(",")) {
            if (matches(rule.trim(), addr)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether {@code addr} satisfies one trusted-address rule: an IPv4 address or an IPv4 CIDR
     * ({@code 172.28.0.0/24}), or a loopback address against a loopback rule. IPv4-mapped IPv6
     * forms ({@code ::ffff:172.28.0.40}) are normalized to plain IPv4 first, so dual-stack
     * listeners still match IPv4 rules. Everything else — a non-IPv4 address, a malformed rule
     * such as {@code 10.0.0.0/} — is simply not a match: a rule that cannot be understood must
     * never let a request in.
     */
    public static boolean matches(String rule, String addr) {
        if (StringUtils.isBlank(rule) || StringUtils.isBlank(addr)) {
            return false;
        }
        String pattern = normalizeIpv4Mapped(rule);
        String address = normalizeIpv4Mapped(addr);
        if (pattern.equals(address)) {
            return true;
        }
        if (isLoopback(pattern) && isLoopback(address)) {
            return true;
        }
        if (pattern.contains("/")) {
            String[] parts = pattern.split("/");
            // "10.0.0.0/" (no prefix length) previously caused ArrayIndexOutOfBoundsException —
            // malformed entries fail closed and are reported once
            if (2 != parts.length || StringUtils.isBlank(parts[0])) {
                if (CIDR_MISCONFIG_WARNED.compareAndSet(false, true)) {
                    log.error("Malformed trusted-cidrs entry [{}] in a trusted address list; entry ignored (fail-closed)",
                            rule);
                }
                return false;
            }
            int prefix;
            try {
                prefix = Integer.parseInt(parts[1]);
            } catch (NumberFormatException e) {
                return false;
            }
            if (prefix < 0 || prefix > 32) {
                return false;
            }
            return isIPv4InCidr(parts[0], address, prefix);
        }
        return false;
    }

    private static boolean isIPv4InCidr(String network, String addr, int prefix) {
        long networkBits = ipv4ToLong(network);
        long addrBits = ipv4ToLong(addr);
        if (networkBits < 0 || addrBits < 0) {
            return false;
        }
        if (0 == prefix) {
            return true;
        }
        long mask = (32 == prefix) ? 0xFFFFFFFFL : (0xFFFFFFFFL << (32 - prefix)) & 0xFFFFFFFFL;
        return (networkBits & mask) == (addrBits & mask);
    }

    private static long ipv4ToLong(String ip) {
        String[] parts = ip.split("\\.");
        if (4 != parts.length) {
            return -1L;
        }
        long value = 0L;
        for (String part : parts) {
            try {
                int octet = Integer.parseInt(part);
                if (octet < 0 || octet > 255) {
                    return -1L;
                }
                value = (value << 8) | octet;
            } catch (NumberFormatException e) {
                return -1L;
            }
        }
        return value;
    }

    private static boolean isLoopback(String addr) {
        return Objects.equals("127.0.0.1", addr)
                || Objects.equals("::1", addr)
                || Objects.equals("0:0:0:0:0:0:0:1", addr);
    }

    /**
     * Strips the IPv4-mapped IPv6 prefix ({@code ::ffff:a.b.c.d} → {@code a.b.c.d}) so the
     * IPv4-only exact/CIDR/loopback rules apply to dual-stack remotes; anything else is
     * returned unchanged (and then simply fails to match IPv4 rules, i.e. fail-closed).
     */
    private static String normalizeIpv4Mapped(String addr) {
        if (addr.regionMatches(true, 0, "::ffff:", 0, 7) && addr.indexOf('.', 7) > 0) {
            return addr.substring(7);
        }
        return addr;
    }

    /**
     * Whether {@code value} is an IP address and nothing else: a dotted-quad IPv4 address or an
     * IPv6 literal. Hostnames, a {@code host:port} pair, a bracketed or zoned address, a list of
     * addresses and anything over {@value #IP_LITERAL_MAX_LENGTH} characters are not. Parsed
     * character by character on purpose — never through {@code InetAddress}, whose name lookup
     * would turn a crafted value into a DNS query.
     */
    public static boolean isIpLiteral(String value) {
        if (null == value || value.isEmpty() || value.length() > IP_LITERAL_MAX_LENGTH) {
            return false;
        }
        return isIpv4Literal(value) || isIpv6Literal(value);
    }

    /** A dotted-quad IPv4 address with every octet in 0..255; no host part, no port. */
    public static boolean isIpv4Literal(String value) {
        if (null == value || !IPV4_LITERAL.matcher(value).matches()) {
            return false;
        }
        return ipv4ToLong(value) >= 0;
    }

    private static boolean isIpv6Literal(String value) {
        if (!IPV6_CHARACTERS.matcher(value).matches() || value.indexOf(':') < 0) {
            return false;
        }
        String address = value;
        int groups = 0;
        // The last two groups may be written as an embedded IPv4 address ("::ffff:192.0.2.1")
        int lastColon = value.lastIndexOf(':');
        String lastGroup = value.substring(lastColon + 1);
        if (lastGroup.indexOf('.') >= 0) {
            if (!isIpv4Literal(lastGroup)) {
                return false;
            }
            groups += 2;
            address = value.substring(0, lastColon + 1);
            // "1:2:3:4:5:6:" → "1:2:3:4:5:6"; a closing "::" stays, it is the compression marker
            if (!address.endsWith("::")) {
                address = address.substring(0, address.length() - 1);
            }
        }
        int compression = address.indexOf("::");
        if (compression >= 0 && address.indexOf("::", compression + 1) >= 0) {
            return false;
        }
        if (compression < 0) {
            // fully written: exactly eight groups (the embedded IPv4 tail is two of them)
            return groups + countIpv6Groups(address) == 8;
        }
        int left = countIpv6Groups(address.substring(0, compression));
        int right = countIpv6Groups(address.substring(compression + 2));
        // "::" stands for at least one omitted group
        return left >= 0 && right >= 0 && groups + left + right < 8;
    }

    /** The number of hex groups of a written IPv6 part, or {@code -1} when one of them is malformed. */
    private static int countIpv6Groups(String text) {
        if (text.isEmpty()) {
            return 0;
        }
        int count = 0;
        for (String group : text.split(":", -1)) {
            if (!IPV6_GROUP.matcher(group).matches()) {
                return -1;
            }
            count++;
        }
        return count;
    }

}
