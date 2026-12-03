package com.odysseusinc.arachne.executionengine.config.properties;

import java.net.URI;
import java.util.HashSet;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("callback")
public record CallbackDestinations(Set<URI> allowedOrigins) {
    public CallbackDestinations {
        Set<URI> normalized = new HashSet<>();
        if (allowedOrigins != null) {
            for (URI uri : allowedOrigins) {
                if (!httpEndpoint(uri) || uri.getRawQuery() != null
                        || !(uri.getRawPath().isEmpty() || "/".equals(uri.getRawPath()))) {
                    throw new IllegalArgumentException("callback.allowed-origins requires HTTP or HTTPS origins without a path");
                }
                normalized.add(origin(uri));
            }
        }
        allowedOrigins = Set.copyOf(normalized);
    }

    public boolean permits(URI uri) {
        return httpEndpoint(uri) && allowedOrigins.contains(origin(uri));
    }

    private static boolean httpEndpoint(URI uri) {
        return uri.getHost() != null && uri.getRawUserInfo() == null && uri.getRawFragment() == null
                && ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                && uri.getPort() != 0 && uri.getPort() <= 65535;
    }

    private static URI origin(URI uri) {
        int defaultPort = "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
        int port = uri.getPort() == -1 ? defaultPort : uri.getPort();
        return URI.create(uri.getScheme() + "://" + uri.getHost() + ":" + port);
    }
}
