// Copyright tang.  All rights reserved.
// SPDX-License-Identifier: LicenseRef-MITNC-1.1
// Rights-Reserved: TDM reserved under EU 2019/790 Art. 4(3), subject to LICENSE
package com.cs.common.util;

import lombok.experimental.UtilityClass;

import java.io.IOException;
import java.net.*;
import java.util.function.Function;
import java.util.regex.*;

/**
 * JDBC URL parameter extraction utility
 */
@UtilityClass
public final class JdbcUrlUtils {

    public static final String PROP_HOST = "host"; //$NON-NLS-1$
    public static final String PROP_PORT = "port"; //$NON-NLS-1$
    public static final String PROP_DATABASE = "database"; //$NON-NLS-1$
    public static final String PROP_SERVER = "server"; //$NON-NLS-1$
    public static final String PROP_PARAMS = "params"; //$NON-NLS-1$
    public static final String PROP_FOLDER = "folder"; //$NON-NLS-1$
    public static final String PROP_FILE = "file"; //$NON-NLS-1$
    public static final String PROP_USER = "user"; //$NON-NLS-1$
    public static final String PROP_PASSWORD = "password"; //$NON-NLS-1$

    private static String getPropertyRegex(String property) {
        switch (property) {
            case PROP_FOLDER:
            case PROP_FILE:
            case PROP_PARAMS:
                return ".+?";
            case PROP_DATABASE:
                return "[^;?/:]+";
            default:
                return "[\\\\w\\\\-_.~]+";
        }
    }

    private static String replaceAll(String input, String regex, Function<Matcher, String> replacer) {
        final Matcher matcher = Pattern.compile(regex).matcher(input);
        final StringBuffer sb = new StringBuffer();
        while (matcher.find()) {
            matcher.appendReplacement(sb, replacer.apply(matcher));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    public static Pattern getPattern(String sampleUrl) {
        String pattern = sampleUrl;
        pattern = replaceAll(pattern, "\\[(.*?)]", m -> "\\\\E(?:\\\\Q" + m.group(1) + "\\\\E)?\\\\Q");
        pattern = replaceAll(pattern, "\\{(.*?)}",
                m -> "\\\\E(\\?<\\\\Q" + m.group(1) + "\\\\E>" + getPropertyRegex(m.group(1)) + ")\\\\Q");
        pattern = "^\\Q" + pattern + "\\E$";
        return Pattern.compile(pattern);
    }

    /**
     * Checks reachability by host address and port
     *
     * @param host host address
     * @param port port number
     * @return true if reachable, false otherwise
     */
    public static boolean reachable(String host, String port) {
        final int portNumber = Integer.parseInt(port);
        final InetAddress address;
        try {
            address = InetAddress.getByName(host);
        } catch (UnknownHostException e) {
            // An unresolved InetSocketAddress is handed to a configured SOCKS proxy as a domain name, and a
            // proxy that acknowledges CONNECT before dialling makes Socket.connect() return normally
            return false;
        }
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(address, portNumber), 1500);
        } catch (IOException e) {
            return false;
        }

        return true;
    }
}
