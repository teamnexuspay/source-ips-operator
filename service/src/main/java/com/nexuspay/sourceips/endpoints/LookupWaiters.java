package com.nexuspay.sourceips.endpoints;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.stereotype.Component;

/**
 * acmt.023 calls with {@code Prefer: wait=n} waiting for their acmt.024, by Verification ID.
 * In memory: with more than one replica the answer may reach another pod, and the PSP then gets it by delivery.
 */
@Component
public class LookupWaiters {

    private final Map<String, CompletableFuture<byte[]>> waiting = new ConcurrentHashMap<>();

    /** Call before forwarding the acmt.023, so an early answer is not missed. */
    public CompletableFuture<byte[]> register(String verificationId) {
        CompletableFuture<byte[]> f = new CompletableFuture<>();
        waiting.put(verificationId, f);
        return f;
    }

    /** The acmt.024, or empty if it did not come in time. */
    public Optional<byte[]> await(String verificationId, CompletableFuture<byte[]> f, Duration timeout) {
        try {
            return Optional.of(f.get(timeout.toMillis(), TimeUnit.MILLISECONDS));
        } catch (TimeoutException e) {
            return Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (Exception e) {
            return Optional.empty();
        } finally {
            waiting.remove(verificationId, f);
        }
    }

    public void drop(String verificationId, CompletableFuture<byte[]> f) {
        waiting.remove(verificationId, f);
    }

    /** Hands the acmt.024 to a waiting call; false if nobody is waiting (then it is delivered to the PSP). */
    public boolean complete(String verificationId, byte[] acmt024) {
        CompletableFuture<byte[]> f = verificationId == null ? null : waiting.remove(verificationId);
        return f != null && f.complete(acmt024);
    }
}
