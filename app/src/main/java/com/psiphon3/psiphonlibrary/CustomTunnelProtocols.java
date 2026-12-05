package com.psiphon3.psiphonlibrary;

import androidx.annotation.StringRes;

import com.psiphon3.R;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Catalog of individually selectable tunnel protocols for the expert
 * "choose individual protocols" setting, plus helpers to store the user's
 * selection as a comma-separated string (Tray AppPreferences only stores
 * primitives, so a string set is not used).
 *
 * The list mirrors protocol.SupportedTunnelProtocols in tunnel-core minus
 * TAPDANCE-OSSH (disabled in tunnel-core) and CONJURE-OSSH (needs registrar
 * config this app does not ship).
 */
public final class CustomTunnelProtocols {
    /** protocolSelectionPreference value used while a custom list is active. */
    public static final String SELECTION_CUSTOM = "custom";

    private static final String INPROXY_PREFIX = "INPROXY-WEBRTC-";

    public static final class Family {
        @StringRes
        public final int titleRes;
        public final String[] protocols;

        Family(@StringRes int titleRes, String... protocols) {
            this.titleRes = titleRes;
            this.protocols = protocols;
        }
    }

    public static final Family[] FAMILIES = {
            new Family(R.string.customProtocolsFamilyDirect,
                    "SSH",
                    "OSSH",
                    "TLS-OSSH",
                    "QUIC-OSSH",
                    "SHADOWSOCKS-OSSH",
                    "UNFRONTED-MEEK-OSSH",
                    "UNFRONTED-MEEK-HTTPS-OSSH",
                    "UNFRONTED-MEEK-SESSION-TICKET-OSSH"),
            new Family(R.string.customProtocolsFamilyFronted,
                    "FRONTED-MEEK-OSSH",
                    "FRONTED-MEEK-HTTP-OSSH",
                    "FRONTED-MEEK-QUIC-OSSH"),
            new Family(R.string.customProtocolsFamilyCdn,
                    "FRONTED-MEEK-CDN-OSSH",
                    "FRONTED-MEEK-CDN-HTTP-OSSH",
                    "FRONTED-MEEK-CDN-QUIC-OSSH"),
            new Family(R.string.customProtocolsFamilyConduit,
                    "INPROXY-WEBRTC-SSH",
                    "INPROXY-WEBRTC-OSSH",
                    "INPROXY-WEBRTC-TLS-OSSH",
                    "INPROXY-WEBRTC-QUIC-OSSH",
                    "INPROXY-WEBRTC-SHADOWSOCKS-OSSH",
                    "INPROXY-WEBRTC-UNFRONTED-MEEK-OSSH",
                    "INPROXY-WEBRTC-UNFRONTED-MEEK-HTTPS-OSSH",
                    "INPROXY-WEBRTC-UNFRONTED-MEEK-SESSION-TICKET-OSSH",
                    "INPROXY-WEBRTC-FRONTED-MEEK-OSSH",
                    "INPROXY-WEBRTC-FRONTED-MEEK-HTTP-OSSH",
                    "INPROXY-WEBRTC-FRONTED-MEEK-QUIC-OSSH"),
    };

    // Protocol lists behind the preset groups. TunnelManager limits to these, and the
    // protocol settings screen ticks them so users can see what each preset means.
    public static final String[] PRESET_DIRECT = {
            "SSH",
            "OSSH",
            "TLS-OSSH",
            "UNFRONTED-MEEK-OSSH",
            "UNFRONTED-MEEK-HTTPS-OSSH",
            "UNFRONTED-MEEK-SESSION-TICKET-OSSH",
            "QUIC-OSSH",
            "SHADOWSOCKS-OSSH",
            "FRONTED-MEEK-OSSH",
            "FRONTED-MEEK-CDN-OSSH",
            "FRONTED-MEEK-HTTP-OSSH",
            "FRONTED-MEEK-CDN-HTTP-OSSH",
            "FRONTED-MEEK-QUIC-OSSH",
            "FRONTED-MEEK-CDN-QUIC-OSSH",
    };

    public static final String[] PRESET_CDN_FRONTING = {
            "FRONTED-MEEK-CDN-OSSH",
            "FRONTED-MEEK-CDN-HTTP-OSSH",
            "FRONTED-MEEK-CDN-QUIC-OSSH",
    };

    public static final String[] PRESET_CONDUIT = {
            "INPROXY-WEBRTC-SSH",
            "INPROXY-WEBRTC-OSSH",
            "INPROXY-WEBRTC-TLS-OSSH",
            "INPROXY-WEBRTC-UNFRONTED-MEEK-OSSH",
            "INPROXY-WEBRTC-UNFRONTED-MEEK-HTTPS-OSSH",
            "INPROXY-WEBRTC-UNFRONTED-MEEK-SESSION-TICKET-OSSH",
            "INPROXY-WEBRTC-FRONTED-MEEK-OSSH",
            "INPROXY-WEBRTC-FRONTED-MEEK-HTTP-OSSH",
            "INPROXY-WEBRTC-QUIC-OSSH",
            "INPROXY-WEBRTC-FRONTED-MEEK-QUIC-OSSH",
            "INPROXY-WEBRTC-SHADOWSOCKS-OSSH",
    };

    private CustomTunnelProtocols() {
    }

    /** Every protocol in the catalog, in catalog order. */
    public static List<String> all() {
        List<String> result = new ArrayList<>();
        for (Family family : FAMILIES) {
            for (String p : family.protocols) {
                result.add(p);
            }
        }
        return result;
    }

    /**
     * The protocols a selection uses, for display. Auto has no limit, so it shows every
     * protocol; "custom" shows the given custom list.
     */
    public static List<String> protocolsFor(String selection, List<String> customProtocols) {
        switch (selection) {
            case "direct":
                return parse(serialize(Arrays.asList(PRESET_DIRECT)));
            case "cdn_fronting":
                return parse(serialize(Arrays.asList(PRESET_CDN_FRONTING)));
            case "conduit":
                return parse(serialize(Arrays.asList(PRESET_CONDUIT)));
            case SELECTION_CUSTOM:
                return new ArrayList<>(customProtocols);
            case "auto":
            default:
                return all();
        }
    }

    private static boolean isKnown(String protocol) {
        for (Family family : FAMILIES) {
            for (String p : family.protocols) {
                if (p.equals(protocol)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Parses a stored selection, dropping unknown entries and duplicates.
     * The result keeps catalog order so the config is stable.
     */
    public static List<String> parse(String stored) {
        Set<String> wanted = new LinkedHashSet<>();
        if (stored != null) {
            for (String part : stored.split(",")) {
                String p = part.trim();
                if (!p.isEmpty() && isKnown(p)) {
                    wanted.add(p);
                }
            }
        }
        List<String> result = new ArrayList<>();
        for (Family family : FAMILIES) {
            for (String p : family.protocols) {
                if (wanted.contains(p)) {
                    result.add(p);
                }
            }
        }
        return result;
    }

    public static String serialize(Iterable<String> protocols) {
        StringBuilder sb = new StringBuilder();
        for (String p : protocols) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(p);
        }
        return sb.toString();
    }

    /**
     * Plain-language name for the protocol list; the real ID is shown under it.
     * Conduit protocols sit under their own header, so they share the names of the
     * protocol they carry. Domain-fronted ones get a fuller name there, since the
     * Conduit group mixes them with the direct ones.
     */
    @StringRes
    public static int friendlyNameRes(String protocol) {
        boolean inproxy = usesInproxy(protocol);
        String base = inproxy ? protocol.substring(INPROXY_PREFIX.length()) : protocol;
        switch (base) {
            case "SSH":
                return R.string.protocolNameSsh;
            case "OSSH":
                return R.string.protocolNameOssh;
            case "TLS-OSSH":
                return R.string.protocolNameTlsOssh;
            case "QUIC-OSSH":
                return R.string.protocolNameQuicOssh;
            case "SHADOWSOCKS-OSSH":
                return R.string.protocolNameShadowsocks;
            case "UNFRONTED-MEEK-OSSH":
                return R.string.protocolNameWebHttp;
            case "UNFRONTED-MEEK-HTTPS-OSSH":
                return R.string.protocolNameWebHttps;
            case "UNFRONTED-MEEK-SESSION-TICKET-OSSH":
                return R.string.protocolNameWebSessionTicket;
            case "FRONTED-MEEK-OSSH":
                return inproxy ? R.string.protocolNameFrontedHttps : R.string.protocolNameOverHttps;
            case "FRONTED-MEEK-HTTP-OSSH":
                return inproxy ? R.string.protocolNameFrontedHttp : R.string.protocolNameOverHttp;
            case "FRONTED-MEEK-QUIC-OSSH":
                return inproxy ? R.string.protocolNameFrontedQuic : R.string.protocolNameOverQuic;
            case "FRONTED-MEEK-CDN-OSSH":
                return R.string.protocolNameOverHttps;
            case "FRONTED-MEEK-CDN-HTTP-OSSH":
                return R.string.protocolNameOverHttp;
            case "FRONTED-MEEK-CDN-QUIC-OSSH":
                return R.string.protocolNameOverQuic;
            default:
                return 0;
        }
    }

    public static boolean usesInproxy(String protocol) {
        return protocol.startsWith(INPROXY_PREFIX);
    }

    public static boolean usesCdnFronting(String protocol) {
        return protocol.startsWith("FRONTED-MEEK-CDN-");
    }

    public static boolean anyInproxy(List<String> protocols) {
        for (String p : protocols) {
            if (usesInproxy(p)) {
                return true;
            }
        }
        return false;
    }

    public static boolean anyCdnFronting(List<String> protocols) {
        for (String p : protocols) {
            if (usesCdnFronting(p)) {
                return true;
            }
        }
        return false;
    }

    /** All in-proxy protocols, i.e. a custom list with only these is like Conduit. */
    public static boolean allInproxy(List<String> protocols) {
        if (protocols.isEmpty()) {
            return false;
        }
        for (String p : protocols) {
            if (!usesInproxy(p)) {
                return false;
            }
        }
        return true;
    }
}
