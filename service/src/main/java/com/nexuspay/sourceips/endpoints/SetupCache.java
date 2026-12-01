package com.nexuspay.sourceips.endpoints;

import com.nexuspay.sourceips.gatewayclient.NexusGatewayClient;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Reference data from NexusPay kept for a while (README 6.1 "with caching"): countries, address types, institutions
 * and fee formulas, for {@code max-age} or 300 seconds, never when NexusPay says {@code no-store}. Quotes and
 * fees-and-amounts are never cached: they are per request.
 */
@Component
public class SetupCache {

    private static final Duration DEFAULT_TTL = Duration.ofSeconds(300);
    private static final Pattern MAX_AGE = Pattern.compile("max-age=(\\d+)");

    private record Entry(NexusGatewayClient.Response response, Instant expires) { }

    private final Map<String, Entry> entries = new ConcurrentHashMap<>();
    private final Clock clock;

    public SetupCache(Clock clock) {
        this.clock = clock;
    }

    public static boolean cacheable(String path) {
        return path.startsWith("/v1/countries") || path.startsWith("/v1/fin-insts") || path.startsWith("/v1/fee-formulas");
    }

    public Optional<NexusGatewayClient.Response> get(String pathAndQuery) {
        Entry e = entries.get(pathAndQuery);
        if (e == null || !clock.instant().isBefore(e.expires())) {
            entries.remove(pathAndQuery);
            return Optional.empty();
        }
        return Optional.of(e.response());
    }

    public void put(String pathAndQuery, NexusGatewayClient.Response r) {
        String cc = r.header("cache-control").orElse("");
        if (r.status() != 200 || cc.contains("no-store") || cc.contains("no-cache")) {
            return;
        }
        Matcher m = MAX_AGE.matcher(cc);
        Duration ttl = m.find() ? Duration.ofSeconds(Long.parseLong(m.group(1))) : DEFAULT_TTL;
        if (!ttl.isZero()) {
            entries.put(pathAndQuery, new Entry(r, clock.instant().plus(ttl)));
        }
    }

    public void clear() {
        entries.clear();
    }
}
